package com.legendary.addon;

import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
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
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Event-driven Paper entity occlusion. Candidates come from the entity tracker; periodic work is
 * bounded per player and consumes a round-robin queue without scanning every nearby world entity.
 */
public final class EntityOcclusionManager implements Listener {

    private static final int MIN_INTERVAL_TICKS = 10;
    private static final int DEFAULT_MAX_CHECKS_PER_PASS = 32;

    private final LegendaryAddonPlugin plugin;
    private final Map<UUID, ConcurrentHashMap<UUID, Entity>> candidatesByViewer = new ConcurrentHashMap<>();
    private final Map<UUID, ConcurrentLinkedQueue<UUID>> candidateOrderByViewer = new ConcurrentHashMap<>();
    private final Map<UUID, ConcurrentHashMap<UUID, Entity>> hiddenByViewer = new ConcurrentHashMap<>();
    private final Map<UUID, ScheduledTask> tasks = new ConcurrentHashMap<>();

    private final LongAdder scans = new LongAdder();
    private final LongAdder entitiesChecked = new LongAdder();
    private final LongAdder trackEvents = new LongAdder();
    private final LongAdder trackEventRaycasts = new LongAdder();
    private final LongAdder trackEventTimeNanos = new LongAdder();
    private final AtomicLong trackEventMaxNanos = new AtomicLong();
    private final LongAdder hideTransitions = new LongAdder();
    private final LongAdder showTransitions = new LongAdder();
    private final LongAdder scanTimeNanos = new LongAdder();
    private final AtomicLong maxScanNanos = new AtomicLong();

    private volatile boolean enabled = true;
    private volatile int maxDistance = 64;
    private volatile int intervalTicks = 30;
    private volatile int maxChecksPerPass = DEFAULT_MAX_CHECKS_PER_PASS;

    public EntityOcclusionManager(LegendaryAddonPlugin plugin) {
        this.plugin = plugin;
    }

    public void applySettings(Settings settings) {
        enabled = settings.entityOcclusionEnabled();
        maxDistance = settings.entityOcclusionRange();
        intervalTicks = settings.entityOcclusionIntervalTicks();
        maxChecksPerPass = settings.entityOcclusionMaxChecksPerPass();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (enabled) {
                restart(player);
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

        long startedAt = System.nanoTime();
        trackEvents.increment();
        try {
            Player viewer = event.getPlayer();
            Entity target = event.getEntity();
            if (viewer.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS) || !isCandidate(viewer, target)) {
                return;
            }

            UUID viewerId = viewer.getUniqueId();
            UUID targetId = target.getUniqueId();
            rememberCandidate(viewer, target);

            ConcurrentHashMap<UUID, Entity> hidden = hiddenByViewer.get(viewerId);
            if (hidden != null && hidden.containsKey(targetId)) {
                event.setCancelled(true);
                return;
            }

            entitiesChecked.increment();
            trackEventRaycasts.increment();
            if (!VisibilityRaycast.isEntityOccluded(viewer.getEyeLocation(), target)) {
                return;
            }

            // Prevent the spawn before it is sent. This is viewer-specific and does not mutate world entities.
            event.setCancelled(true);
            hiddenByViewer.computeIfAbsent(viewerId, ignored -> new ConcurrentHashMap<>())
                    .put(targetId, target);
            viewer.hideEntity(plugin, target);
            hideTransitions.increment();
        } finally {
            long elapsed = System.nanoTime() - startedAt;
            trackEventTimeNanos.add(elapsed);
            trackEventMaxNanos.accumulateAndGet(elapsed, Math::max);
        }
    }

    private boolean rememberCandidate(Player viewer, Entity target) {
        if (!isCandidate(viewer, target)) {
            return false;
        }
        UUID viewerId = viewer.getUniqueId();
        UUID targetId = target.getUniqueId();
        ConcurrentHashMap<UUID, Entity> candidates = candidatesByViewer.computeIfAbsent(
                viewerId, ignored -> new ConcurrentHashMap<>());
        if (candidates.putIfAbsent(targetId, target) != null) {
            return false;
        }
        candidateOrderByViewer.computeIfAbsent(viewerId, ignored -> new ConcurrentLinkedQueue<>())
                .offer(targetId);
        return true;
    }

