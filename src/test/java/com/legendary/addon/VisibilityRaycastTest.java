package com.legendary.addon;

import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisibilityRaycastTest {

    @Test
    void computesPositiveAxisVoxelExitDistance() {
        double distance = VisibilityRaycast.distanceToVoxelExit(
                0, 0, 0, new Vector(0.2, 0.5, 0.5), new Vector(1, 0, 0));
        assertEquals(0.8, distance, 1.0E-9);
    }

    @Test
    void computesNegativeAxisVoxelExitDistance() {
        double distance = VisibilityRaycast.distanceToVoxelExit(
                0, 0, 0, new Vector(0.8, 0.5, 0.5), new Vector(-1, 0, 0));
        assertEquals(0.8, distance, 1.0E-9);
    }

    @Test
    void choosesNearestBoundaryForDiagonalRay() {
        Vector direction = new Vector(1, 1, 0).normalize();
        double distance = VisibilityRaycast.distanceToVoxelExit(
                0, 0, 0, new Vector(0.2, 0.8, 0.5), direction);
        assertEquals(0.2 / direction.getY(), distance, 1.0E-9);
        assertTrue(distance > 0);
    }

    @Test
    void harmlessDroppedEntitiesDoNotOccludeAnUnrelatedTarget() {
        assertFalse(VisibilityRaycast.shouldConsiderEntity(true, false, false, true, false));
        assertFalse(VisibilityRaycast.shouldConsiderEntity(true, false, false, false, true));
        assertTrue(VisibilityRaycast.shouldConsiderEntity(true, false, false, false, false));
    }

    @Test
    void targetRemainsConsideredEvenWhenTargetIsAnItemOrOrb() {
        assertTrue(VisibilityRaycast.shouldConsiderEntity(true, false, true, true, false));
        assertTrue(VisibilityRaycast.shouldConsiderEntity(true, false, true, false, true));
        assertFalse(VisibilityRaycast.shouldConsiderEntity(true, true, false, false, false));
        assertFalse(VisibilityRaycast.shouldConsiderEntity(false, false, true, false, false));
    }

    @Test
    void entityReachGuardOnlyChecksDirectPlayerAttackDamage() {
        assertTrue(InteractionGuardListener.shouldCheckEntityReach(EntityDamageEvent.DamageCause.ENTITY_ATTACK));
        assertFalse(InteractionGuardListener.shouldCheckEntityReach(EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK));
        assertFalse(InteractionGuardListener.shouldCheckEntityReach(EntityDamageEvent.DamageCause.THORNS));
        assertFalse(InteractionGuardListener.shouldCheckEntityReach(EntityDamageEvent.DamageCause.PROJECTILE));
    }
}
