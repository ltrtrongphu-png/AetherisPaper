package com.legendary.addon;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Low-allocation line-of-sight routines. Entity checks test the center first and only test four
 * additional points when the center is occluded. Every ray verifies its chunks are already loaded
 * before calling Bukkit ray tracing so AntiESP cannot accidentally force-load terrain.
 */
final class VisibilityRaycast {

    private static final int MAX_TRANSPARENT_BLOCKS = 8;
    private static final double RAY_END_EPSILON = 0.04;
    private static final double STEP_EPSILON = 0.015;
    private static final double AXIS_EPSILON = 1.0E-7;

    private VisibilityRaycast() {
    }

    static boolean isBlockInSight(Location eye, Block target, double reach) {
        if (eye == null || target == null || eye.getWorld() == null
                || !eye.getWorld().equals(target.getWorld()) || reach <= 0) {
            return false;
        }
        World world = eye.getWorld();
        if (!world.isChunkLoaded(target.getX() >> 4, target.getZ() >> 4)
                || !lineChunksLoaded(world, eye.toVector(), target.getLocation().toVector())) {
            return false;
        }

        RayTraceResult hit = world.rayTraceBlocks(
                eye, eye.getDirection(), reach + 0.12, FluidCollisionMode.NEVER, true);
        return hit != null && target.equals(hit.getHitBlock());
    }

    static boolean isEntityInSight(Location eye, Player viewer, Entity target, double reach, double raySize) {
        if (eye == null || viewer == null || target == null || eye.getWorld() == null
                || !eye.getWorld().equals(target.getWorld()) || reach <= 0) {
            return false;
        }
        World world = eye.getWorld();
        if (!lineChunksLoaded(world, eye.toVector(), target.getLocation().toVector())) {
            return false;
        }

        RayTraceResult entityHit = world.rayTraceEntities(
                eye, eye.getDirection(), reach + 0.12, raySize,
                entity -> shouldConsiderEntity(entity != null && entity.isValid(),
                        entity != null && entity.equals(viewer),
                        entity != null && entity.equals(target),
                        entity instanceof Item, entity instanceof ExperienceOrb));
        if (entityHit == null || !target.equals(entityHit.getHitEntity())) {
            return false;
        }

        // Any intervening collision shape blocks an interaction, including glass and doors.
        double entityDistance = entityHit.getHitPosition().distance(eye.toVector());
        if (entityDistance <= 0.02) {
            return true;
        }
        RayTraceResult blockHit = world.rayTraceBlocks(
                eye, eye.getDirection(), Math.max(0.02, entityDistance - 0.02),
                FluidCollisionMode.NEVER, false);
        return blockHit == null;
    }

    /** Pure predicate policy used by the entity raycast; harmless drops/orbs cannot occlude another target. */
    static boolean shouldConsiderEntity(boolean valid, boolean viewer, boolean target, boolean item, boolean experienceOrb) {
        return valid && !viewer && (target || (!item && !experienceOrb));
    }

    /**
     * Hide only when all tested points on the hitbox are behind opaque geometry. Most visible entities
     * cost one ray; additional rays run only when the center point is blocked by an opaque block.
     */
    static boolean isEntityOccluded(Location eye, Entity entity) {
        if (eye == null || entity == null || eye.getWorld() == null
                || !eye.getWorld().equals(entity.getWorld())) {
            return false;
        }
        try {
            BoundingBox box = entity.getBoundingBox();
            double minX = box.getMinX();
            double minY = box.getMinY();
            double minZ = box.getMinZ();
            double maxX = box.getMaxX();
            double maxY = box.getMaxY();
            double maxZ = box.getMaxZ();
            double midX = (minX + maxX) * 0.5;
            double midY = (minY + maxY) * 0.5;
            double midZ = (minZ + maxZ) * 0.5;

            Vector origin = eye.toVector();
            if (!isPointOccluded(eye, origin, midX, midY, midZ)) {
                return false;
            }
            if (!isPointOccluded(eye, origin, midX, Math.min(maxY - 0.05, minY + 0.12), midZ)) {
                return false;
            }
            if (!isPointOccluded(eye, origin, midX, Math.max(minY + 0.05, maxY - 0.12), midZ)) {
                return false;
            }
            if (!isPointOccluded(eye, origin, minX + (maxX - minX) * 0.12, midY, midZ)) {
                return false;
            }
            return isPointOccluded(eye, origin, maxX - (maxX - minX) * 0.12, midY, midZ);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            // Fail open on an invalid/unloaded entity snapshot; never hide the wrong entity.
            return false;
        }
    }

