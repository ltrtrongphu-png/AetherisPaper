package com.legendary.addon;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Bản chụp bất biến của config.yml. Được thay thế nguyên khối khi /legendary reload. */
public final class Settings {

    private final int timeoutSeconds;
    private final int heartbeatMinutes;
    private final boolean kickIfMissingMod;
    private final int maxListedMods;
    private final boolean notifyConsole;
    private final boolean notifyMissingMod;
    private final boolean logToFile;
    private final Component prefix;
    private final Component kickMissingMessage;
    private final Component kickInvalidMessage;
    private final boolean containerGuardEnabled;
    private final Set<Material> containerGuardTypes;
    private final Material containerGuardDisguiseMaterial;
    private final int containerGuardRevealRadius;
    private final int containerGuardCheckIntervalTicks;
    private final int containerGuardPlaceNotifyRadius;
    private final int containerGuardCatchupRadiusChunks;
    private final int keyId;
    private final boolean gateEnabled;
    private final boolean gateRevertOnHeartbeatFailure;
    private final int gateMessageCooldownSeconds;
    private final Component gatePendingMessage;
    private final boolean entityOcclusionEnabled;
    private final int entityOcclusionRange;
    private final int entityOcclusionIntervalTicks;
    private final int entityOcclusionMaxChecksPerPass;
    private final boolean interactionGuardEnabled;

    private Settings(int timeoutSeconds, int heartbeatMinutes, boolean kickIfMissingMod,
                     int maxListedMods, boolean notifyConsole, boolean notifyMissingMod, boolean logToFile,
                     Component prefix, Component kickMissingMessage, Component kickInvalidMessage,
                     boolean containerGuardEnabled, Set<Material> containerGuardTypes, Material containerGuardDisguiseMaterial,
                     int containerGuardRevealRadius, int containerGuardCheckIntervalTicks, int containerGuardPlaceNotifyRadius,
                     int containerGuardCatchupRadiusChunks,
                     int keyId, boolean gateEnabled, boolean gateRevertOnHeartbeatFailure,
                     int gateMessageCooldownSeconds, Component gatePendingMessage,
                     boolean entityOcclusionEnabled, int entityOcclusionRange,
                     int entityOcclusionIntervalTicks, int entityOcclusionMaxChecksPerPass,
                     boolean interactionGuardEnabled) {
        this.timeoutSeconds = timeoutSeconds;
        this.heartbeatMinutes = heartbeatMinutes;
        this.kickIfMissingMod = kickIfMissingMod;
        this.maxListedMods = maxListedMods;
        this.notifyConsole = notifyConsole;
        this.notifyMissingMod = notifyMissingMod;
        this.logToFile = logToFile;
        this.prefix = prefix;
        this.kickMissingMessage = kickMissingMessage;
        this.kickInvalidMessage = kickInvalidMessage;
        this.containerGuardEnabled = containerGuardEnabled;
        this.containerGuardTypes = containerGuardTypes;
        this.containerGuardDisguiseMaterial = containerGuardDisguiseMaterial;
        this.containerGuardRevealRadius = containerGuardRevealRadius;
        this.containerGuardCheckIntervalTicks = containerGuardCheckIntervalTicks;
        this.containerGuardPlaceNotifyRadius = containerGuardPlaceNotifyRadius;
        this.containerGuardCatchupRadiusChunks = containerGuardCatchupRadiusChunks;
        this.keyId = keyId;
        this.gateEnabled = gateEnabled;
        this.gateRevertOnHeartbeatFailure = gateRevertOnHeartbeatFailure;
        this.gateMessageCooldownSeconds = gateMessageCooldownSeconds;
        this.gatePendingMessage = gatePendingMessage;
        this.entityOcclusionEnabled = entityOcclusionEnabled;
        this.entityOcclusionRange = entityOcclusionRange;
        this.entityOcclusionIntervalTicks = entityOcclusionIntervalTicks;
        this.entityOcclusionMaxChecksPerPass = entityOcclusionMaxChecksPerPass;
        this.interactionGuardEnabled = interactionGuardEnabled;
    }

    public static Settings from(FileConfiguration config) {
        MiniMessage mini = MiniMessage.miniMessage();
        return new Settings(
                clamp(config.getInt("handshake.timeout-seconds", 10), 3, 120),
                clampOrZero(config.getInt("handshake.heartbeat-minutes", 20), 5, 180),
                config.getBoolean("handshake.kick-if-missing-mod", true),
                clamp(config.getInt("alerts.max-listed-mods", 12), 1, 50),
                config.getBoolean("alerts.notify-console", true),
                config.getBoolean("alerts.notify-missing-mod", true),
                config.getBoolean("alerts.log-to-file", true),
                mini.deserialize(config.getString("messages.prefix", "<gold>[LegendaryPlugin Add-on]</gold> ")),
                mini.deserialize(config.getString("messages.kick-missing-mod",
                        "<red>Server yêu cầu bạn cài mod LegendaryPlugin Add-on để vào chơi.</red>")),
                mini.deserialize(config.getString("messages.kick-invalid-mod",
                        "<red>Mod LegendaryPlugin Add-on của bạn không hợp lệ hoặc đã cũ.</red>")),
                config.getBoolean("container-guard.enabled", false),
                parseMaterials(config.getStringList("container-guard.container-types"), DEFAULT_CONTAINER_TYPES),
                parseMaterial(config.getString("container-guard.disguise-material", "STONE"), Material.STONE),
                clamp(config.getInt("container-guard.reveal-radius", 12), 4, 48),
                clamp(config.getInt("container-guard.check-interval-ticks", 10), 5, 200),
                clamp(config.getInt("container-guard.place-notify-radius", 128), 16, 256),
                clamp(config.getInt("container-guard.catchup-radius-chunks", 10), 2, 32),
                clamp(config.getInt("handshake.key-id", 1), 0, 255),
                config.getBoolean("verification-gate.enabled", true),
                config.getBoolean("verification-gate.revert-on-heartbeat-failure", false),
                clamp(config.getInt("verification-gate.message-cooldown-seconds", 3), 1, 60),
                mini.deserialize(config.getString("messages.verification-pending", DEFAULT_PENDING_MESSAGE)),
                config.getBoolean("anti-esp.entity-occlusion.enabled", true),
                clamp(config.getInt("anti-esp.entity-occlusion.max-distance", 64), 8, 128),
                clamp(config.getInt("anti-esp.entity-occlusion.update-interval-ticks", 30), 10, 40),
                clamp(config.getInt("anti-esp.entity-occlusion.max-checks-per-pass", 32), 8, 128),
                config.getBoolean("anti-esp.interaction-guard.enabled", true));
    }

