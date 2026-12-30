package com.legendary.addon;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Nâng cấp config.yml từ phiên bản cũ lên {@link #CURRENT_VERSION} mà KHÔNG làm mất giá trị người dùng đã chỉnh:
 * sao lưu thành {@code config.yml.bak-v<N>}, thêm các khóa còn thiếu (kèm chú thích) từ bản mặc định đi kèm plugin,
 * sửa thông điệp mặc định cũ còn ghi cứng "(Fabric 1.20.4)" nếu người dùng chưa tùy chỉnh nó, rồi ghi tệp mới nguyên tử.
 * Thất bại khi ghi (ví dụ ổ đĩa chỉ-đọc) KHÔNG làm plugin tắt: Settings.from vẫn dùng giá trị mặc định cho khóa thiếu.
 */
final class ConfigMigrator {

    static final int CURRENT_VERSION = 6;

    /** Giá trị mặc định cũ (v3.0.0) chứa tên phiên bản Minecraft ghi cứng. Chỉ thay nếu người dùng chưa sửa. */
    static final String OLD_KICK_MISSING_DEFAULT =
            "<red>Server yêu cầu bạn cài mod <yellow>LegendaryMod</yellow> (Fabric 1.20.4) để vào chơi.<newline><gray>Hãy liên hệ staff để lấy file mod.</gray>";

    record Result(boolean migrated, int fromVersion, Path backup, List<String> addedKeys, String warning) {
        static Result unchanged(int version) {
            return new Result(false, version, null, List.of(), null);
        }
    }

    private ConfigMigrator() {
    }

    static Result migrate(JavaPlugin plugin) throws InvalidConfigurationException, IOException {
        File file = new File(plugin.getDataFolder(), "config.yml");
        YamlConfiguration user = new YamlConfiguration();
        user.options().parseComments(true);
        user.load(file);
        int version = user.getInt("config-version", 1);
        if (version >= CURRENT_VERSION) {
            return Result.unchanged(version);
        }

        YamlConfiguration defaults = new YamlConfiguration();
        defaults.options().parseComments(true);
        InputStream resource = plugin.getResource("config.yml");
        if (resource == null) {
            return new Result(false, version, null, List.of(), "Không tìm thấy config.yml mặc định trong jar, bỏ qua nâng cấp.");
        }
        try (Reader reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            defaults.load(reader);
        }

        List<String> added = new ArrayList<>();
        migrateLegacyBrandText(user, defaults, added);
        if (version < 5) {
            tuneLegacyAntiEspDefaults(user, defaults, added);
        }
        for (String key : defaults.getKeys(true)) {
            if (defaults.isConfigurationSection(key) || user.contains(key)) {
                continue;
            }
            user.set(key, defaults.get(key));
            user.setComments(key, defaults.getComments(key));
            user.setInlineComments(key, defaults.getInlineComments(key));
            added.add(key);
        }
");
        user.set("config-version", CURRENT_VERSION);

        Path backup = uniqueBackup(file.toPath(), version);
        try {
            Files.copy(file.toPath(), backup);
            Path tmp = Files.createTempFile(file.toPath().getParent(), "config", ".tmp");
            try {
                user.save(tmp.toFile());
                Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException ex) {
            return new Result(false, version, null, List.of(),
                    "Không ghi được config.yml đã nâng cấp (" + ex.getMessage() + "). Plugin vẫn chạy với giá trị mặc định cho khóa còn thiếu.");
        }
        return new Result(true, version, backup, List.copyOf(added), null);
    }

    /**
     * Rebrand only the exact defaults shipped by the previous release. Any customized text is retained.
     */
    static void migrateLegacyBrandText(YamlConfiguration user, YamlConfiguration defaults, List<String> added) {
        migrateLegacyValue(user, defaults, added, "messages.prefix",
                "<gradient:#ffaa00:#ff5500><bold>[Legendary Add-on]</bold></gradient> ");
        migrateLegacyValue(user, defaults, added, "messages.kick-missing-mod",
                "<red>Server yêu cầu bạn cài mod <yellow>LegendaryMod</yellow> để vào chơi.<newline><gray>Hãy liên hệ staff để lấy file mod.</gray>");
        migrateLegacyValue(user, defaults, added, "messages.kick-invalid-mod",
                "<red>Mod <yellow>LegendaryMod</yellow> của bạn không hợp lệ hoặc đã cũ.<newline><gray>Hãy cài lại phiên bản mới nhất do staff cung cấp.</gray>");
        migrateLegacyValue(user, defaults, added, "messages.verification-pending",
                "<yellow>Bạn chưa được xác minh mod <white>LegendaryMod</white>, nên chưa thể tương tác. Hãy chờ vài giây hoặc cài lại mod.</yellow>");
        if (OLD_KICK_MISSING_DEFAULT.equals(user.getString("messages.kick-missing-mod"))) {
            user.set("messages.kick-missing-mod", defaults.getString("messages.kick-missing-mod"));
            added.add("messages.kick-missing-mod (thay mặc định Fabric 1.20.4 cũ)");
        }
    }

    private static void migrateLegacyValue(YamlConfiguration user, YamlConfiguration defaults,
                                           List<String> added, String key, String previousDefault) {
        if (!previousDefault.equals(user.getString(key))) {
            return;
        }
        user.set(key, defaults.getString(key));
        user.setComments(key, defaults.getComments(key));
        user.setInlineComments(key, defaults.getInlineComments(key));
        added.add(key + " (rebranded)");
    }

    /**
     * Tune only the exact old defaults shipped by v4. Any other value is treated as user customization.
     */
    static void tuneLegacyAntiEspDefaults(YamlConfiguration user, YamlConfiguration defaults, List<String> added) {
        tuneLegacyValue(user, defaults, added, "anti-esp.entity-occlusion.update-interval-ticks", 20);
        tuneLegacyValue(user, defaults, added, "anti-esp.entity-occlusion.max-checks-per-pass", 48);
    }

    private static void tuneLegacyValue(YamlConfiguration user, YamlConfiguration defaults,
                                        List<String> added, String key, int previousDefault) {
        Object value = user.get(key);
        if (!(value instanceof Number number) || number.intValue() != previousDefault) {
            return;
        }
        int optimized = defaults.getInt(key, previousDefault);
        if (optimized == previousDefault) {
            return;
        }
        user.set(key, optimized);
        user.setComments(key, defaults.getComments(key));
        user.setInlineComments(key, defaults.getInlineComments(key));
        added.add(key + " (tuned from legacy default " + previousDefault + " to " + optimized + ")");
    }

    private static Path uniqueBackup(Path config, int version) {
        Path dir = config.getParent();
        Path candidate = dir.resolve("config.yml.bak-v" + version);
        int n = 2;
        while (Files.exists(candidate)) {
            candidate = dir.resolve("config.yml.bak-v" + version + "-" + n++);
        }
        return candidate;
    }
}
