package com.maxy.selftest;

import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;
import com.maxy.section.SectionRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dev: what a block change costs the column's heightmap. {@code /maxy heightprobe <blockX> <blockZ> <y>} holds the section,
 * then places a block at (x, y, z) and removes it again, timing each, and reads the column's surface height and the
 * sections the store holds before and after. Vanilla's {@code Heightmap.update} scans down to the level's minimum when the
 * block it removes was the column's top: in a column with nothing below that is the whole height of the level.
 */
@EventBusSubscriber(modid = MaxYMod.MODID)
public final class MaxYHeightProbe {
    private static Run run;

    private MaxYHeightProbe() {
    }

    public static int start(CommandSourceStack source, int x, int z, int y) {
        if (run != null) {
            return 0;
        }
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        ChunkPos chunkPos = new ChunkPos(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 2, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);
        UUID view = UUID.randomUUID();
        runtime.updateView(view, SectionPos.asLong(chunkPos.x, SectionPos.blockToSectionCoord(y), chunkPos.z), 0);
        run = new Run(source, level, runtime, chunkPos, view, new BlockPos(x, y, z), source.getServer().getTickCount());
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run current = run;
        if (current != null && current.tick()) {
            run = null;
        }
    }

    private static void say(CommandSourceStack source, String message) {
        MaxYMod.LOGGER.info("HEIGHTPROBE {}", message);
        source.sendSuccess(() -> Component.literal("HEIGHTPROBE " + message), false);
    }

    private record Run(CommandSourceStack source, ServerLevel level, SectionRuntime runtime, ChunkPos chunkPos, UUID view,
            BlockPos pos, long startTick) {
        boolean tick() {
            long waited = this.source.getServer().getTickCount() - this.startTick;
            LevelChunk chunk = this.level.getChunk(this.chunkPos.x, this.chunkPos.z);
            if (ColumnSections.peek(chunk, SectionPos.blockToSectionCoord(this.pos.getY())) == null) {
                if (waited > 1200) {
                    say(this.source, "FAIL section not loaded after 1200 ticks");
                    this.runtime.removeView(this.view);
                    return true;
                }
                return false;
            }
            int x = this.pos.getX() & 15;
            int z = this.pos.getZ() & 15;
            long sectionsBefore = this.runtime.snapshot().storeSections();
            int height = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            say(this.source, "column " + this.pos.getX() + "," + this.pos.getZ() + " surface=" + height + " min="
                    + this.level.getMinBuildHeight() + " probe y=" + this.pos.getY() + " storeSections=" + sectionsBefore);
            for (int round = 1; round <= 3; round++) {
            long t0 = System.nanoTime();
            this.level.setBlock(this.pos, Blocks.STONE.defaultBlockState(), 2);
            long t1 = System.nanoTime();
            int raised = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            this.level.setBlock(this.pos, Blocks.AIR.defaultBlockState(), 2);
            long t2 = System.nanoTime();
            int lowered = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            say(this.source, "round " + round + " place " + (t1 - t0) / 1_000_000.0 + " ms -> surface " + raised + "; remove "
                    + (t2 - t1) / 1_000_000.0 + " ms -> surface " + lowered + "; storeSections "
                    + this.runtime.snapshot().storeSections());
            }
            this.runtime.removeView(this.view);
            return true;
        }
    }
}
