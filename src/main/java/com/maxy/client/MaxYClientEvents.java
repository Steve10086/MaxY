package com.maxy.client;

import java.util.List;

import com.maxy.Config;
import com.maxy.MaxYMod;

import net.minecraft.client.Minecraft;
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

    private MaxYClientEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null && FreeCamera.isActive()) {
            FreeCamera.reset();
        }
        while (MaxYKeyMappings.FREECAM.consumeClick()) {
            FreeCamera.toggle(mc);
        }
        FreeCamera.tick(mc);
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
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            GapFog.render(event);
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
                FrontierFog.describe(mc.gameRenderer.getMainCamera()), GapFog.boxCount(), GapFog.trackedGaps(),
                com.maxy.network.VerticalViewPayload.clientSections, SkyEnvironment.darkness(), SkyEnvironment.fogDarkness(),
                FogControl.shaderPackInUse() ? " (shader pack: fog extras off)" : ""));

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
