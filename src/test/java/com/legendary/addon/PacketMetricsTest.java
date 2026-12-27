package com.legendary.addon;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PacketMetricsTest {

    @Test
    void classifiesSensitiveOutboundPacketFamilies() {
        assertEquals(PacketMetrics.Category.CHUNK_DATA, PacketMetrics.categoryFor("CHUNK_DATA"));
        assertEquals(PacketMetrics.Category.BLOCK_ENTITY_DATA, PacketMetrics.categoryFor("BLOCK_ENTITY_DATA"));
        assertEquals(PacketMetrics.Category.BLOCK_UPDATES, PacketMetrics.categoryFor("MULTI_BLOCK_CHANGE"));
        assertEquals(PacketMetrics.Category.ENTITY_SPAWNS, PacketMetrics.categoryFor("SPAWN_ENTITY"));
        assertEquals(PacketMetrics.Category.ENTITY_STATE, PacketMetrics.categoryFor("ENTITY_METADATA"));
        assertEquals(PacketMetrics.Category.HIDDEN_ACTIVITY, PacketMetrics.categoryFor("LEVEL_EVENT"));
        assertNull(PacketMetrics.categoryFor("KEEP_ALIVE"));
    }

    @Test
    void recordsConcurrentSafePerPlayerCountersAndCanReleaseSessionState() {
        PacketMetrics metrics = new PacketMetrics();
        UUID player = UUID.randomUUID();

        metrics.record(player, "CHUNK_DATA");
        metrics.record(player, "BLOCK_ENTITY_DATA");
        metrics.record(player, "BLOCK_ENTITY_DATA");
        metrics.record(player, "ENTITY_METADATA");

        PacketMetrics.Snapshot snapshot = metrics.snapshot(player);
        assertEquals(1, snapshot.chunks());
        assertEquals(2, snapshot.blockEntities());
        assertEquals(1, snapshot.entityState());
        assertEquals(4, snapshot.totalTracked());

        metrics.reset(player);
        assertEquals(0, metrics.snapshot(player).totalTracked());
    }
}