    /**
     * Seeds the bounded scan queue from entities already present around an online player.
     * Paper does not replay PlayerTrackEntityEvent merely because this listener was registered.
     * The seed is consumed by the same max-checks-per-pass round-robin scan as future tracker events.
     */
    private void seedExistingCandidates(Player viewer) {
        if (!enabled || !viewer.isOnline()
                || viewer.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS)) {
            return;
        }
        try {
            int added = 0;
            for (Entity entity : viewer.getWorld().getNearbyEntities(
                    viewer.getLocation(), maxDistance, maxDistance, maxDistance,
                    candidate -> isCandidate(viewer, candidate))) {
                if (rememberCandidate(viewer, entity)) {
                    added++;
                }
            }
            if (added > 4096) {
                plugin.getComponentLogger().warn(
                        "Aetheris AntiESP đã nạp {} candidate quanh {}; vùng này có mật độ entity cao.",
                        added, viewer.getName());
            }
        } catch (RuntimeException ex) {
            plugin.getComponentLogger().warn(
                    "Không thể nạp candidate AntiESP có sẵn quanh {}: {}",
                    viewer.getName(), ex.toString());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onUntrackEntity(PlayerUntrackEntityEvent event) {
        UUID viewerId = event.getPlayer().getUniqueId();
        UUID targetId = event.getEntity().getUniqueId();
        ConcurrentHashMap<UUID, Entity> hidden = hiddenByViewer.get(viewerId);
        if (hidden != null && hidden.containsKey(targetId)) {
            // A hidden entity stays in the queue so it can be re-shown when the ray becomes clear.
            return;
        }

        ConcurrentHashMap<UUID, Entity> candidates = candidatesByViewer.get(viewerId);
        if (candidates != null) {
            candidates.remove(targetId);
            if (candidates.isEmpty()) {
                candidatesByViewer.remove(viewerId, candidates);
                candidateOrderByViewer.remove(viewerId);
            }
        }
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
        clearViewerState(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        // Reveal hidden entities immediately, but retain the candidate queue. A short teleport can
        // leave the same entities tracked, in which case Paper has no reason to emit a new track event.
        revealHiddenEntities(event.getPlayer());
    }

    /**
     * Player#hideEntity also removes a hidden player from the tab list on Paper.
     * Keep player entities out of AntiESP rather than manipulating tab-list state separately.
     */
    static boolean shouldOccludeEntityType(EntityType type) {
        return type != null && type != EntityType.PLAYER;
    }

    private boolean isCandidate(Player viewer, Entity target) {
        if (target == null || !shouldOccludeEntityType(target.getType())
                || !target.isValid() || target.equals(viewer)
                || target.getWorld() != viewer.getWorld()) {
            return false;
        }
        double dx = target.getX() - viewer.getX();
        double dy = target.getY() - viewer.getY();
        double dz = target.getZ() - viewer.getZ();
        return dx * dx + dy * dy + dz * dz <= (double) maxDistance * maxDistance;
    }

    private void start(Player player) {
        if (!enabled || !player.isOnline()) {
            stop(player);
            return;
        }
        restart(player);
    }

    private void restart(Player player) {
        UUID id = player.getUniqueId();
        ScheduledTask previous = tasks.remove(id);
        if (previous != null) {
            previous.cancel();
        }
        // Stagger player tasks by UUID to avoid synchronizing all raycasts on the same tick.
        long initialDelay = 1L + Math.floorMod(id.hashCode(), Math.max(MIN_INTERVAL_TICKS, intervalTicks));
        ScheduledTask task = player.getScheduler().runAtFixedRate(
                plugin, scheduled -> refresh(player), null, initialDelay, intervalTicks);
        if (task != null) {
            tasks.put(id, task);
        }
        seedExistingCandidates(player);
    }

    private void stop(Player player) {
        UUID id = player.getUniqueId();
        ScheduledTask task = tasks.remove(id);
        if (task != null) {
            task.cancel();
        }
        clearViewerState(player);
    }

    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            clearViewerState(player);
        }
        for (ScheduledTask task : tasks.values()) {
            task.cancel();
        }
        tasks.clear();
        candidatesByViewer.clear();
        candidateOrderByViewer.clear();
        hiddenByViewer.clear();
    }

    private void clearViewerState(Player player) {
        UUID viewerId = player.getUniqueId();
        revealHiddenEntities(player);
        candidatesByViewer.remove(viewerId);
        candidateOrderByViewer.remove(viewerId);
    }

    private void revealHiddenEntities(Player player) {
        UUID viewerId = player.getUniqueId();
        ConcurrentHashMap<UUID, Entity> hidden = hiddenByViewer.remove(viewerId);
        if (hidden == null) {
            return;
        }
        for (Entity entity : hidden.values()) {
            if (entity != null && entity.isValid()) {
                player.showEntity(plugin, entity);
                showTransitions.increment();
            }
        }
    }

