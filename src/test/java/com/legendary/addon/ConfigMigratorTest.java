package com.legendary.addon;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigMigratorTest {

    @Test
    void migrationTunesOnlyThePreviousShippedDefaults() {
        YamlConfiguration user = new YamlConfiguration();
        user.set("anti-esp.entity-occlusion.update-interval-ticks", 20);
        user.set("anti-esp.entity-occlusion.max-checks-per-pass", 48);

        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("anti-esp.entity-occlusion.update-interval-ticks", 30);
        defaults.set("anti-esp.entity-occlusion.max-checks-per-pass", 32);

        List<String> changed = new ArrayList<>();
        ConfigMigrator.tuneLegacyAntiEspDefaults(user, defaults, changed);

        assertEquals(30, user.getInt("anti-esp.entity-occlusion.update-interval-ticks"));
        assertEquals(32, user.getInt("anti-esp.entity-occlusion.max-checks-per-pass"));
        assertEquals(2, changed.size());
    }

    @Test
    void migrationRebrandsOnlyUnmodifiedLegacyDefaults() {
        YamlConfiguration user = new YamlConfiguration();
        user.set("messages.prefix", "<gradient:#ffaa00:#ff5500><bold>[Legendary Add-on]</bold></gradient> ");
        user.set("messages.kick-missing-mod", "<red>Server yêu cầu bạn cài mod <yellow>LegendaryMod</yellow> để vào chơi.<newline><gray>Hãy liên hệ staff để lấy file mod.</gray>");
        user.set("messages.kick-invalid-mod", "<red>custom invalid message</red>");
        user.set("messages.verification-pending", "<yellow>Bạn chưa được xác minh mod <white>LegendaryMod</white>, nên chưa thể tương tác. Hãy chờ vài giây hoặc cài lại mod.</yellow>");

        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("messages.prefix", "<gradient:#00c8ff:#8b5cff><bold>[Aetheris]</bold></gradient> ");
        defaults.set("messages.kick-missing-mod", "<red>Aetheris missing</red>");
        defaults.set("messages.kick-invalid-mod", "<red>Aetheris invalid</red>");
        defaults.set("messages.verification-pending", "<yellow>Aetheris pending</yellow>");

        List<String> changed = new ArrayList<>();
        ConfigMigrator.migrateLegacyBrandText(user, defaults, changed);

        assertEquals(defaults.getString("messages.prefix"), user.getString("messages.prefix"));
        assertEquals(defaults.getString("messages.kick-missing-mod"), user.getString("messages.kick-missing-mod"));
        assertEquals("<red>custom invalid message</red>", user.getString("messages.kick-invalid-mod"));
        assertEquals(defaults.getString("messages.verification-pending"), user.getString("messages.verification-pending"));
        assertEquals(3, changed.size());
    }

    @Test
    void migrationPreservesCustomizedAntiEspValues() {
        YamlConfiguration user = new YamlConfiguration();
        user.set("anti-esp.entity-occlusion.update-interval-ticks", 25);
        user.set("anti-esp.entity-occlusion.max-checks-per-pass", 40);

        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("anti-esp.entity-occlusion.update-interval-ticks", 30);
        defaults.set("anti-esp.entity-occlusion.max-checks-per-pass", 32);

        List<String> changed = new ArrayList<>();
        ConfigMigrator.tuneLegacyAntiEspDefaults(user, defaults, changed);

        assertEquals(25, user.getInt("anti-esp.entity-occlusion.update-interval-ticks"));
        assertEquals(40, user.getInt("anti-esp.entity-occlusion.max-checks-per-pass"));
        assertTrue(changed.isEmpty());
    }
}