    static final String DEFAULT_PENDING_MESSAGE =
            "<yellow>Bạn chưa được xác minh mod <white>LegendaryMod</white>, nên chưa thể tương tác. Hãy chờ vài giây hoặc cài lại mod.</yellow>";

    /** Dùng khi container-types rỗng hoặc thiếu trong config.yml (ví dụ file cũ từ bản trước). */
    private static final List<String> DEFAULT_CONTAINER_TYPES = List.of(
            "CHEST", "TRAPPED_CHEST", "BARREL", "ENDER_CHEST",
            "SHULKER_BOX", "WHITE_SHULKER_BOX", "ORANGE_SHULKER_BOX", "MAGENTA_SHULKER_BOX",
            "LIGHT_BLUE_SHULKER_BOX", "YELLOW_SHULKER_BOX", "LIME_SHULKER_BOX", "PINK_SHULKER_BOX",
            "GRAY_SHULKER_BOX", "LIGHT_GRAY_SHULKER_BOX", "CYAN_SHULKER_BOX", "PURPLE_SHULKER_BOX",
            "BLUE_SHULKER_BOX", "BROWN_SHULKER_BOX", "GREEN_SHULKER_BOX", "RED_SHULKER_BOX", "BLACK_SHULKER_BOX");

    /** Bỏ qua (và báo log) tên material không hợp lệ thay vì làm cả plugin khởi động thất bại. */
    private static Set<Material> parseMaterials(List<String> names, List<String> fallback) {
        List<String> source = names == null || names.isEmpty() ? fallback : names;
        Set<Material> result = EnumSet.noneOf(Material.class);
        for (String name : source) {
            Material material = parseMaterial(name, null);
            if (material != null) {
                result.add(material);
            }
        }
        return result;
    }

    private static Material parseMaterial(String name, Material fallback) {
        if (name == null) {
            return fallback;
        }
        try {
            return Material.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 0 hoặc số âm nghĩa là "tắt" và được giữ nguyên là 0; giá trị dương bị ép vào [min, max]. */
    private static int clampOrZero(int value, int min, int max) {
        return value <= 0 ? 0 : clamp(value, min, max);
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    /** Số phút giữa hai lần xác minh định kỳ trong suốt phiên chơi; 0 nghĩa là tắt (chỉ xác minh lúc vào). */
    public int heartbeatMinutes() {
        return heartbeatMinutes;
    }

    public boolean kickIfMissingMod() {
        return kickIfMissingMod;
    }

    public int maxListedMods() {
        return maxListedMods;
    }

    public boolean notifyConsole() {
        return notifyConsole;
    }

    public boolean notifyMissingMod() {
        return notifyMissingMod;
    }

    public boolean logToFile() {
        return logToFile;
    }

    public Component prefix() {
        return prefix;
    }

    public Component kickMissingMessage() {
        return kickMissingMessage;
    }

    public Component kickInvalidMessage() {
        return kickInvalidMessage;
    }

    public boolean containerGuardEnabled() {
        return containerGuardEnabled;
    }

    public Set<Material> containerGuardTypes() {
        return containerGuardTypes;
    }

    public Material containerGuardDisguiseMaterial() {
        return containerGuardDisguiseMaterial;
    }

    public int containerGuardRevealRadius() {
        return containerGuardRevealRadius;
    }

    public int containerGuardCheckIntervalTicks() {
        return containerGuardCheckIntervalTicks;
    }

    public int containerGuardPlaceNotifyRadius() {
        return containerGuardPlaceNotifyRadius;
    }

    public boolean entityOcclusionEnabled() {
        return entityOcclusionEnabled;
    }

    public int entityOcclusionRange() {
        return entityOcclusionRange;
    }

    public int entityOcclusionIntervalTicks() {
        return entityOcclusionIntervalTicks;
    }

    public int entityOcclusionMaxChecksPerPass() {
        return entityOcclusionMaxChecksPerPass;
    }

    public boolean interactionGuardEnabled() {
        return interactionGuardEnabled;
    }

    /** keyId của khóa Ed25519 dùng để ký challenge (0..255). Đổi giá trị này cần KHỞI ĐỘNG LẠI, /legendary reload không áp dụng. */
    public int keyId() {
        return keyId;
    }

    public boolean gateEnabled() {
        return gateEnabled;
    }

    public boolean gateRevertOnHeartbeatFailure() {
        return gateRevertOnHeartbeatFailure;
    }

    public int gateMessageCooldownSeconds() {
        return gateMessageCooldownSeconds;
    }

    public Component gatePendingMessage() {
        return gatePendingMessage;
    }

    /** Bán kính (chunk) quét lại khi plugin bật lúc người chơi đã online - xem ContainerGuardManager#catchUp. */
    public int containerGuardCatchupRadiusChunks() {
        return containerGuardCatchupRadiusChunks;
    }
}
