package com.legendary.addon;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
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
    }

    @EventHandler
    public void onRegisterChannel(PlayerRegisterChannelEvent event) {
        if (HandshakeCodec.CHALLENGE_CHANNEL.equals(event.getChannel())) {
            service.onChannelRegistered(event.getPlayer());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        service.remove(event.getPlayer().getUniqueId());
        containerGuard.stop(event.getPlayer().getUniqueId());
    }

    /** Chunk vừa được GỬI cho một người chơi cụ thể (khác ChunkLoadEvent, cái đó chỉ fire 1 lần cho cả server). */
    @EventHandler
    public void onPlayerChunkLoad(PlayerChunkLoadEvent event) {
        containerGuard.onChunkLoad(event.getPlayer(), event.getChunk());
    }

    @EventHandler
    public void onPlayerChunkUnload(PlayerChunkUnloadEvent event) {
        containerGuard.onChunkUnload(event.getPlayer(), event.getChunk());
    }
}
