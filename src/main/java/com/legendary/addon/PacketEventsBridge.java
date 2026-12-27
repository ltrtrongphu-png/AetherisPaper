package com.legendary.addon;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.UUID;

/**
 * Optional PacketEvents monitor adapter. It does not cancel or rewrite packets: Raytrace owns the
 * packet-masking path, while this adapter records outbound packet categories for staff diagnostics.
 * PacketEvents is loaded reflectively, so LegendaryPaper does not bundle or compile against GPL code.
 */
public final class PacketEventsBridge implements Listener {

    private static final String PACKET_EVENTS_CLASS = "com.github.retrooper.packetevents.PacketEvents";
    private static final String LISTENER_CLASS = "com.github.retrooper.packetevents.event.PacketListener";
    private static final String PRIORITY_CLASS = "com.github.retrooper.packetevents.event.PacketListenerPriority";

    private final LegendaryAddonPlugin plugin;
    private final PacketMetrics metrics = new PacketMetrics();

    private volatile String status = "PacketEvents is not installed";
    private Object eventManager;
    private Object registeredListener;

    public PacketEventsBridge(LegendaryAddonPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized void start() {
        Plugin provider = Bukkit.getPluginManager().getPlugin("packetevents");
        if (provider == null) {
            status = "PacketEvents is not installed; packet metrics unavailable";
            return;
        }
        if (!provider.isEnabled()) {
            status = "PacketEvents is installed but disabled";
            return;
        }

        try {
            ClassLoader loader = provider.getClass().getClassLoader();
            Class<?> packetEventsType = Class.forName(PACKET_EVENTS_CLASS, true, loader);
            Object api = packetEventsType.getMethod("getAPI").invoke(null);
            if (api == null || !(Boolean) api.getClass().getMethod("isLoaded").invoke(api)) {
                status = "PacketEvents is enabled but its API is not loaded";
                return;
            }

            eventManager = api.getClass().getMethod("getEventManager").invoke(api);
            Class<?> listenerType = Class.forName(LISTENER_CLASS, true, loader);
            Class<?> priorityType = Class.forName(PRIORITY_CLASS, true, loader);

            InvocationHandler handler = (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "LegendaryPaperPacketMetricsListener";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == (args == null ? null : args[0]);
                        default -> null;
                    };
                }
                if ("onPacketSend".equals(method.getName()) && args != null && args.length == 1) {
                    recordOutboundPacket(args[0]);
                    return null;
                }
                if (method.isDefault()) {
                    return InvocationHandler.invokeDefault(proxy, method, args == null ? new Object[0] : args);
                }
                return null;
            };
            Object listenerProxy = Proxy.newProxyInstance(loader, new Class<?>[]{listenerType}, handler);
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object priority = Enum.valueOf((Class<? extends Enum>) priorityType.asSubclass(Enum.class), "MONITOR");

            Method register = eventManager.getClass().getMethod("registerListener", listenerType, priorityType);
            registeredListener = register.invoke(eventManager, listenerProxy, priority);
            Bukkit.getPluginManager().registerEvents(this, plugin);
            status = "PacketEvents " + provider.getDescription().getVersion()
                    + " monitor active (read-only outbound packet metrics)";
            plugin.getComponentLogger().info("Packet diagnostics connected: {}", status);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            status = "PacketEvents API incompatible: " + ex.getClass().getSimpleName()
                    + (ex.getMessage() == null ? "" : " - " + ex.getMessage());
            plugin.getComponentLogger().warn(status);
            eventManager = null;
            registeredListener = null;
        }
    }

    private void recordOutboundPacket(Object event) {
        try {
            Object user = event.getClass().getMethod("getUser").invoke(event);
            UUID playerId = (UUID) user.getClass().getMethod("getUUID").invoke(user);
            String name;
            try {
                name = (String) event.getClass().getMethod("getPacketName").invoke(event);
            } catch (NoSuchMethodException ignored) {
                Object type = event.getClass().getMethod("getPacketType").invoke(event);
                name = String.valueOf(type);
            }
            metrics.record(playerId, name);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Never allow diagnostic telemetry to interrupt the network packet pipeline.
        }
    }

    public String statusSummary() {
        return status;
    }

    public PacketMetrics.Snapshot snapshot(UUID playerId) {
        return metrics.snapshot(playerId);
    }

    public void reset(UUID playerId) {
        metrics.reset(playerId);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        metrics.reset(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        metrics.reset(event.getPlayer().getUniqueId());
    }

    public synchronized void shutdown() {
        if (eventManager != null && registeredListener != null) {
            try {
                ClassLoader loader = eventManager.getClass().getClassLoader();
                Class<?> commonType = Class.forName(
                        "com.github.retrooper.packetevents.event.PacketListenerCommon", true, loader);
                eventManager.getClass().getMethod("unregisterListener", commonType)
                        .invoke(eventManager, registeredListener);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
                plugin.getComponentLogger().warn("PacketEvents listener cleanup failed: {}", ex.toString());
            }
        }
        registeredListener = null;
        eventManager = null;
        metrics.clear();
    }
}
