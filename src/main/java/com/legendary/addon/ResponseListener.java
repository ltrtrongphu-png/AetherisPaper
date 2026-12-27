package com.legendary.addon;

import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;

public final class ResponseListener implements PluginMessageListener {

    private final HandshakeService service;

    public ResponseListener(HandshakeService service) {
        this.service = service;
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!HandshakeCodec.RESPONSE_CHANNEL.equals(channel)) {
            return;
        }
        service.onResponse(player, message);
    }
}
