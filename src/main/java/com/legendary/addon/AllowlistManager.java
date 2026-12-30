package com.legendary.addon;

import com.legendary.addon.HandshakeCodec.ModEntry;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Quản lý allowlist (modid -> các SHA-256 được phép). Đọc/ghi file luôn chạy bất đồng bộ sau khi khởi động. */
public final class AllowlistManager {

    public static final Pattern HASH_PATTERN = Pattern.compile("[0-9a-f]{64}");

    public enum Verdict { UNKNOWN_MOD, HASH_MISMATCH }

    public record Violation(ModEntry entry, Verdict verdict) {
    }

    private final LegendaryAddonPlugin plugin;
    private final Path file;
    private final Object writeLock = new Object();
    /** Nội dung allowlist mới nhất chưa được ghi xuống đĩa (các lần lưu liên tiếp được gộp lại). */
    private final AtomicReference<String> pendingContent = new AtomicReference<>();
    /** Gộp nhiều thay đổi allowlist vào tối đa một tác vụ ghi bất đồng bộ. */
    private final AtomicBoolean writeScheduled = new AtomicBoolean();
    /** Incremented under this manager's monitor whenever a command publishes a new snapshot. */
    private long mutationRevision;
    private volatile Map<String, Set<String>> allowed = Map.of();

    public AllowlistManager(LegendaryAddonPlugin plugin) {
        this.plugin = plugin;
        this.file = plugin.getDataFolder().toPath().resolve("allowlist.yml");
    }

    /** Chỉ gọi trong onEnable (lúc khởi động, chưa có người chơi nên không gây lag). */
    public void loadBlocking() {
        try {
            if (!Files.exists(file)) {
                plugin.saveResource("allowlist.yml", false);
            }
            allowed = readFile();
        } catch (IOException | InvalidConfigurationException ex) {
            plugin.getComponentLogger().error("Không đọc được allowlist.yml, tạm dùng allowlist rỗng.", ex);
            allowed = Map.of();
        }
    }

