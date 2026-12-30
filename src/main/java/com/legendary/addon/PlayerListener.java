package com.legendary.addon;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;

public final class PlayerListener implements Listener {

    private final HandshakeService service;
    private final ContainerGuardManager containerGuard;

    public PlayerListener(HandshakeService service, ContainerGuardManager containerGuard) {
        this.service = service;
        this.containerGuard = containerGuard;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        service.start(event.getPlayer());
        containerGuard.start(event.getPlayer());
        containerGuard.catchUp(event.getPlayer(), 2);
    }

    @EventHandler
    public void onRegisterChannel(PlayerRegisterChannelEvent event) {
        if (HandshakeCodec.CHALLENGE_CHANNEL.equals(event.getChannel())) {
            service.onChannelRegistered(event.getPlayer());
        }
    }

    /** The client has received this chunk; apply the configured visual disguise for this viewer. */
    @EventHandler
    public void onChunkLoad(PlayerChunkLoadEvent event) {
        containerGuard.onChunkLoad(event.getPlayer(), event.getChunk());
    }

    /** The client is about to forget this chunk; stop retaining per-viewer positions from it. */
    @EventHandler
    public void onChunkUnload(PlayerChunkUnloadEvent event) {
        containerGuard.onChunkUnload(event.getPlayer(), event.getChunk());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        service.remove(event.getPlayer().getUniqueId());
        containerGuard.stop(event.getPlayer().getUniqueId());
    }

    /** Legacy visual disguise scan only when the player crosses a chunk boundary. */
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!containerGuard.isEnabled()) {
            return;
        }
        if (event.getTo() == null || event.getFrom().getWorld() != event.getTo().getWorld()
                || (event.getFrom().getBlockX() >> 4) != (event.getTo().getBlockX() >> 4)
                || (event.getFrom().getBlockZ() >> 4) != (event.getTo().getBlockZ() >> 4)) {
            containerGuard.catchUp(event.getPlayer(), 1);
        }
    }
}
