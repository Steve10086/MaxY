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
 * Server to client, once a second: the generation front of the player's level, for the F3 screen. All counts are for
 * sections inside a view except {@code inFlightTotal}:
 * <ul>
 *   <li>{@code finishedInViewPerSecond}: sections inside a view whose generation finished in the last second;</li>
 *   <li>{@code inFlightView}: sections inside a view being generated now; {@code inFlightTotal}: all of them;</li>
 *   <li>{@code waitingView}: sections of a view waiting for their turn in the generation order;</li>
 *   <li>{@code missingInner}: sections of the players' inner boxes that are not loaded;</li>
 *   <li>{@code tickCentiMillis}: the server's smoothed tick time, in hundredths of a millisecond.</li>
 * </ul>
 * Optional: clients without MaxY get nothing.
 */
public record SectionRatePayload(int finishedInViewPerSecond, int inFlightView, int inFlightTotal, int waitingView,
        int missingInner, int tickCentiMillis) implements CustomPacketPayload {
    public static final Type<SectionRatePayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "section_rate"));
    public static final StreamCodec<ByteBuf, SectionRatePayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, SectionRatePayload::finishedInViewPerSecond,
            ByteBufCodecs.VAR_INT, SectionRatePayload::inFlightView,
            ByteBufCodecs.VAR_INT, SectionRatePayload::inFlightTotal,
            ByteBufCodecs.VAR_INT, SectionRatePayload::waitingView,
            ByteBufCodecs.VAR_INT, SectionRatePayload::missingInner,
            ByteBufCodecs.VAR_INT, SectionRatePayload::tickCentiMillis,
            SectionRatePayload::new);

    /** Client: the last payload the server sent, or null (no MaxY server, or none yet). */
    public static volatile SectionRatePayload clientRates;
    /** Client: when {@link #clientRates} arrived, in {@link System#nanoTime()}. */
    public static volatile long clientRatesNanos;

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(TYPE, CODEC, (payload, context) -> {
            clientRatesNanos = System.nanoTime();
            clientRates = payload;
        });
    }

    /** Sends {@code rates} if the client takes the payload (its channels may not be known yet). */
    public static void send(ServerPlayer player, SectionRatePayload rates) {
        if (PlayerChannels.hasChannel(player, TYPE)) {
            PacketDistributor.sendToPlayer(player, rates);
        }
    }
}
