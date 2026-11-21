package com.maxy.network;

import com.maxy.MaxYMod;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * Server to client: the player's vertical view radius in sections (Config.VERTICAL_VIEW_DISTANCE),
 * so the client's fog reaches the loaded range's vertical edges (FogControl). Optional: clients
 * without MaxY simply don't get it.
 */
public record VerticalViewPayload(int sections) implements CustomPacketPayload {
    public static final Type<VerticalViewPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "vertical_view"));
    public static final StreamCodec<ByteBuf, VerticalViewPayload> CODEC =
            ByteBufCodecs.VAR_INT.map(VerticalViewPayload::new, VerticalViewPayload::sections);

    /** Client: the vertical view radius the server sent, or -1 (not connected to a MaxY server). */
    public static volatile int clientSections = -1;

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(TYPE, CODEC, (payload, context) -> clientSections = payload.sections());
    }

    /** Sends {@code sections} if the client takes the payload (its channels may not be known yet). */
    public static boolean send(ServerPlayer player, int sections) {
        if (!player.connection.hasChannel(TYPE)) {
            return false;
        }
        PacketDistributor.sendToPlayer(player, new VerticalViewPayload(sections));
        return true;
    }
}
