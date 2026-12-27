package com.legendary.addon;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Giấu rương/thùng chứa đồ khỏi người chơi ở xa bằng cách gửi một khối giả (ví dụ đá) chỉ cho
 * riêng client của họ (Player#sendBlockChange), không đụng tới khối thật trong thế giới. Khi họ
 * đến đủ gần, server gửi lại đúng khối thật CHO RIÊNG NGƯỜI ĐÓ. Đây là kỹ thuật các plugin
 * chống x-ray (như Orebfuscator) dùng cho quặng; ở đây áp dụng cho rương/thùng.
 *
 * Khác về bản chất so với việc nhận diện mod: cơ chế này hoạt động dựa trên việc SERVER kiểm soát
 * dữ liệu gửi đi, nên có tác dụng với MỌI client xem bản đồ từ xa (ESP, storage finder...), kể cả
 * loại không dùng Fabric mod nào cả - không phụ thuộc việc có phát hiện được client đó hay không.
 *
 * Giới hạn: đây là ngụy trang có thể bị lộ ở các tình huống hiếm (nổ, piston đẩy lộ ra đúng lúc ai
 * đó đang nhìn chằm chằm vào đúng ô đó) - cùng loại giới hạn mà các plugin chống x-ray quặng gặp
 * phải. Một khi đã lộ cho một người trong phiên chơi, vị trí đó giữ nguyên là thật với người đó
 * cho tới khi họ thoát server, vì họ đã thấy thật rồi nên giấu lại cũng không còn ý nghĩa bảo mật
 * mà chỉ gây nhấp nháy khó chịu.
 */
public final class ContainerGuardManager {

    private final LegendaryAddonPlugin plugin;
    private final RaytraceBridge raytrace;

    /** Vị trí một khối, không giữ tham chiếu World để tránh rò rỉ bộ nhớ khi world unload. */
    private record Pos(String world, int x, int y, int z) {
        static Pos of(Location loc) {
            return new Pos(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        }

        long chunkKey() {
            return Chunk.getChunkKey(x >> 4, z >> 4);
        }

        Location toLocation() {
            World world = Bukkit.getWorld(this.world);
            return world == null ? null : new Location(world, x, y, z);
        }
    }

    /** Toàn cục: vị trí container -> dữ liệu khối THẬT (chụp một lần lúc phát hiện/đặt). */
    private final Map<Pos, BlockData> containers = new ConcurrentHashMap<>();
    /** Mỗi người chơi: những vị trí ĐÃ lộ ra cho họ trong phiên này (không bao giờ giấu lại). */
    private final Map<UUID, Set<Pos>> revealedTo = new ConcurrentHashMap<>();
    /** Mỗi người chơi: những vị trí ĐANG bị giấu và nằm trong chunk đã tải cho họ (tập cần theo dõi). */
    private final Map<UUID, Set<Pos>> pendingByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, ScheduledTask> tasks = new ConcurrentHashMap<>();

    private volatile Set<Material> containerTypes = EnumSet.noneOf(Material.class);
    private volatile Material disguiseMaterial = Material.STONE;
    private volatile BlockData disguiseBlockData = Material.STONE.createBlockData();
    private volatile int revealRadius = 12;
    private volatile int checkIntervalTicks = 10;
    private volatile double placeNotifyRadiusSq = 128.0 * 128.0;
    private volatile boolean enabled;

    public ContainerGuardManager(LegendaryAddonPlugin plugin, RaytraceBridge raytrace) {
        this.plugin = plugin;
        this.raytrace = raytrace;
    }

    private boolean delegatedToRaytrace(World world) {
        return raytrace != null && raytrace.isWorldProtected(world);
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Nạp cấu hình. An toàn để gọi lại khi /legendary reload (không làm mất trạng thái đang theo dõi). */
    public void applySettings(Settings settings) {
        this.enabled = settings.containerGuardEnabled();
        this.containerTypes = settings.containerGuardTypes();
        this.disguiseMaterial = settings.containerGuardDisguiseMaterial();
        this.disguiseBlockData = disguiseMaterial.createBlockData();
        this.revealRadius = settings.containerGuardRevealRadius();
        this.checkIntervalTicks = settings.containerGuardCheckIntervalTicks();
        this.placeNotifyRadiusSq = (double) settings.containerGuardPlaceNotifyRadius() * settings.containerGuardPlaceNotifyRadius();
    }

    private boolean isContainer(Material type) {
        return containerTypes.contains(type);
    }

    /** Gọi khi người chơi vào server: bắt đầu vòng kiểm tra khoảng cách định kỳ CỦA RIÊNG họ. */
    public void start(Player player) {
        if (!enabled || player.hasPermission(LegendaryAddonPlugin.PERM_CONTAINER_BYPASS)) {
            return;
        }
        UUID id = player.getUniqueId();
        ScheduledTask task = player.getScheduler().runAtFixedRate(
                plugin, t -> checkPlayer(id), null, checkIntervalTicks, checkIntervalTicks);
        if (task != null) {
            ScheduledTask previous = tasks.put(id, task);
            if (previous != null) {
                previous.cancel(); // gọi start() hai lần cho cùng người chơi không được để rò rỉ tác vụ cũ
            }
        }
    }

    /** Dọn toàn bộ trạng thái của người chơi khi họ thoát (không giữ gì giữa các phiên). */
    public void stop(UUID id) {
        ScheduledTask task = tasks.remove(id);
        if (task != null) {
            task.cancel();
        }
        pendingByPlayer.remove(id);
        revealedTo.remove(id);
    }

    public void shutdown() {
        for (ScheduledTask task : tasks.values()) {
            task.cancel();
        }
        tasks.clear();
        pendingByPlayer.clear();
        revealedTo.clear();
        containers.clear();
    }

    /**
     * Quét lại các chunk NẰM QUANH vị trí hiện tại của người chơi, coi như chúng vừa được tải.
     * Dùng khi plugin được bật (hoặc /reload) lúc người chơi đã online từ trước: PlayerChunkLoadEvent
     * chỉ bắn khi có chunk MỚI gửi cho họ, nên những chunk họ đã đứng sẵn trong đó sẽ không tự kích
     * hoạt onChunkLoad - nếu không chủ động quét lại, container trong khu vực đó sẽ không bị giấu
     * cho tới khi họ di chuyển sang chunk khác. radiusChunks nên lấy từ view-distance của server.
     */
    public void catchUp(Player player, int radiusChunks) {
        if (!enabled || player.hasPermission(LegendaryAddonPlugin.PERM_CONTAINER_BYPASS)) {
            return;
        }
        Location loc = player.getLocation();
        World world = loc.getWorld();
        int centerX = loc.getBlockX() >> 4;
        int centerZ = loc.getBlockZ() >> 4;
        for (int dx = -radiusChunks; dx <= radiusChunks; dx++) {
            for (int dz = -radiusChunks; dz <= radiusChunks; dz++) {
                if (!world.isChunkLoaded(centerX + dx, centerZ + dz)) {
                    continue; // chunk chưa thật sự tải trên server thì bỏ qua, tự nhiên sẽ có onChunkLoad lo sau
                }
                onChunkLoad(player, world.getChunkAt(centerX + dx, centerZ + dz));
            }
        }
    }

    /** PlayerChunkLoadEvent: quét container trong chunk vừa gửi cho người chơi này, giấu nếu cần. */
    public void onChunkLoad(Player player, Chunk chunk) {
        if (!enabled || player.hasPermission(LegendaryAddonPlugin.PERM_CONTAINER_BYPASS)
                || delegatedToRaytrace(chunk.getWorld())) {
            return;
        }
        UUID id = player.getUniqueId();
        Set<Pos> revealed = revealedTo.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet());
        for (BlockState state : chunk.getTileEntities()) {
            if (!isContainer(state.getType())) {
                continue;
            }
            Pos pos = Pos.of(state.getLocation());
            containers.putIfAbsent(pos, state.getBlockData());
            if (revealed.contains(pos)) {
                continue; // đã lộ từ trước trong phiên này, không giấu lại
            }
            pendingByPlayer.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet()).add(pos);
            player.sendBlockChange(state.getLocation(), disguiseBlockData);
        }
    }

    /** PlayerChunkUnloadEvent: ngừng theo dõi những container thuộc chunk vừa bị gỡ khỏi client của họ. */
    public void onChunkUnload(Player player, Chunk chunk) {
        Set<Pos> pending = pendingByPlayer.get(player.getUniqueId());
        if (pending == null || pending.isEmpty()) {
            return;
        }
        long key = Chunk.getChunkKey(chunk.getX(), chunk.getZ());
        pending.removeIf(pos -> pos.chunkKey() == key);
    }

    /** Người chơi vừa đặt một khối container mới. */
    public void onPlace(Player placer, Location location, BlockData realData) {
        if (!enabled || !isContainer(realData.getMaterial()) || delegatedToRaytrace(location.getWorld())) {
            return;
        }
        Pos pos = Pos.of(location);
        containers.put(pos, realData);
        // Người đặt luôn thấy thật ngay (họ đang đứng cạnh để đặt), không cần giấu với chính họ.
        revealedTo.computeIfAbsent(placer.getUniqueId(), k -> ConcurrentHashMap.newKeySet()).add(pos);
        Set<Pos> placerPending = pendingByPlayer.get(placer.getUniqueId());
        if (placerPending != null) {
            placerPending.remove(pos);
        }

        // Những người khác đang online: chỉ xử lý ai đủ gần (khả năng cao đã tải chunk này),
        // để không gửi gói tin và không giữ trạng thái cho hàng chục người ở nơi khác của bản đồ.
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.getUniqueId().equals(placer.getUniqueId()) || other.hasPermission(LegendaryAddonPlugin.PERM_CONTAINER_BYPASS)) {
                continue;
            }
            UUID oid = other.getUniqueId();
            if (revealedTo.getOrDefault(oid, Set.of()).contains(pos)) {
                continue;
            }
            if (!other.getWorld().equals(location.getWorld())) {
                continue;
            }
            if (other.getLocation().distanceSquared(location) > placeNotifyRadiusSq) {
                continue;
            }
            pendingByPlayer.computeIfAbsent(oid, k -> ConcurrentHashMap.newKeySet()).add(pos);
            other.sendBlockChange(location, disguiseBlockData);
        }
    }

    /**
     * Piston đẩy/kéo nhiều khối CÙNG LÚC (ví dụ một hàng rương liên tiếp). moves là danh sách các
     * cặp [vị trí cũ, vị trí mới]. Xử lý theo 2 bước (gỡ hết rồi mới thêm lại) để không bị tự ghi
     * đè lên nhau khi vị trí mới của khối này trùng vị trí cũ của khối khác trong cùng một lần đẩy.
     */
    public void onPistonMove(List<Location[]> moves) {
        if (!enabled || moves.isEmpty()) {
            return;
        }
        Map<Pos, BlockData> relocated = new java.util.LinkedHashMap<>();
        for (Location[] move : moves) {
            Pos from = Pos.of(move[0]);
            BlockData data = containers.remove(from);
            if (data != null) {
                relocated.put(Pos.of(move[1]), data);
            }
        }
        if (relocated.isEmpty()) {
            return; // không có container nào trong số các khối bị đẩy
        }
        containers.putAll(relocated);

        Map<Pos, Pos> oldToNew = new java.util.LinkedHashMap<>();
        for (Location[] move : moves) {
            Pos from = Pos.of(move[0]);
            Pos to = Pos.of(move[1]);
            if (relocated.containsKey(to)) {
                oldToNew.put(from, to);
            }
        }
        relocateTracking(pendingByPlayer, oldToNew);
        relocateTracking(revealedTo, oldToNew);
    }

    private static void relocateTracking(Map<UUID, Set<Pos>> byPlayer, Map<Pos, Pos> oldToNew) {
        for (Set<Pos> set : byPlayer.values()) {
            Set<Pos> moved = null;
            for (Map.Entry<Pos, Pos> move : oldToNew.entrySet()) {
                if (set.remove(move.getKey())) {
                    (moved == null ? moved = new java.util.HashSet<>() : moved).add(move.getValue());
                }
            }
            if (moved != null) {
                set.addAll(moved);
            }
        }
    }

    /** Một khối container vừa bị phá hoặc biến mất (nổ, piston...). Dọn trạng thái toàn cục. */
    public void onRemove(Location location) {
        Pos pos = Pos.of(location);
        if (containers.remove(pos) == null) {
            return; // không phải vị trí đang theo dõi, bỏ qua ngay để không phải quét mọi người chơi
        }
        for (Set<Pos> set : pendingByPlayer.values()) {
            set.remove(pos);
        }
        for (Set<Pos> set : revealedTo.values()) {
            set.remove(pos);
        }
    }

    private void checkPlayer(UUID id) {
        Set<Pos> pending = pendingByPlayer.get(id);
        if (pending == null || pending.isEmpty()) {
            return;
        }
        Player player = Bukkit.getPlayer(id);
        if (player == null || !player.isOnline()) {
            return;
        }
        // Cổng xác minh: người chơi chưa được xác minh (PENDING) KHÔNG được lộ container thật dù đứng sát rương.
        // Fail-closed: lỗi khi kiểm tra cũng coi như đang bị hạn chế. Khi họ thành VERIFIED, vòng kiểm tra kế tiếp sẽ lộ.
        HandshakeService handshake = plugin.service();
        try {
            if (handshake != null && handshake.isRestricted(player)) {
                return;
            }
        } catch (RuntimeException ex) {
            return;
        }
        Location loc = player.getLocation();
        if (delegatedToRaytrace(loc.getWorld())) {
            return;
        }
        String worldName = loc.getWorld().getName();
        double radiusSq = (double) revealRadius * revealRadius;
        Set<Pos> revealed = revealedTo.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet());

        Iterator<Pos> it = pending.iterator();
        while (it.hasNext()) {
            Pos pos = it.next();
            if (!pos.world.equals(worldName)) {
                continue; // khác thế giới hiện tại của họ, có thể quay lại sau nên không xóa
            }
            double dx = (pos.x + 0.5) - loc.getX();
            double dy = (pos.y + 0.5) - loc.getY();
            double dz = (pos.z + 0.5) - loc.getZ();
            if (dx * dx + dy * dy + dz * dz > radiusSq) {
                continue;
            }
            BlockData real = containers.get(pos);
            Location target = pos.toLocation();
            if (real != null && target != null) {
                player.sendBlockChange(target, real);
            }
            revealed.add(pos);
            it.remove();
        }
    }

    /** Dùng cho /legendary: số liệu để admin biết tính năng có đang chạy đúng hay không. */
    public String statusSummary() {
        int pending = pendingByPlayer.values().stream().mapToInt(Set::size).sum();
        int revealed = revealedTo.values().stream().mapToInt(Set::size).sum();
        return "fallback bật: " + enabled + ", Raytrace API: "
                + (raytrace == null ? "không kết nối" : raytrace.state())
                + ", đang theo dõi (giấu): " + pending + ", đã lộ trong phiên: " + revealed
                + ", tổng container đã biết: " + containers.size() + ", người chơi có tác vụ: " + tasks.size();
    }
}