    private static boolean isPointOccluded(Location eye, Vector origin, double targetX, double targetY, double targetZ) {
        World world = eye.getWorld();
        Vector target = new Vector(targetX, targetY, targetZ);
        Vector delta = target.clone().subtract(origin);
        double totalDistance = delta.length();
        if (totalDistance < 0.05 || !lineChunksLoaded(world, origin, target)) {
            return false;
        }

        Vector direction = delta.multiply(1.0 / totalDistance);
        double travelled = 0.0;

        for (int pass = 0; pass < MAX_TRANSPARENT_BLOCKS; pass++) {
            double remaining = totalDistance - travelled - RAY_END_EPSILON;
            if (remaining <= 0.02) {
                return false;
            }
            Location start = new Location(world,
                    origin.getX() + direction.getX() * travelled,
                    origin.getY() + direction.getY() * travelled,
                    origin.getZ() + direction.getZ() * travelled);
            RayTraceResult hit = world.rayTraceBlocks(
                    start, direction, remaining, FluidCollisionMode.NEVER, true);
            if (hit == null || hit.getHitBlock() == null) {
                return false;
            }

            Block block = hit.getHitBlock();
            if (block.getType().isOccluding()) {
                return true;
            }

            // Glass and other transparent collision shapes are stepped over, not treated as opaque.
            Vector hitPosition = hit.getHitPosition();
            double hitDistance = hitPosition.clone().subtract(origin).dot(direction);
            double voxelExit = distanceToVoxelExit(
                    block.getX(), block.getY(), block.getZ(), hitPosition, direction);
            double nextDistance = hitDistance + voxelExit + STEP_EPSILON;
            if (nextDistance <= travelled + STEP_EPSILON) {
                nextDistance = travelled + STEP_EPSILON;
            }
            if (nextDistance >= totalDistance - RAY_END_EPSILON) {
                return false;
            }
            travelled = nextDistance;
        }

        // Conservative fail-open: unusual transparent geometry must not hide a visible entity.
        return false;
    }

    /**
     * Distance from a point inside a voxel to the first voxel boundary in the given direction.
     * Pure math: no world/block lookups and no allocations.
     */
    static double distanceToVoxelExit(int blockX, int blockY, int blockZ,
                                       Vector point, Vector direction) {
        double tx = axisExit(blockX, point.getX(), direction.getX());
        double ty = axisExit(blockY, point.getY(), direction.getY());
        double tz = axisExit(blockZ, point.getZ(), direction.getZ());
        double result = Math.min(tx, Math.min(ty, tz));
        if (!Double.isFinite(result) || result < 0.0) {
            return STEP_EPSILON;
        }
        return result;
    }

    private static double axisExit(int blockCoordinate, double point, double direction) {
        if (direction > AXIS_EPSILON) {
            return (blockCoordinate + 1.0 - point) / direction;
        }
        if (direction < -AXIS_EPSILON) {
            return (blockCoordinate - point) / direction;
        }
        return Double.POSITIVE_INFINITY;
    }

    /**
     * Prevent rayTraceBlocks from loading neighboring chunks. Check once every four blocks, including
     * the final sample; an unloaded segment is treated as visible (fail open).
     */
    private static boolean lineChunksLoaded(World world, Vector from, Vector to) {
        if (world == null) {
            return false;
        }
        double dx = to.getX() - from.getX();
        double dz = to.getZ() - from.getZ();
        int chunkX = ((int) Math.floor(from.getX())) >> 4;
        int chunkZ = ((int) Math.floor(from.getZ())) >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            return false;
        }

        int stepX = dx > AXIS_EPSILON ? 1 : dx < -AXIS_EPSILON ? -1 : 0;
        int stepZ = dz > AXIS_EPSILON ? 1 : dz < -AXIS_EPSILON ? -1 : 0;
        double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dx);
        double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dz);
        double boundaryX = stepX > 0 ? (chunkX + 1) * 16.0 : chunkX * 16.0;
        double boundaryZ = stepZ > 0 ? (chunkZ + 1) * 16.0 : chunkZ * 16.0;
        double tMaxX = stepX == 0 ? Double.POSITIVE_INFINITY : (boundaryX - from.getX()) / dx;
        double tMaxZ = stepZ == 0 ? Double.POSITIVE_INFINITY : (boundaryZ - from.getZ()) / dz;

        // 2D DDA visits every chunk crossed by the segment and never force-loads one.
        for (int guard = 0; guard < 512; guard++) {
            double next = Math.min(tMaxX, tMaxZ);
            if (!Double.isFinite(next) || next > 1.0 + 1.0E-9) {
                return true;
            }
            boolean crossX = Math.abs(tMaxX - next) <= 1.0E-9;
            boolean crossZ = Math.abs(tMaxZ - next) <= 1.0E-9;
            if (crossX) {
                chunkX += stepX;
                tMaxX += tDeltaX;
            }
            if (crossZ) {
                chunkZ += stepZ;
                tMaxZ += tDeltaZ;
            }
            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                return false;
            }
        }
        return false;
    }
}
