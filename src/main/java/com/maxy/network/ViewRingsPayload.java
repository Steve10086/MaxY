package com.maxy.network;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * Client to server: the player's three view rings in chunks (inner, outer, far), as set in the video
 * settings. Sent when the player joins and when a ring changes; the server uses them for that player's
 * view. Optional: a server without this payload keeps the defaults.
 */
public record ViewRingsPayload(int inner, int outer, int far) implements CustomPacketPayload {
    public static final Type<ViewRingsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "view_rings"));
    public static final StreamCodec<ByteBuf, ViewRingsPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ViewRingsPayload::inner,
            ByteBufCodecs.VAR_INT, ViewRingsPayload::outer,
            ByteBufCodecs.VAR_INT, ViewRingsPayload::far,
            ViewRingsPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToServer(TYPE, CODEC, (payload, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                SectionRuntime runtime = SectionRuntime.get(player.serverLevel());
                if (runtime != null) {
                    runtime.setClientViewRings(player.getUUID(), payload.inner(), payload.outer(), payload.far());
                }
            }
        }));
    }
}
