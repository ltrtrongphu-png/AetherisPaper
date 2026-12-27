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
