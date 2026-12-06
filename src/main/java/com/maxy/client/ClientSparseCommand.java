package com.maxy.client;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.ColumnSections;
import com.mojang.brigadier.CommandDispatcher;

import net.minecraft.client.Minecraft;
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
        int[] counts = com.maxy.network.ReceivedSections.counts(centerX, centerZ, RADIUS);
        String message = "[MaxYClientSparse] height=" + level.getHeight() + " chunks=" + chunks + " sparse=" + sparse
                + " heldSections=" + held + " denseSlots=" + denseSlots + " receivedColumns=" + counts[0]
                + " receivedSections=" + counts[1] + " renderSections=" + sodiumRenderSections() + " viewAreaSections=" + (long) mc.levelRenderer.getTotalSections() + " rendered=" + mc.levelRenderer.getSectionStatistics() + " sodiumVisible=" + sodiumVisible() + " fps=" + mc.getFps() + " " + SparseVisibility.statistics()
                + " player=" + pos.toShortString() + " skyLight=" + level.getBrightness(LightLayer.SKY, pos)
                + " blockLight=" + level.getBrightness(LightLayer.BLOCK, pos);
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
