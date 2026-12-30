package com.legendary.addon;

import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityOcclusionPolicyTest {

    @Test
    void playerEntitiesAreExcludedToPreserveTheTabList() {
        assertFalse(EntityOcclusionManager.shouldOccludeEntityType(EntityType.PLAYER));
    }

    @Test
    void nonPlayerEntitiesRemainEligibleForOcclusion() {
        assertTrue(EntityOcclusionManager.shouldOccludeEntityType(EntityType.ZOMBIE));
        assertTrue(EntityOcclusionManager.shouldOccludeEntityType(EntityType.ITEM));
    }

    @Test
    void nullEntityTypeIsRejectedSafely() {
        assertFalse(EntityOcclusionManager.shouldOccludeEntityType(null));
    }
}