    /** Đọc lại file ở luồng async rồi gọi callback ở main thread. Một thay đổi lệnh mới luôn thắng reload cũ. */
    public void reloadAsync(Consumer<Boolean> callback) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            Map<String, Set<String>> loaded = null;
            long loadedRevision = -1L;
            try {
                synchronized (this) {
                    synchronized (writeLock) {
                        if (!Files.exists(file)) {
                            plugin.saveResource("allowlist.yml", false);
                        }
                        // A command may have published new data which is waiting for the async writer.
                        // Prefer that latest immutable snapshot over the older on-disk file.
                        String pending = pendingContent.get();
                        loaded = pending == null ? readFile() : readContent(pending);
                        loadedRevision = mutationRevision;
                    }
                }
            } catch (IOException | InvalidConfigurationException ex) {
                plugin.getComponentLogger().error("Reload allowlist.yml thất bại, giữ nguyên danh sách cũ.", ex);
            }
            final Map<String, Set<String>> result = loaded;
            final long resultRevision = loadedRevision;
            if (!plugin.isEnabled()) {
                return; // plugin đã tắt trong lúc đọc file
            }
            Bukkit.getGlobalRegionScheduler().run(plugin, sync -> {
                if (result != null) {
                    synchronized (AllowlistManager.this) {
                        // A later allow/disallow command must not be overwritten by this async read.
                        if (isSnapshotCurrent(resultRevision, mutationRevision)) {
                            allowed = result;
                        }
                    }
                }
                callback.accept(result != null);
            });
        });
    }

    static boolean isSnapshotCurrent(long loadedRevision, long currentRevision) {
        return loadedRevision == currentRevision;
    }

    private Map<String, Set<String>> readFile() throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        return decodeAllowlist(yaml);
    }

    private Map<String, Set<String>> readContent(String content) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(content);
        return decodeAllowlist(yaml);
    }

    private Map<String, Set<String>> decodeAllowlist(YamlConfiguration yaml) {
        ConfigurationSection section = yaml.getConfigurationSection("mods");
        Map<String, Set<String>> result = new HashMap<>();
        if (section == null) {
            return Collections.unmodifiableMap(result);
        }
        for (String key : section.getKeys(false)) {
            List<String> values;
            if (section.isList(key)) {
                values = section.getStringList(key);
            } else if (section.isString(key)) {
                values = List.of(section.getString(key, ""));
            } else {
                values = List.of();
            }
            Set<String> hashes = new HashSet<>();
            for (String value : values) {
                String normalized = value.trim().toLowerCase(Locale.ROOT);
                if (normalized.equals("*") || HASH_PATTERN.matcher(normalized).matches()) {
                    hashes.add(normalized);
                }
            }
            if (!hashes.isEmpty()) {
                result.put(key.trim().toLowerCase(Locale.ROOT), Set.copyOf(hashes));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    public int modCount() {
        return allowed.size();
    }

    /** Trả về danh sách mod chưa được duyệt (rỗng nếu tất cả hợp lệ). */
    public List<Violation> evaluate(Collection<ModEntry> entries) {
        Map<String, Set<String>> snapshot = allowed;
        List<Violation> violations = new ArrayList<>();
        for (ModEntry entry : entries) {
            Set<String> hashes = snapshot.get(entry.modId());
            if (hashes == null) {
                violations.add(new Violation(entry, Verdict.UNKNOWN_MOD));
            } else if (!hashes.contains("*") && (entry.sha256Hex().isEmpty() || !hashes.contains(entry.sha256Hex()))) {
                violations.add(new Violation(entry, Verdict.HASH_MISMATCH));
            }
        }
        return violations;
    }

    /** Cho phép một mod. hashOrWildcard là "*" hoặc SHA-256 hex chữ thường (đã được validate ở nơi gọi). */
    public synchronized boolean allow(String modId, String hashOrWildcard) {
        Map<String, Set<String>> next = copyOfCurrent();
        boolean changed = next.computeIfAbsent(modId.toLowerCase(Locale.ROOT), key -> new TreeSet<>()).add(hashOrWildcard);
        if (changed) {
            publish(next);
        }
        return changed;
    }

    /**
     * Gỡ một mục khỏi allowlist. hashOrWildcard == null: gỡ TOÀN BỘ modid (mọi hash đã duyệt).
     * Khác đi: chỉ gỡ đúng hash/"*" đó, giữ lại các hash khác nếu còn. Trả về true nếu có gỡ được gì.
     */
    public synchronized boolean disallow(String modId, String hashOrWildcard) {
        Map<String, Set<String>> next = copyOfCurrent();
        String key = modId.toLowerCase(Locale.ROOT);
        boolean changed;
        if (hashOrWildcard == null) {
            changed = next.remove(key) != null;
        } else {
            Set<String> hashes = next.get(key);
            changed = hashes != null && hashes.remove(hashOrWildcard);
            if (hashes != null && hashes.isEmpty()) {
                next.remove(key);
            }
        }
        if (changed) {
            publish(next);
        }
        return changed;
    }

    /** Bản chụp chỉ-đọc của allowlist hiện tại, dùng cho /legendary list. */
    public Map<String, Set<String>> snapshot() {
        return allowed;
    }

    /** Cho phép toàn bộ mod trong danh sách. Trả về số mục mới được thêm. */
    public synchronized int allowAll(Collection<ModEntry> entries) {
        Map<String, Set<String>> next = copyOfCurrent();
        int changes = 0;
        for (ModEntry entry : entries) {
            String hash = entry.sha256Hex().isEmpty() ? "*" : entry.sha256Hex();
            if (next.computeIfAbsent(entry.modId(), key -> new TreeSet<>()).add(hash)) {
                changes++;
            }
        }
        if (changes > 0) {
            publish(next);
        }
        return changes;
    }

    private Map<String, Set<String>> copyOfCurrent() {
        Map<String, Set<String>> copy = new TreeMap<>();
        for (Map.Entry<String, Set<String>> entry : allowed.entrySet()) {
            copy.put(entry.getKey(), new TreeSet<>(entry.getValue()));
        }
        return copy;
    }

    private void publish(Map<String, Set<String>> next) {
        mutationRevision++;
        Map<String, Set<String>> frozen = new HashMap<>();
        for (Map.Entry<String, Set<String>> entry : next.entrySet()) {
            frozen.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        allowed = Collections.unmodifiableMap(frozen);
        saveAsync(render(next));
    }

    private static String render(Map<String, Set<String>> data) {
        StringBuilder sb = new StringBuilder();
        sb.append("# LegendaryPlugin Add-on allowlist (tự động ghi bởi plugin)\n");
        sb.append("# \"modid\": danh sách SHA-256 chữ thường của file jar được phép; \"*\" = chấp nhận mọi hash.\n");
        if (data.isEmpty()) {
            sb.append("mods: {}\n");
            return sb.toString();
        }
        sb.append("mods:\n");
        for (Map.Entry<String, Set<String>> entry : data.entrySet()) {
            sb.append("  \"").append(entry.getKey()).append("\":\n");
            for (String hash : entry.getValue()) {
                sb.append("    - \"").append(hash).append("\"\n");
            }
        }
        return sb.toString();
    }

    private void saveAsync(String content) {
        pendingContent.set(content);
        schedulePendingWrite();
    }

    /** Chỉ cho phép một task writer chờ/chạy; thay đổi phát sinh trong lúc ghi sẽ được gom vào lượt kế tiếp. */
    private void schedulePendingWrite() {
        if (!plugin.isEnabled()) {
            flushBlocking(); // plugin đang tắt: không thể lập lịch nữa nên ghi ngay
            return;
        }
        if (!writeScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            Bukkit.getAsyncScheduler().runNow(plugin, task -> {
                try {
                    writePending();
                } finally {
                    writeScheduled.set(false);
                    // Đảm bảo không bỏ sót thay đổi đến đúng lúc writer đang kết thúc.
                    if (pendingContent.get() != null && plugin.isEnabled()) {
                        schedulePendingWrite();
                    }
                }
            });
        } catch (RuntimeException ex) {
            writeScheduled.set(false);
            if (!plugin.isEnabled()) {
                flushBlocking();
            } else {
                plugin.getComponentLogger().error("Không lập lịch được tác vụ ghi allowlist.yml; dữ liệu vẫn nằm trong hàng đợi.",
                        ex);
            }
        }
    }

    /** Ghi đồng bộ phần còn chờ. Chỉ gọi trong onDisable để không mất thay đổi khi tắt server. */
    public void flushBlocking() {
        writePending();
    }

    private void writePending() {
        synchronized (writeLock) {
            // Lấy nội dung BÊN TRONG khóa để hai lần ghi chồng nhau không bao giờ ghi bản cũ đè bản mới.
            String content = pendingContent.getAndSet(null);
            if (content == null) {
                return;
            }
            try {
                Files.createDirectories(file.getParent());
                Path temp = file.resolveSibling("allowlist.yml.tmp");
                Files.writeString(temp, content, StandardCharsets.UTF_8);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                plugin.getComponentLogger().error("Không ghi được allowlist.yml", ex);
            }
        }
    }
}
