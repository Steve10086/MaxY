package com.maxy.client;

import java.util.List;

import com.maxy.Config;
import com.maxy.MaxYMod;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.client.player.Input;
import net.minecraft.core.SectionPos;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.CustomizeGuiOverlayEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class MaxYClientEvents {
    static {
        // Render regions (chunk meshing) read light without a Level; their level is the client's.
        com.maxy.world.TierLight.clientLevel = () -> net.minecraft.client.Minecraft.getInstance().level;
    }

    /** {@code -Dmaxy.diag=true}: the client's sections in the log every 10 ticks ([MaxYDiag]). */
    private static final boolean DIAG = Boolean.getBoolean("maxy.diag");

    private MaxYClientEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ClientHeldProbe.tick();
        if (mc.player == null && FreeCamera.isActive()) {
            FreeCamera.reset();
        }
        while (MaxYKeyMappings.FREECAM.consumeClick()) {
            FreeCamera.toggle(mc);
        }
        while (MaxYKeyMappings.FOG.consumeClick()) {
            // Both fogs together: on unless either is on.
            boolean on = !(com.maxy.ClientConfig.OUTER_FOG.get() || com.maxy.ClientConfig.GAP_FOG.get());
            com.maxy.ClientConfig.OUTER_FOG.set(on);
            com.maxy.ClientConfig.GAP_FOG.set(on);
            com.maxy.ClientConfig.GAP_FOG.save();
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.translatable(on ? "maxy.fog.on" : "maxy.fog.off"), true);
            }
        }
        FreeCamera.tick(mc);
        if (DIAG && mc.player != null && mc.level != null && mc.level.getGameTime() % 10 == 0) {
            int cx = mc.player.chunkPosition().x;
            int cz = mc.player.chunkPosition().z;
            int[] counts = com.maxy.network.ReceivedSections.counts(cx, cz, ViewRingSettings.far() + 2);
            MaxYMod.LOGGER.info("[MaxYDiag] client column={},{} sectionY={} columns={} sections={} columnsBeyondFar={} "
                            + "sectionsBeyondFar={} fog={} gaps={}",
                    cx, cz, mc.player.getBlockY() >> 4, counts[0], counts[1], counts[2], counts[3],
                    FrontierFog.describe(mc.gameRenderer.getMainCamera()), GapFog.fieldGaps());
            GapProbe.log(mc.level, mc.gameRenderer.getMainCamera());
        }
    }

    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        if (!FreeCamera.isActive() || event.getEntity() != Minecraft.getInstance().player) {
            return;
        }

        Input input = event.getInput();
        input.leftImpulse = 0.0F;
        input.forwardImpulse = 0.0F;
        input.up = false;
        input.down = false;
        input.left = false;
        input.right = false;
        input.jumping = false;
        input.shiftKeyDown = false;
    }

    @SubscribeEvent
    public static void onLoggingOut(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) {
        com.maxy.network.VerticalViewPayload.clientSections = -1;
        com.maxy.network.ReceivedSections.clear();
    }

    @SubscribeEvent
    public static void onChunkUnload(net.neoforged.neoforge.event.level.ChunkEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            com.maxy.network.ReceivedSections.dropColumn(event.getChunk().getPos());
        }
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            SectionDebugRenderer.render(event);
        }
    }

    @SubscribeEvent
    public static void onDebugText(CustomizeGuiOverlayEvent.DebugText event) {
        Minecraft mc = Minecraft.getInstance();
        List<String> lines = event.getLeft();
        lines.add("MaxY freecam: " + (FreeCamera.isActive()
                ? "ON (player frozen, mouse look independent)"
                : "OFF"));
        lines.add(String.format("MaxY fog: box %s gapBoxes=%d gapsTracked=%d verticalView=%d sky=%.2f fogDark=%.2f%s",
                FrontierFog.describe(mc.gameRenderer.getMainCamera()), GapFog.fieldGaps(), GapFog.trackedGaps(),
                com.maxy.network.VerticalViewPayload.clientSections, SkyEnvironment.darkness(), SkyEnvironment.fogDarkness(),
                FogControl.shaderPackInUse() ? " (shader pack: fog extras off)" : ""));
        com.maxy.network.SectionRatePayload rates = com.maxy.network.SectionRatePayload.clientRates;
        if (rates == null) {
            lines.add("MaxY front: no data from the server");
        } else {
            long ageMs = (System.nanoTime() - com.maxy.network.SectionRatePayload.clientRatesNanos) / 1_000_000L;
            lines.add(String.format(
                    "MaxY front: generated %d/s in view, in flight %d in view (%d total), waiting %d, missing %d in inner box, server tick %.1f ms%s",
                    rates.finishedInViewPerSecond(), rates.inFlightView(), rates.inFlightTotal(), rates.waitingView(),
                    rates.missingInner(), rates.tickCentiMillis() / 100.0,
                    ageMs > 3000 ? " (no update for " + ageMs / 1000 + " s)" : ""));
        }

        if (!Config.DEBUG_SECTION_HUD.get()) {
            return;
        }

        if (mc.player != null) {
            SectionPos sectionPos = SectionPos.of(mc.player.blockPosition());
            lines.add("MaxY player section: " + sectionPos.x() + ", " + sectionPos.y() + ", " + sectionPos.z());
        }

        if (mc.level != null) {
            lines.add("MaxY view sections: " + (long) mc.levelRenderer.getTotalSections());
            lines.add("MaxY loaded chunks: " + mc.level.getChunkSource().getLoadedChunksCount());
        }
    }
}
