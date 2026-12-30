package com.legendary.addon;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.Messenger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

public final class LegendaryAddonPlugin extends JavaPlugin {

    public static final String PERM_ADMIN = "legendary.addon.admin";
    public static final String PERM_NOTIFY = "legendary.addon.notify";
    /** Bỏ qua riêng việc xác minh mod (handshake) - dùng cho người chơi không cài được mod, ví dụ qua Geyser. */
    public static final String PERM_BYPASS = "legendary.addon.bypass.handshake";
    /** Bỏ qua riêng việc giấu rương/thùng (container-guard) - thấy container thật ngay, không cần lại gần. */
    public static final String PERM_CONTAINER_BYPASS = "legendary.addon.bypass.containerguard";
    public static final String PERM_ANTIESP_BYPASS = "legendary.addon.bypass.antiesp";

    private volatile Settings settings;
    private AllowlistManager allowlist;
    private StaffNotifier notifier;
    private HandshakeService service;
    private ContainerGuardManager containerGuard;
    private VerificationGateListener gateListener;
    private EntityOcclusionManager entityOcclusion;
    private InteractionGuardListener interactionGuard;

    @Override
    public void onEnable() {
        try {
            startUp();
        } catch (RuntimeException ex) {
            getComponentLogger().error("Aetheris khởi động thất bại, plugin sẽ tự tắt.", ex);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private void startUp() {
        migrateLegacyDataFolder();
        saveDefaultConfig();
        try {
            ConfigMigrator.Result migration = ConfigMigrator.migrate(this);
            if (migration.migrated()) {
                getComponentLogger().info("Đã nâng cấp config.yml từ phiên bản {} lên {}; bản sao lưu: {}; khóa mới: {}.",
                        migration.fromVersion(), ConfigMigrator.CURRENT_VERSION, migration.backup().getFileName(), migration.addedKeys());
            } else if (migration.warning() != null) {
                getComponentLogger().warn(migration.warning());
            }
        } catch (IOException | InvalidConfigurationException ex) {
            getComponentLogger().error("config.yml không đọc được ({}). Plugin sẽ tự tắt; hãy sửa file rồi khởi động lại.",
                    shorten(ex.getMessage()));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // Đọc config.yml NGHIÊM NGẶT: nếu file hỏng thì tắt plugin thay vì chạy với cấu hình sai.
        try {
            settings = loadSettingsFromDisk();
        } catch (IOException | InvalidConfigurationException ex) {
            getComponentLogger().error("config.yml không đọc được ({}). Plugin sẽ tự tắt; hãy sửa file rồi khởi động lại.",
                    shorten(ex.getMessage()));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        registerPermissions();

        allowlist = new AllowlistManager(this);
        allowlist.loadBlocking();
        notifier = new StaffNotifier(this);
        HandshakeCodec.ServerIdentity identity;
        try {
            ServerKeyStore.LoadResult loaded = ServerKeyStore.loadOrCreate(getDataFolder().toPath().resolve("keys"), settings.keyId());
            identity = loaded.identity();
            if (loaded.created()) {
                getComponentLogger().info("Đã tạo cặp khóa Ed25519 mới cho keyId {}.", identity.keyId());
            }
            if (loaded.migratedFromV3()) {
                getComponentLogger().info("Đã chuyển khóa v3 cũ sang keyId 1 (giữ nguyên khóa; bản sao lưu *.v3.bak). "
                        + "Trust Anchor của mod chỉ cần đổi sang định dạng 'keyId:base64'.");
            }
        } catch (IOException | java.security.GeneralSecurityException ex) {
            getComponentLogger().error("Không tạo/đọc được cặp khóa Ed25519 của server. Plugin sẽ tự tắt.", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getComponentLogger().info("Dòng Trust Anchor cho mod (khóa công khai, cũng in bởi /aetheris exportkey): {}", identity.trustAnchorLine());
        if (settings.gateEnabled() && !settings.kickIfMissingMod()) {
            getComponentLogger().warn("verification-gate.enabled=true nhưng handshake.kick-if-missing-mod=false: người chơi không có mod "
                    + "sẽ ở lại server nhưng bị chặn tương tác vĩnh viễn (PENDING). Hãy chắc đây là điều bạn muốn.");
        }
        service = new HandshakeService(this, allowlist, notifier, identity);

        // Standalone AntiESP layer: Paper API only; no companion plugin is required.
        entityOcclusion = new EntityOcclusionManager(this);
        entityOcclusion.applySettings(settings);
        getServer().getPluginManager().registerEvents(entityOcclusion, this);
        interactionGuard = new InteractionGuardListener(this);
        interactionGuard.applySettings(settings);
        getServer().getPluginManager().registerEvents(interactionGuard, this);

        // Legacy visual disguise only; it is not a chunk or block-entity packet filter.
        containerGuard = new ContainerGuardManager(this);
        containerGuard.applySettings(settings);

        Messenger messenger = getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(this, HandshakeCodec.CHALLENGE_CHANNEL);
        messenger.registerIncomingPluginChannel(this, HandshakeCodec.RESPONSE_CHANNEL, new ResponseListener(service));
        getServer().getPluginManager().registerEvents(new PlayerListener(service, containerGuard), this);
        getServer().getPluginManager().registerEvents(new BlockGuardListener(containerGuard), this);
        gateListener = new VerificationGateListener(this, service);
        getServer().getPluginManager().registerEvents(gateListener, this);

        // Brigadier: Paper tự gỡ lệnh khi plugin tắt, không cần dọn CommandMap.
        LegendaryCommand legendaryCommand = new LegendaryCommand(this, service, allowlist, containerGuard);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(legendaryCommand.build(), "Quản lý Aetheris", LegendaryCommand.ALIASES));

        // Trường hợp plugin được nạp khi đã có người online (ví dụ /reload): bắt đầu kiểm tra cho họ.
        for (Player online : Bukkit.getOnlinePlayers()) {
            service.start(online);
            if (online.getListeningPluginChannels().contains(HandshakeCodec.CHALLENGE_CHANNEL)) {
                service.onChannelRegistered(online);
            }
            containerGuard.start(online);
            containerGuard.catchUp(online, settings.containerGuardCatchupRadiusChunks());
        }
        getComponentLogger().info(
                "Aetheris đã bật. Allowlist có {} modid, timeout {} giây, nhịp tim {}, kick khi thiếu mod: {}.",
                allowlist.modCount(), settings.timeoutSeconds(),
                settings.heartbeatMinutes() > 0 ? settings.heartbeatMinutes() + " phút" : "tắt",
                settings.kickIfMissingMod());
    }

    @Override
    public void onDisable() {
        if (service != null) {
            service.shutdown();
        }
        if (containerGuard != null) {
            containerGuard.shutdown();
        }
        if (entityOcclusion != null) {
            entityOcclusion.shutdown();
        }
        // Ghi nốt dữ liệu còn chờ: task async của plugin bị hủy ngay khi plugin tắt.
        if (allowlist != null) {
            allowlist.flushBlocking();
        }
        if (notifier != null) {
            notifier.flushBlocking();
        }
        if (gateListener != null) {
            gateListener.shutdown();
        }
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this);
        unregisterPermissions();
    }

    /**
     * The plugin descriptor now uses the AetherisPaper data folder. Copy legacy user data once,
     * without overwriting files already present in the new folder and without deleting the old folder.
     */
    private void migrateLegacyDataFolder() {
        File newFolder = getDataFolder();
        File parent = newFolder.getParentFile();
        if (parent == null) {
            return;
        }
        Path legacyFolder = parent.toPath().resolve("LegendaryPluginAddon");
        Path currentFolder = newFolder.toPath();
        if (!Files.isDirectory(legacyFolder) || legacyFolder.equals(currentFolder)) {
            return;
        }
        int copied = 0;
        try (var paths = Files.walk(legacyFolder)) {
            for (Path source : paths.filter(Files::isRegularFile).toList()) {
                if (source.getFileName().toString().endsWith(".tmp")) {
                    continue;
                }
                Path target = currentFolder.resolve(legacyFolder.relativize(source));
                Files.createDirectories(target.getParent());
                if (Files.notExists(target)) {
                    Files.copy(source, target, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                    copied++;
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Không thể chuyển dữ liệu từ plugins/LegendaryPluginAddon sang plugins/AetherisPaper; dừng để tránh chạy thiếu khóa/cấu hình.", ex);
        }
        if (copied > 0) {
            getComponentLogger().info("Đã sao chép {} tệp dữ liệu cũ từ plugins/LegendaryPluginAddon sang plugins/AetherisPaper. "
                    + "Thư mục cũ vẫn được giữ nguyên; file đã tồn tại ở thư mục mới không bị ghi đè.", copied);
        }
    }

    /** Đọc config.yml trực tiếp từ đĩa; ném lỗi nếu file không phải YAML hợp lệ (không rơi về giá trị mặc định). */
    private Settings loadSettingsFromDisk() throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(new File(getDataFolder(), "config.yml"));
        return Settings.from(yaml);
    }

    private static String shorten(String message) {
        if (message == null || message.isBlank()) {
            return "định dạng YAML không hợp lệ";
        }
        String firstLine = message.lines().findFirst().orElse(message).trim();
        return firstLine.length() > 160 ? firstLine.substring(0, 160) + "…" : firstLine;
    }

    /**
     * Nạp lại config.yml ở luồng async. Nếu file lỗi thì GIỮ NGUYÊN cấu hình đang chạy.
     * callback(null) = thành công, callback(lỗi) = thất bại. Callback chạy ở main thread.
     */
    public void reloadSettingsAsync(Consumer<String> callback) {
        if (!isEnabled()) {
            return;
        }
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            Settings loaded = null;
            String error = null;
            try {
                loaded = loadSettingsFromDisk();
            } catch (IOException | InvalidConfigurationException ex) {
                error = shorten(ex.getMessage());
            }
            final Settings result = loaded;
            final String message = error;
            if (!isEnabled()) {
                return;
            }
            Bukkit.getGlobalRegionScheduler().run(this, sync -> {
                if (result != null) {
                    if (service != null && result.keyId() != service.identity().keyId()) {
                        getComponentLogger().warn("handshake.key-id đã đổi ({} -> {}) nhưng /aetheris reload KHÔNG đổi khóa đang dùng; "
                                + "hãy khởi động lại server để áp dụng.", service.identity().keyId(), result.keyId());
                    }
                    settings = result;
                    if (containerGuard != null) {
                        containerGuard.applySettings(result);
                    }
                    if (entityOcclusion != null) {
                        entityOcclusion.applySettings(result);
                    }
                    if (interactionGuard != null) {
                        interactionGuard.applySettings(result);
                    }
                }
                callback.accept(message);
            });
        });
    }

    public Settings settings() {
        return settings;
    }

    public HandshakeService service() {
        return service;
    }

    public ContainerGuardManager containerGuard() {
        return containerGuard;
    }

    public EntityOcclusionManager entityOcclusion() {
        return entityOcclusion;
    }

    public InteractionGuardListener interactionGuard() {
        return interactionGuard;
    }

    private void registerPermissions() {
        PluginManager manager = getServer().getPluginManager();
        addPermission(manager, PERM_ADMIN, "Dùng lệnh /aetheris", PermissionDefault.OP);
        addPermission(manager, PERM_NOTIFY, "Nhận cảnh báo mod chưa được duyệt", PermissionDefault.OP);
        addPermission(manager, PERM_BYPASS, "Bỏ qua việc xác minh mod (handshake)", PermissionDefault.FALSE);
        addPermission(manager, PERM_CONTAINER_BYPASS, "Thấy container thật ngay, không bị giấu/chờ lại gần", PermissionDefault.OP);
        addPermission(manager, PERM_ANTIESP_BYPASS, "Bỏ qua lớp Entity Occlusion và Interaction Guard", PermissionDefault.OP);
    }

    private void unregisterPermissions() {
        PluginManager manager = getServer().getPluginManager();
        for (String name : new String[]{PERM_ADMIN, PERM_NOTIFY, PERM_BYPASS, PERM_CONTAINER_BYPASS, PERM_ANTIESP_BYPASS}) {
            Permission permission = manager.getPermission(name);
            if (permission != null) {
                manager.removePermission(permission);
            }
        }
    }

    private static void addPermission(PluginManager manager, String name, String description, PermissionDefault def) {
        if (manager.getPermission(name) == null) {
            manager.addPermission(new Permission(name, description, def));
        }
    }
}
