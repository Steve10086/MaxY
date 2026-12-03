package com.maxy.selftest;

import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Dev: blocks far from each other in Y survive a save and a restart. {@code setup} writes a marker block in two
 * sections (the second one 16 blocks above the first) at three heights of the chunk at 0,0 (near the world's
 * bottom, the surface, near the top), saves, and the server is restarted on the same world; {@code check} reads them back.
 * No player: it loads the chunk and the section the way the persist test does.
 */
public final class MaxYFarPersistTest {
    private static final Block[] MARKERS = {Blocks.DIAMOND_BLOCK, Blocks.GOLD_BLOCK, Blocks.EMERALD_BLOCK};
    private static final ChunkPos CHUNK = new ChunkPos(0, 0);

    private MaxYFarPersistTest() {
    }

    public static int setup(CommandSourceStack source) {
        return run(source, true);
    }

    public static int check(CommandSourceStack source) {
        return run(source, false);
    }

    private static int run(CommandSourceStack source, boolean write) {
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            say(source, "FAIL no section runtime");
            return 0;
        }
        // The bottom part, the surface and the top part of this world (the second block of each is 16 above).
        int[] heights = {level.getMinBuildHeight() + 1000, 5, level.getMaxBuildHeight() - 64};
        say(source, "heights " + java.util.Arrays.toString(heights));
        java.util.List<UUID> views = new java.util.ArrayList<>();
        level.getChunkSource().addRegionTicket(TicketType.START, CHUNK, 0, Unit.INSTANCE);
        try {
            level.getChunk(CHUNK.x, CHUNK.z);
            // Every marker's section is asked for at once, each by a view of its own with radius 0 (just that section;
            // a player's view would generate a whole neighbourhood of the surface first).
            java.util.List<BlockPos> positions = new java.util.ArrayList<>();
            java.util.List<Block> expected = new java.util.ArrayList<>();
            for (int i = 0; i < heights.length; i++) {
                for (int lift = 0; lift <= 16; lift += 16) {
                    BlockPos pos = new BlockPos(lift == 0 ? 0 : 3, heights[i] + lift, lift == 0 ? 0 : 5);
                    UUID viewId = UUID.randomUUID();
                    views.add(viewId);
                    runtime.updateView(viewId, SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4), 0);
                    positions.add(pos);
                    expected.add(MARKERS[i]);
                }
            }
            long deadline = System.nanoTime() + 20_000_000_000L;
            int wrong;
            do {
                runtime.tick();
                if (write) {
                    for (int i = 0; i < positions.size(); i++) {
                        level.setBlock(positions.get(i), expected.get(i).defaultBlockState(), 3);
                    }
                }
                wrong = 0;
                for (int i = 0; i < positions.size(); i++) {
                    if (!level.getBlockState(positions.get(i)).is(expected.get(i))) {
                        wrong++;
                    }
                }
                if (wrong > 0) {
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            } while (wrong > 0 && System.nanoTime() < deadline);
            for (int i = 0; i < positions.size(); i++) {
                if (!level.getBlockState(positions.get(i)).is(expected.get(i))) {
                    say(source, "MISSING " + positions.get(i).toShortString() + " is "
                            + level.getBlockState(positions.get(i)).getBlock() + ", expected " + expected.get(i));
                }
            }
            if (write && wrong == 0) {
                // The usual way a section reaches the disk: its view leaves, the section is dematerialized (and its
                // changes written), and the save finds it no longer in memory. Wait for that before saving.
                for (UUID viewId : views) {
                    runtime.removeView(viewId);
                }
                views.clear();
                net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunk(CHUNK.x, CHUNK.z);
                long gone = System.nanoTime() + 60_000_000_000L;
                long begun = System.nanoTime();
                boolean held;
                do {
                    runtime.tick();
                    held = false;
                    for (BlockPos pos : positions) {
                        held |= com.maxy.section.ColumnSections.peek(chunk, pos.getY() >> 4) != null;
                    }
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                } while (held && System.nanoTime() < gone);
                say(source, "sections " + (held ? "still held" : "dematerialized") + " after "
                        + (System.nanoTime() - begun) / 1_000_000 + " ms");
            }
            if (write && !source.getServer().saveEverything(true, true, true)) {
                say(source, "FAIL save failed");
                return 0;
            }
            say(source, (wrong == 0 ? "PASS " : "FAIL ") + (write ? "setup" : "check") + " wrong=" + wrong);
            return wrong == 0 ? 1 : 0;
        } finally {
            for (UUID viewId : views) {
                runtime.removeView(viewId);
            }
            runtime.tick();
            level.getChunkSource().removeRegionTicket(TicketType.START, CHUNK, 0, Unit.INSTANCE);
        }
    }

    private static void say(CommandSourceStack source, String message) {
        MaxYMod.LOGGER.info("FARPERSIST {}", message);
        source.sendSuccess(() -> Component.literal("FARPERSIST " + message), false);
    }
}