    private void refresh(Player viewer) {
        if (!enabled || !viewer.isOnline()) {
            return;
        }
        if (viewer.hasPermission(LegendaryAddonPlugin.PERM_ANTIESP_BYPASS)) {
            clearViewerState(viewer);
            return;
        }

        UUID viewerId = viewer.getUniqueId();
        ConcurrentHashMap<UUID, Entity> candidates = candidatesByViewer.get(viewerId);
        ConcurrentLinkedQueue<UUID> order = candidateOrderByViewer.get(viewerId);
        if (candidates == null || candidates.isEmpty() || order == null || order.isEmpty()) {
            return;
        }

        long startedAt = System.nanoTime();
        Location viewerLocation = viewer.getLocation();
        Location eyeLocation = viewer.getEyeLocation();
        double viewerX = viewerLocation.getX();
        double viewerY = viewerLocation.getY();
        double viewerZ = viewerLocation.getZ();
        double rangeSq = (double) maxDistance * maxDistance;
        double releaseRangeSq = (double) (maxDistance + 8) * (maxDistance + 8);
        ConcurrentHashMap<UUID, Entity> hidden = hiddenByViewer.get(viewerId);
        int processed = 0;

        // O(budget) queue work; no allocation proportional to the world's nearby entity count.
        while (processed < maxChecksPerPass) {
            UUID targetId = order.poll();
            if (targetId == null) {
                break;
            }
            processed++; // Stale IDs also consume budget: queue cleanup must remain bounded.
            Entity target = candidates.get(targetId);
            if (target == null) {
                continue; // stale queue entry left by a normal untrack
            }

            if (!target.isValid() || target.getWorld() != viewer.getWorld()) {
                release(viewer, targetId, target, candidates, hidden);
                continue;
            }

            double dx = target.getX() - viewerX;
            double dy = target.getY() - viewerY;
            double dz = target.getZ() - viewerZ;
            double distanceSquared = dx * dx + dy * dy + dz * dz;
            if (distanceSquared > releaseRangeSq) {
                release(viewer, targetId, target, candidates, hidden);
                continue;
            }
            if (distanceSquared > rangeSq) {
                if (hidden != null && hidden.containsKey(targetId)) {
                    reveal(viewer, targetId, target, hidden);
                    hidden = hidden.isEmpty() ? null : hidden;
                }
                order.offer(targetId);
                continue;
            }

            entitiesChecked.increment();
            boolean occluded = VisibilityRaycast.isEntityOccluded(eyeLocation, target);
            boolean currentlyHidden = hidden != null && hidden.containsKey(targetId);

            if (occluded && !currentlyHidden) {
                if (hidden == null) {
                    hidden = hiddenByViewer.computeIfAbsent(viewerId, ignored -> new ConcurrentHashMap<>());
                }
                hidden.put(targetId, target);
                viewer.hideEntity(plugin, target);
                hideTransitions.increment();
            } else if (!occluded && currentlyHidden) {
                reveal(viewer, targetId, target, hidden);
                hidden = hidden.isEmpty() ? null : hidden;
            }

            // Round-robin: candidates are requeued until Paper reports they are untracked or stale.
            if (candidates.containsKey(targetId)) {
                order.offer(targetId);
            }
        }

        if (hidden != null && hidden.isEmpty()) {
            hiddenByViewer.remove(viewerId, hidden);
        }

        if (candidates.isEmpty()) {
            candidatesByViewer.remove(viewerId, candidates);
            candidateOrderByViewer.remove(viewerId, order);
        }

        long elapsed = System.nanoTime() - startedAt;
        scans.increment();
        scanTimeNanos.add(elapsed);
        maxScanNanos.accumulateAndGet(elapsed, Math::max);
    }

    private void reveal(Player viewer, UUID targetId, Entity target, ConcurrentHashMap<UUID, Entity> hidden) {
        if (hidden.remove(targetId) != null && target != null && target.isValid()) {
            viewer.showEntity(plugin, target);
            showTransitions.increment();
        }
    }

    private void release(Player viewer, UUID targetId, Entity target,
                         ConcurrentHashMap<UUID, Entity> candidates,
                         ConcurrentHashMap<UUID, Entity> hidden) {
        candidates.remove(targetId, target);
        if (hidden != null) {
            reveal(viewer, targetId, target, hidden);
        }
    }

    public String statusSummary() {
        long scanCount = scans.sum();
        long averageMicros = scanCount == 0 ? 0 : scanTimeNanos.sum() / scanCount / 1_000L;
        long maxMicros = maxScanNanos.get() / 1_000L;
        int candidates = candidatesByViewer.values().stream().mapToInt(Map::size).sum();
        int hidden = hiddenByViewer.values().stream().mapToInt(Map::size).sum();
        return "enabled=" + enabled
                + ", range=" + maxDistance
                + ", interval=" + intervalTicks + "t"
                + ", budget=" + maxChecksPerPass + "/pass"
                + ", candidates=" + candidates
                + ", hidden=" + hidden
                + ", checks=" + entitiesChecked.sum()
                + ", scans=" + scanCount
                + ", hide/show=" + hideTransitions.sum() + "/" + showTransitions.sum()
                + ", avg/max scan=" + averageMicros + "/" + maxMicros + "us"
                + ", track-events=" + trackEvents.sum()
                + ", track-raycasts=" + trackEventRaycasts.sum()
                + ", track-event avg/max=" + (trackEvents.sum() == 0 ? 0 : trackEventTimeNanos.sum() / trackEvents.sum() / 1_000L)
                + "/" + trackEventMaxNanos.get() / 1_000L + "us";
    }
}
