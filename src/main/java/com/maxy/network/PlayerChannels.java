package com.maxy.network;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** Channel checks that tolerate players without a network channel (fake players have none). */
final class PlayerChannels {
    private PlayerChannels() {
    }

    /** Whether the player's client takes {@code type}; false when the player has no network channel. */
    static boolean hasChannel(ServerPlayer player, CustomPacketPayload.Type<?> type) {
        // NeoForge's hasChannel throws when the connection has no Netty channel.
        if (player.connection.getConnection().channel() == null) {
            return false;
        }
        return player.connection.hasChannel(type);
    }
}
