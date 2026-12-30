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
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Validates reach and the real player's eye ray; duplicate same-tick actions reuse a cached result. */
public final class InteractionGuardListener implements Listener {

    private static final double ENTITY_RAY_SIZE = 0.12;

    private record Probe(long tick, UUID worldId, int x, int y, int z,
                         UUID entityId, boolean entityProbe, boolean allowed) {
        boolean matchesBlock(long now, UUID world, int blockX, int blockY, int blockZ) {
            return tick == now && !entityProbe && worldId.equals(world)
                    && x == blockX && y == blockY && z == blockZ;
        }

        boolean matchesEntity(long now, UUID world, UUID targetId) {
            return tick == now && entityProbe && worldId.equals(world) && targetId.equals(entityId);
        }
    }

    private final ConcurrentHashMap<UUID, Probe> lastProbeByPlayer = new ConcurrentHashMap<>();
    private final LongAdder blocked = new LongAdder();
    private final LongAdder raycasts = new LongAdder();
    private volatile boolean enabled = true;

    public InteractionGuardListener(LegendaryAddonPlugin plugin) {
    }

    public void applySettings(Settings settings) {
        enabled = settings.interactionGuardEnabled();
        if (!enabled) {
            lastProbeByPlayer.clear();
        }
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
        // Reach checks apply only to a direct player melee hit. Sweep attacks and thorns are
        // secondary damage sources and do not represent the player aiming at this target.
        if (enabled && shouldCheckEntityReach(event.getCause())
                && event.getDamager() instanceof Player player
                && !canReachEntity(player, event.getEntity())) {
            cancel(event);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastProbeByPlayer.remove(event.getPlayer().getUniqueId());
    }

    static boolean shouldCheckEntityReach(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK;
    }

    private boolean canReachBlock(Player player, Block block) {
        if (player.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS) || block == null) {
            return true;
        }

        long tick = player.getWorld().getGameTime();
        UUID worldId = player.getWorld().getUID();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        Probe cached = lastProbeByPlayer.get(player.getUniqueId());
        if (cached != null && cached.matchesBlock(tick, worldId, x, y, z)) {
            return cached.allowed();
        }

        AttributeInstance attribute = player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE);
        double reach = attribute == null ? 4.5 : Math.max(0.0, attribute.getValue());
        raycasts.increment();
        boolean allowed = VisibilityRaycast.isBlockInSight(player.getEyeLocation(), block, reach);
        lastProbeByPlayer.put(player.getUniqueId(),
                new Probe(tick, worldId, x, y, z, null, false, allowed));
        return allowed;
    }

    private boolean canReachEntity(Player player, Entity target) {
        if (player.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS)
                || target == null || target.equals(player)) {
            return true;
        }

        long tick = player.getWorld().getGameTime();
        UUID worldId = player.getWorld().getUID();
        UUID targetId = target.getUniqueId();
        Probe cached = lastProbeByPlayer.get(player.getUniqueId());
        if (cached != null && cached.matchesEntity(tick, worldId, targetId)) {
            return cached.allowed();
        }

        AttributeInstance attribute = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double reach = attribute == null ? 3.0 : Math.max(0.0, attribute.getValue());
        raycasts.increment();
        boolean allowed = VisibilityRaycast.isEntityInSight(
                player.getEyeLocation(), player, target, reach, ENTITY_RAY_SIZE);
        lastProbeByPlayer.put(player.getUniqueId(),
                new Probe(tick, worldId, 0, 0, 0, targetId, true, allowed));
        return allowed;
    }

    private void cancel(Cancellable event) {
        event.setCancelled(true);
        blocked.increment();
    }

    public String statusSummary() {
        return "enabled=" + enabled + ", blocked=" + blocked.sum()
                + ", raycasts=" + raycasts.sum() + ", cached decisions/player=" + lastProbeByPlayer.size();
    }
}
