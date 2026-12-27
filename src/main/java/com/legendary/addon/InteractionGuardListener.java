package com.legendary.addon;

import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;

import java.util.concurrent.atomic.LongAdder;

/** Validates server-side reach and the real player's eye ray for block/entity interactions. */
public final class InteractionGuardListener implements Listener {

    private static final double ENTITY_RAY_SIZE = 0.12;

    private final LongAdder blocked = new LongAdder();
    private volatile boolean enabled = true;

    public InteractionGuardListener(LegendaryAddonPlugin plugin) {
    }

    public void applySettings(Settings settings) {
        this.enabled = settings.interactionGuardEnabled();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (!enabled || event.getClickedBlock() == null) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.LEFT_CLICK_BLOCK && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (!canReachBlock(event.getPlayer(), event.getClickedBlock())) {
            cancel(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        if (enabled && !canReachBlock(event.getPlayer(), event.getBlock())) {
            cancel(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (enabled && !canReachBlock(event.getPlayer(), event.getBlock())) {
            cancel(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (enabled && !canReachBlock(event.getPlayer(), event.getBlockAgainst())) {
            cancel(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (enabled && !canReachEntity(event.getPlayer(), event.getRightClicked())) {
            cancel(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (enabled && event.getDamager() instanceof Player player
                && !canReachEntity(player, event.getEntity())) {
            cancel(event);
        }
    }

    private boolean canReachBlock(Player player, Block block) {
        if (player.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS) || block == null) {
            return true;
        }
        AttributeInstance attribute = player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE);
        double reach = attribute == null ? 4.5 : Math.max(0.0, attribute.getValue());
        return VisibilityRaycast.isBlockInSight(player.getEyeLocation(), block, reach);
    }

    private boolean canReachEntity(Player player, Entity target) {
        if (player.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS)
                || target == null || target.equals(player)) {
            return true;
        }
        AttributeInstance attribute = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double reach = attribute == null ? 3.0 : Math.max(0.0, attribute.getValue());
        return VisibilityRaycast.isEntityInSight(
                player.getEyeLocation(), player, target, reach, ENTITY_RAY_SIZE);
    }

    private void cancel(Cancellable event) {
        event.setCancelled(true);
        blocked.increment();
    }

    public String statusSummary() {
        return "enabled=" + enabled + ", blocked interactions=" + blocked.sum();
    }
}
