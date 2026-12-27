package com.legendary.addon;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Low-cost, thread-safe outbound packet counters. PacketEvents invokes this from network threads;
 * this class deliberately stores only UUIDs, enum buckets and counters (never Bukkit objects).
 */
public final class PacketMetrics {

    public enum Category {
        CHUNK_DATA,
        BLOCK_UPDATES,
        BLOCK_ENTITY_DATA,
        ENTITY_SPAWNS,
        ENTITY_STATE,
        HIDDEN_ACTIVITY
    }

    public record Snapshot(long chunks, long blockUpdates, long blockEntities,
                           long entitySpawns, long entityState, long hiddenActivity) {
        public long totalTracked() {
            return chunks + blockUpdates + blockEntities + entitySpawns + entityState + hiddenActivity;
        }
    }

    private static final class Counters {
        private final LongAdder[] values = new LongAdder[Category.values().length];

        private Counters() {
            for (int i = 0; i < values.length; i++) {
                values[i] = new LongAdder();
            }
        }

        private void increment(Category category) {
            values[category.ordinal()].increment();
        }

        private Snapshot snapshot() {
            return new Snapshot(
                    values[Category.CHUNK_DATA.ordinal()].sum(),
                    values[Category.BLOCK_UPDATES.ordinal()].sum(),
                    values[Category.BLOCK_ENTITY_DATA.ordinal()].sum(),
                    values[Category.ENTITY_SPAWNS.ordinal()].sum(),
                    values[Category.ENTITY_STATE.ordinal()].sum(),
                    values[Category.HIDDEN_ACTIVITY.ordinal()].sum()
            );
        }
    }

    private final ConcurrentMap<UUID, Counters> byPlayer = new ConcurrentHashMap<>();

    public void record(UUID playerId, String packetName) {
        if (playerId == null) {
            return;
        }
        Category category = categoryFor(packetName);
        if (category != null) {
            byPlayer.computeIfAbsent(playerId, ignored -> new Counters()).increment(category);
        }
    }

    public Snapshot snapshot(UUID playerId) {
        Counters counters = byPlayer.get(playerId);
        return counters == null ? new Snapshot(0, 0, 0, 0, 0, 0) : counters.snapshot();
    }

    public void reset(UUID playerId) {
        if (playerId != null) {
            byPlayer.remove(playerId);
        }
    }

    public void clear() {
        byPlayer.clear();
    }

    static Category categoryFor(String packetName) {
        if (packetName == null || packetName.isBlank()) {
            return null;
        }
        String name = packetName.toUpperCase(Locale.ROOT);
        if (name.contains("CHUNK_DATA") || name.contains("LEVEL_CHUNK")) {
            return Category.CHUNK_DATA;
        }
        if (name.contains("BLOCK_ENTITY_DATA") || name.contains("TILE_ENTITY_DATA")) {
            return Category.BLOCK_ENTITY_DATA;
        }
        if (name.contains("BLOCK_CHANGE") || name.contains("MULTI_BLOCK")
                || name.contains("SECTION_BLOCKS_UPDATE")) {
            return Category.BLOCK_UPDATES;
        }
        if (name.startsWith("SPAWN_") || name.contains("ADD_ENTITY") || name.contains("ADD_PLAYER")) {
            return Category.ENTITY_SPAWNS;
        }
        if (name.contains("ENTITY_METADATA") || name.contains("ENTITY_EQUIPMENT")
                || name.contains("ENTITY_TELEPORT") || name.contains("ENTITY_POSITION")
                || name.contains("REL_ENTITY_MOVE") || name.contains("ENTITY_VELOCITY")
                || name.contains("ROTATE_HEAD")) {
            return Category.ENTITY_STATE;
        }
        if (name.contains("SOUND") || name.contains("PARTICLE") || name.contains("BLOCK_EVENT")
                || name.contains("EXPLOSION") || name.contains("LEVEL_EVENT") || name.contains("WORLD_EVENT")) {
            return Category.HIDDEN_ACTIVITY;
        }
        return null;
    }
}
