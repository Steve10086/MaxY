package com.maxy.client;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.ColumnSections;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

/**
 * Dev: {@code /maxyclientsparse} reports how the client holds its chunks (sparse or dense, sections held, the length of
 * the dense arrays), Sodium's render sections and the light at the player, so a run can show that nothing on the
 * client follows the dimension's height.
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class ClientSparseCommand {
    private static final int RADIUS = 40;

    private ClientSparseCommand() {
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("maxyclientsparse").executes(context -> report()));
        // Dev: what the player sees, without chat and HUD, into <game dir>/screenshots/<name>.png.
        dispatcher.register(Commands.literal("maxyclientshot")
                .then(Commands.argument("name", StringArgumentType.word()).executes(context -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.options.hideGui = true;
                    shotName = StringArgumentType.getString(context, "name") + ".png";
                    return 1;
                })));
    }

    /** The pending screenshot, taken after the next whole frame so that the hidden HUD is not in it. */
    private static String shotName;

    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Post event) {
        if (shotName != null) {
            Minecraft mc = Minecraft.getInstance();
            Screenshot.grab(mc.gameDirectory, shotName, mc.getMainRenderTarget(), message -> MaxYMod.LOGGER.info("[MaxYClientShot] {}", message.getString()));
            shotName = null;
            mc.options.hideGui = false;
        }
    }

    private static int report() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            return 0;
        }
        int centerX = mc.player.chunkPosition().x;
        int centerZ = mc.player.chunkPosition().z;
        int chunks = 0;
        int sparse = 0;
        long held = 0;
        long denseSlots = 0;
        for (int x = centerX - RADIUS; x <= centerX + RADIUS; x++) {
            for (int z = centerZ - RADIUS; z <= centerZ + RADIUS; z++) {
                LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) {
                    continue;
                }
                chunks++;
                if (ColumnSections.isSparse(chunk)) {
                    sparse++;
                    held += ColumnSections.table(chunk).size();
                }
                denseSlots += ((ChunkAccessAccessor) chunk).maxy$getSectionsArray().length;
            }
        }
        BlockPos pos = mc.player.blockPosition();
        // Of the 27 sections around the player: held, and held with blocks.
        int nearHeld = 0;
        int nearBlocks = 0;
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                LevelChunk chunk = level.getChunkSource().getChunk(centerX + x, centerZ + z, ChunkStatus.FULL, false);
                for (int y = -1; y <= 1 && chunk != null && ColumnSections.isSparse(chunk); y++) {
                    var section = ColumnSections.peek(chunk, (pos.getY() >> 4) + y);
                    if (section != null) {
                        nearHeld++;
                        nearBlocks += section.hasOnlyAir() ? 0 : 1;
                    }
                }
            }
        }
        int[] counts = com.maxy.network.ReceivedSections.counts(centerX, centerZ, RADIUS);
        String message = "[MaxYClientSparse] height=" + level.getHeight() + " chunks=" + chunks + " sparse=" + sparse
                + " heldSections=" + held + " denseSlots=" + denseSlots + " receivedColumns=" + counts[0]
                + " receivedSections=" + counts[1] + " renderSections=" + sodiumRenderSections() + " viewAreaSections=" + (long) mc.levelRenderer.getTotalSections() + " rendered=" + mc.levelRenderer.getSectionStatistics() + " sodiumVisible=" + sodiumVisible() + " fps=" + mc.getFps() + " " + SparseVisibility.statistics()
                + " nearHeld=" + nearHeld + " nearBlocks=" + nearBlocks + " player=" + pos.toShortString() + " skyLight=" + level.getBrightness(LightLayer.SKY, pos)
                + " blockLight=" + level.getBrightness(LightLayer.BLOCK, pos);
        // The player's column: the section Ys held and its surface map, to tell "not sent" from "sent but not drawn".
        LevelChunk own = level.getChunkSource().getChunk(centerX, centerZ, ChunkStatus.FULL, false);
        if (own != null && ColumnSections.isSparse(own)) {
            int[] ys = ColumnSections.table(own).ys().clone();
            java.util.Arrays.sort(ys);
            message += " columnYs=" + java.util.Arrays.toString(ys) + " columnSurface="
                    + own.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, 8, 8);
        }
        MaxYMod.LOGGER.info(message);
        mc.player.displayClientMessage(Component.literal(message), false);
        return 1;
    }

    /** Sodium's count of visible render sections, or -1. */
    private static int sodiumVisible() {
        try {
            Class<?> renderer = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
            Object instance = renderer.getMethod("instanceNullable").invoke(null);
            return instance == null ? -1 : (int) renderer.getMethod("getVisibleChunkCount").invoke(instance);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return -1;
        }
    }

    /** The size of Sodium's section map, or -1 when Sodium is absent or its layout is not as expected. */
    private static int sodiumRenderSections() {
        try {
            Class<?> renderer = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
            Object instance = renderer.getMethod("instanceNullable").invoke(null);
            if (instance == null) {
                return -1;
            }
            java.lang.reflect.Field managerField = renderer.getDeclaredField("renderSectionManager");
            managerField.setAccessible(true);
            Object manager = managerField.get(instance);
            java.lang.reflect.Field map = manager.getClass().getDeclaredField("sectionByPosition");
            map.setAccessible(true);
            return ((it.unimi.dsi.fastutil.longs.Long2ReferenceMap<?>) map.get(manager)).size();
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return -1;
        }
    }
}
