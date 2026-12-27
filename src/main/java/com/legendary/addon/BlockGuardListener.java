package com.legendary.addon;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Mirrors committed world changes into the legacy container fallback.
 *
 * All handlers observe events at MONITOR and ignore cancelled events. This is important: a cancelled
 * block break/explosion must never delete a tracked container, otherwise the client can remain stuck
 * with a fake block even though the real container still exists.
 */
public final class BlockGuardListener implements Listener {

    private final ContainerGuardManager containerGuard;

    public BlockGuardListener(ContainerGuardManager containerGuard) {
        this.containerGuard = containerGuard;
    }

    static boolean shouldProcess(boolean cancelled) {
        return !cancelled;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!shouldProcess(event.isCancelled())) {
            return;
        }
        Block block = event.getBlockPlaced();
        containerGuard.onPlace(event.getPlayer(), block.getLocation(), block.getBlockData());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!shouldProcess(event.isCancelled())) {
            return;
        }
        containerGuard.onRemove(event.getBlock().getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (!shouldProcess(event.isCancelled())) {
            return;
        }
        containerGuard.onPistonMove(movesFor(event.getBlocks(), event.getDirection()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (!shouldProcess(event.isCancelled())) {
            return;
        }
        containerGuard.onPistonMove(movesFor(event.getBlocks(), event.getDirection()));
    }

    private static List<Location[]> movesFor(List<Block> blocks, BlockFace direction) {
        List<Location[]> moves = new ArrayList<>(blocks.size());
        for (Block block : blocks) {
            Location from = block.getLocation();
            Location to = from.clone().add(direction.getModX(), direction.getModY(), direction.getModZ());
            moves.add(new Location[]{from, to});
        }
        return moves;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (!shouldProcess(event.isCancelled())) {
            return;
        }
        removeAll(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (!shouldProcess(event.isCancelled())) {
            return;
        }
        removeAll(event.blockList());
    }

    private void removeAll(List<Block> blocks) {
        for (Block block : blocks) {
            containerGuard.onRemove(block.getLocation());
        }
    }
}
