package com.legendary.addon;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AntiEspSettingsTest {

    @Test
    void standaloneAntiEspDefaultsAreEnabledAndLegacyVisualGuardIsOff() {
        Settings settings = Settings.from(new YamlConfiguration());

        assertTrue(settings.entityOcclusionEnabled());
        assertEquals(64, settings.entityOcclusionRange());
        assertEquals(20, settings.entityOcclusionIntervalTicks());
        assertEquals(48, settings.entityOcclusionMaxChecksPerPass());
        assertTrue(settings.interactionGuardEnabled());
        assertFalse(settings.containerGuardEnabled());
    }

    @Test
    void antiEspRangesAreClampedToSafeBounds() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("anti-esp.entity-occlusion.max-distance", 500);
        yaml.set("anti-esp.entity-occlusion.update-interval-ticks", 1);
        yaml.set("anti-esp.entity-occlusion.max-checks-per-pass", 1000);
        Settings settings = Settings.from(yaml);

        assertEquals(128, settings.entityOcclusionRange());
        assertEquals(2, settings.entityOcclusionIntervalTicks());
        assertEquals(128, settings.entityOcclusionMaxChecksPerPass());
    }
}
