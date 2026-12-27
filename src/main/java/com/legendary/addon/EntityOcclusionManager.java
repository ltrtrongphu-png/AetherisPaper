package com.legendary.addon;

import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Paper-native entity visibility layer. Cancels initial tracking for fully occluded entities,
 * then periodically evaluates nearby entities and uses plugin-specific hide/show state.
 * It does not filter chunk or block-entity packets or retract coordinates previously disclosed.
 */
public final class EntityOcclusionManager implements Listener {

    private final LegendaryAddonPlugin plugin;
    private final Map<UUID, Map<UUID, Entity>> hiddenByViewer = new ConcurrentHashMap<>();
    private final Map<UUID, ScheduledTask> tasks = new ConcurrentHashMap<>();

    private volatile boolean enabled = true;
    private volatile int maxDistance = 64;
    private volatile int intervalTicks = 10;

    public EntityOcclusionManager(LegendaryAddonPlugin plugin) {
        this.plugin = plugin;
    }

    public void applySettings(Settings settings) {
        this.enabled = settings.entityOcclusionEnabled();
        this.maxDistance = settings.entityOcclusionRange();
        this.intervalTicks = settings.entityOcclusionIntervalTicks();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (enabled) {
                start(player);
            } else {
                stop(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTrackEntity(PlayerTrackEntityEvent event) {
        if (!enabled) {
            return;
        }
        Player viewer = event.getPlayer();
        Entity target = event.getEntity();
        if (viewer.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS) || !isCandidate(viewer, target)) {
            return;
        }
        if (!VisibilityRaycast.isEntityOccluded(viewer.getEyeLocation(), target)) {
            return;
        }

        // Cancel before spawn. Apply plugin hide state one tick later, not while the tracker event executes.
        event.setCancelled(true);
        hiddenByViewer.computeIfAbsent(viewer.getUniqueId(), ignored -> new ConcurrentHashMap<>())
                .put(target.getUniqueId(), target);
        viewer.getScheduler().runDelayed(plugin, task -> {
            Map<UUID, Entity> hidden = hiddenByViewer.get(viewer.getUniqueId());
            if (viewer.isOnline() && target.isValid()
                    && hidden != null && hidden.containsKey(target.getUniqueId())
                    && VisibilityRaycast.isEntityOccluded(viewer.getEyeLocation(), target)) {
                viewer.hideEntity(plugin, target);
            }
        }, null, 1L);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        start(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        stop(event.getPlayer());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        clearHidden(player);
        player.getScheduler().runDelayed(plugin, task -> refresh(player), null, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        player.getScheduler().runDelayed(plugin, task -> {
            clearHidden(player);
            refresh(player);
        }, null, 1L);
    }

    private boolean isCandidate(Player viewer, Entity target) {
        if (target == null || !target.isValid() || target.equals(viewer)
                || target.getWorld() != viewer.getWorld()) {
            return false;
        }
        double rangeSq = (double) maxDistance * maxDistance;
        return target.getLocation().distanceSquared(viewer.getLocation()) <= rangeSq;
    }

    private void start(Player player) {
        if (!enabled || !player.isOnline()) {
            stop(player);
            return;
        }
        UUID id = player.getUniqueId();
        ScheduledTask previous = tasks.remove(id);
        if (previous != null) {
            previous.cancel();
        }
        ScheduledTask task = player.getScheduler().runAtFixedRate(
                plugin, scheduled -> refresh(player), null, intervalTicks, intervalTicks);
        if (task != null) {
            tasks.put(id, task);
        }
    }

    private void stop(Player player) {
        ScheduledTask task = tasks.remove(player.getUniqueId());
        if (task != null) {
            task.cancel();
        }
        clearHidden(player);
    }

    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            clearHidden(player);
        }
        for (ScheduledTask task : tasks.values()) {
            task.cancel();
        }
        tasks.clear();
        hiddenByViewer.clear();
    }

    private void clearHidden(Player player) {
        Map<UUID, Entity> hidden = hiddenByViewer.remove(player.getUniqueId());
        if (hidden == null) {
            return;
        }
        for (Entity entity : hidden.values()) {
            if (entity != null && entity.isValid()) {
                player.showEntity(plugin, entity);
            }
        }
    }

    private void refresh(Player viewer) {
        if (!enabled || !viewer.isOnline()) {
            return;
        }
        if (viewer.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS)) {
            clearHidden(viewer);
            return;
        }

        Map<UUID, Entity> hidden = hiddenByViewer.computeIfAbsent(
                viewer.getUniqueId(), ignored -> new ConcurrentHashMap<>());
        double rangeSq = (double) maxDistance * maxDistance;
        for (Entity target : viewer.getNearbyEntities(maxDistance, maxDistance, maxDistance)) {
            if (!isCandidate(viewer, target)
                    || target.getLocation().distanceSquared(viewer.getLocation()) > rangeSq) {
                continue;
            }
            UUID id = target.getUniqueId();
            boolean occluded = VisibilityRaycast.isEntityOccluded(viewer.getEyeLocation(), target);
            boolean hiddenByPlugin = hidden.containsKey(id);

            if (occluded && !hiddenByPlugin) {
                hidden.put(id, target);
                viewer.hideEntity(plugin, target);
            } else if (!occluded && hiddenByPlugin) {
                hidden.remove(id);
                viewer.showEntity(plugin, target);
            }
        }

        double releaseRangeSq = (double) (maxDistance + 8) * (maxDistance + 8);
        for (Map.Entry<UUID, Entity> entry : hidden.entrySet()) {
            Entity entity = entry.getValue();
            if (entity == null || !entity.isValid()
                    || entity.getWorld() != viewer.getWorld()
                    || entity.getLocation().distanceSquared(viewer.getLocation()) > releaseRangeSq) {
                if (entity != null && entity.isValid()) {
                    viewer.showEntity(plugin, entity);
                }
                hidden.remove(entry.getKey(), entity);
            }
        }
        if (hidden.isEmpty()) {
            hiddenByViewer.remove(viewer.getUniqueId(), hidden);
        }
    }

    public String statusSummary() {
        int hiddenCount = hiddenByViewer.values().stream().mapToInt(Map::size).sum();
        return "enabled=" + enabled + ", range=" + maxDistance + ", interval=" + intervalTicks
                + "t, hidden entities=" + hiddenCount + ", viewers=" + hiddenByViewer.size();
    }
}
