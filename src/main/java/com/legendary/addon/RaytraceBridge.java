package com.legendary.addon;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.lang.reflect.Method;

/**
 * Optional bridge to the standalone Raytrace AntiESP engine.
 *
 * No Raytrace classes are bundled or linked at compile time. The adapter calls only its published
 * RaytraceAPI contract through the provider's class loader, so the GPL-3.0-only engine remains a
 * separately installed plugin and its source/license are not copied into LegendaryPaper.
 */
public final class RaytraceBridge implements Listener {

    public enum State {
        MISSING,
        DISABLED,
        API_UNAVAILABLE,
        ACTIVE,
        INCOMPATIBLE
    }

    private static final String API_CLASS = "com.heonezen.raytrace.api.RaytraceAPI";

    private volatile State state = State.MISSING;
    private volatile String detail = "Raytrace is not installed";
    private volatile Object api;
    private volatile Method isWorldProtected;
    private volatile Method isBlockHidden;
    private volatile Method isEntityHidden;
    private volatile Method resetPlayer;

    private final LegendaryAddonPlugin plugin;

    public RaytraceBridge(LegendaryAddonPlugin plugin) {
        this.plugin = plugin;
    }

    /** Discover and validate the public API after soft-dependencies have been enabled. */
    public synchronized void refresh() {
        clearApi();
        Plugin provider = Bukkit.getPluginManager().getPlugin("Raytrace");
        if (provider == null) {
            state = State.MISSING;
            detail = "Raytrace is not installed";
            return;
        }
        if (!provider.isEnabled()) {
            state = State.DISABLED;
            detail = "Raytrace is installed but disabled";
            return;
        }

        try {
            ClassLoader loader = provider.getClass().getClassLoader();
            Class<?> apiType = Class.forName(API_CLASS, true, loader);
            boolean available = (Boolean) apiType.getMethod("isAvailable").invoke(null);
            if (!available) {
                state = State.API_UNAVAILABLE;
                detail = "Raytrace plugin is enabled but its API instance is not ready";
                return;
            }

            Object instance = apiType.getMethod("get").invoke(null);
            if (instance == null) {
                state = State.API_UNAVAILABLE;
                detail = "RaytraceAPI.get() returned null";
                return;
            }

            Method worldMethod = apiType.getMethod("isWorldProtected", World.class);
            Method blockMethod = apiType.getMethod("isBlockHidden", Player.class, int.class, int.class, int.class);
            Method entityMethod = apiType.getMethod("isEntityHidden", Player.class, Entity.class);
            Method resetMethod = apiType.getMethod("resetPlayer", Player.class);

            this.api = instance;
            this.isWorldProtected = worldMethod;
            this.isBlockHidden = blockMethod;
            this.isEntityHidden = entityMethod;
            this.resetPlayer = resetMethod;
            this.state = State.ACTIVE;
            this.detail = "Raytrace " + provider.getDescription().getVersion()
                    + " API active; packet-level visibility engine delegated";
            plugin.getComponentLogger().info("AntiESP backend connected: {}", detail);
        } catch (ReflectiveOperationException | LinkageError | ClassCastException ex) {
            state = State.INCOMPATIBLE;
            detail = "Raytrace API is incompatible: " + ex.getClass().getSimpleName()
                    + (ex.getMessage() == null ? "" : " - " + ex.getMessage());
            plugin.getComponentLogger().warn(detail);
        }
    }

    private void clearApi() {
        api = null;
        isWorldProtected = null;
        isBlockHidden = null;
        isEntityHidden = null;
        resetPlayer = null;
    }

    public State state() {
        return state;
    }

    public boolean isActive() {
        return state == State.ACTIVE && api != null;
    }

    public String statusSummary() {
        return state + ": " + detail;
    }

    public boolean isWorldProtected(World world) {
        if (!isActive() || world == null) {
            return false;
        }
        try {
            return (Boolean) isWorldProtected.invoke(api, world);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            markBroken(ex);
            return false;
        }
    }

    public boolean isBlockHidden(Player viewer, int x, int y, int z) {
        if (!isActive() || viewer == null) {
            return false;
        }
        try {
            return (Boolean) isBlockHidden.invoke(api, viewer, x, y, z);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            markBroken(ex);
            return false;
        }
    }

    public boolean isEntityHidden(Player viewer, Entity entity) {
        if (!isActive() || viewer == null || entity == null) {
            return false;
        }
        try {
            return (Boolean) isEntityHidden.invoke(api, viewer, entity);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            markBroken(ex);
            return false;
        }
    }

    public void resetPlayer(Player player) {
        if (!isActive() || player == null) {
            return;
        }
        try {
            resetPlayer.invoke(api, player);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            markBroken(ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        // TeleportEvent fires before the server commits the new location. Reset on the player's
        // next scheduled turn so the visibility engine snapshots the destination, not the origin.
        player.getScheduler().runDelayed(plugin, task -> resetPlayer(player), null, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        resetPlayer(event.getPlayer());
    }

    private synchronized void markBroken(Throwable failure) {
        clearApi();
        state = State.INCOMPATIBLE;
        detail = "Raytrace API call failed: " + failure.getClass().getSimpleName()
                + (failure.getMessage() == null ? "" : " - " + failure.getMessage());
        plugin.getComponentLogger().warn(detail);
    }
}
