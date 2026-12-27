package com.legendary.addon;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;

/** Conservative line-of-sight helpers shared by entity visibility and interaction validation. */
final class VisibilityRaycast {

    private static final int MAX_TRANSPARENT_BLOCKS = 24;
    private static final double EXIT_EPSILON = 0.035;

    private VisibilityRaycast() {
    }

    static boolean isBlockInSight(Location eye, Block target, double reach) {
        if (eye == null || target == null || eye.getWorld() == null
                || !eye.getWorld().equals(target.getWorld()) || reach <= 0) {
            return false;
        }
        RayTraceResult hit = eye.getWorld().rayTraceBlocks(
                eye, eye.getDirection(), reach + 0.12, FluidCollisionMode.NEVER, false);
        return hit != null && target.equals(hit.getHitBlock());
    }

    static boolean isEntityInSight(Location eye, Player viewer, Entity target, double reach, double raySize) {
        if (eye == null || viewer == null || target == null || eye.getWorld() == null
                || !eye.getWorld().equals(target.getWorld()) || reach <= 0) {
            return false;
        }
        RayTraceResult entityHit = eye.getWorld().rayTraceEntities(
                eye, eye.getDirection(), reach + 0.12, raySize,
                entity -> entity != null && entity.isValid() && !entity.equals(viewer));
        if (entityHit == null || !target.equals(entityHit.getHitEntity())) {
            return false;
        }

        // Entity ray tracing does not itself account for blocks. Compare the first block collision
        // with the entity hit point so a wall, door, glass pane, or other collidable shape blocks actions.
        RayTraceResult blockHit = eye.getWorld().rayTraceBlocks(
                eye, eye.getDirection(), reach + 0.12, FluidCollisionMode.NEVER, false);
        if (blockHit != null && blockHit.getHitPosition().distanceSquared(eye.toVector())
                + 1.0E-4 < entityHit.getHitPosition().distanceSquared(eye.toVector())) {
            return false;
        }
        return true;
    }

    /** Hide an entity only if every sampled point on its bounds is occluded by an opaque block. */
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

            List<Vector> samples = new ArrayList<>(7);
            samples.add(new Vector(midX, midY, midZ));
            samples.add(new Vector(midX, Math.min(maxY - 0.05, minY + 0.12), midZ));
            samples.add(new Vector(midX, Math.max(minY + 0.05, maxY - 0.12), midZ));
            samples.add(new Vector(minX + 0.04, midY, midZ));
            samples.add(new Vector(maxX - 0.04, midY, midZ));
            samples.add(new Vector(midX, midY, minZ + 0.04));
            samples.add(new Vector(midX, midY, maxZ - 0.04));

            for (Vector sample : samples) {
                if (hasClearRay(eye, sample)) {
                    return false;
                }
            }
            return true;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            // Fail open on an invalid/unloaded entity snapshot; never hide the wrong entity.
            return false;
        }
    }

    static boolean hasClearRay(Location eye, Vector target) {
        World world = eye.getWorld();
        if (world == null) {
            return true;
        }
        Vector origin = eye.toVector();
        Vector delta = target.clone().subtract(origin);
        double totalDistance = delta.length();
        if (totalDistance < 0.05) {
            return true;
        }
        Vector direction = delta.multiply(1.0 / totalDistance);
        double travelled = 0.0;

        for (int pass = 0; pass < MAX_TRANSPARENT_BLOCKS; pass++) {
            double remaining = totalDistance - travelled - 0.02;
            if (remaining <= 0.02) {
                return true;
            }
            Location start = new Location(world,
                    origin.getX() + direction.getX() * travelled,
                    origin.getY() + direction.getY() * travelled,
                    origin.getZ() + direction.getZ() * travelled);
            RayTraceResult hit = world.rayTraceBlocks(
                    start, direction, remaining, FluidCollisionMode.NEVER, true);
            if (hit == null || hit.getHitBlock() == null) {
                return true;
            }

            Block block = hit.getHitBlock();
            if (block.getType().isOccluding()) {
                return false;
            }

            Vector hitPosition = hit.getHitPosition();
            double hitDistance = hitPosition.clone().subtract(origin).dot(direction);
            double nextDistance = Math.max(travelled + EXIT_EPSILON, hitDistance + EXIT_EPSILON);
            while (nextDistance < totalDistance - 0.02) {
                double x = origin.getX() + direction.getX() * nextDistance;
                double y = origin.getY() + direction.getY() * nextDistance;
                double z = origin.getZ() + direction.getZ() * nextDistance;
                Block stepBlock = world.getBlockAt(new Location(world, x, y, z));
                if (stepBlock.getX() != block.getX()
                        || stepBlock.getY() != block.getY()
                        || stepBlock.getZ() != block.getZ()) {
                    break;
                }
                nextDistance += 0.08;
            }
            if (nextDistance >= totalDistance - 0.02) {
                return true;
            }
            travelled = nextDistance;
        }
        // Fail open for unusually long corridors of transparent shapes.
        return true;
    }
}
