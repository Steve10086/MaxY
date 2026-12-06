package com.maxy.selftest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;

/**
 * Dev: does the order the sections are generated in change what they contain? {@code /maxy gendigest <chunkX> <chunkZ>
 * <radius> <minSectionY> <maxSectionY> <up|down|shuffle> [seed]} generates every section of a box of columns one by
 * one in the given order (a read generates its section, as {@code /maxy count} does), then prints a hash of the blocks
 * of every section whose neighbours (one chunk, one section) are all in the box: those have everything their
 * neighbours' features write into them. Run it on copies of one world with different orders and compare the
 * GENDIGEST lines.
 */
public final class MaxYGenDigest {
    private MaxYGenDigest() {
    }

    public static int run(CommandSourceStack source, int chunkX, int chunkZ, int radius, int minSection, int maxSection,
            String order, long seed) {
        ServerLevel level = source.getLevel();
        List<int[]> sections = new ArrayList<>();
        for (int cx = chunkX - radius; cx <= chunkX + radius; cx++) {
            for (int cz = chunkZ - radius; cz <= chunkZ + radius; cz++) {
                for (int sy = minSection; sy <= maxSection; sy++) {
                    sections.add(new int[] {cx, sy, cz});
                }
            }
        }
        // "<order>+drop": every column generation context and carver recording is dropped after each section is read,
        // so each section is generated from freshly built caches (what an idle drop leaves behind).
        // "<order>+unload": after the generation pass every section of the box is unloaded again (as when the players
        // leave), so the hashing pass loads what has a record and regenerates what has none (the sections of only air).
        boolean unload = order.endsWith("+unload");
        if (unload) {
            order = order.substring(0, order.length() - "+unload".length());
        }
        boolean drop = order.endsWith("+drop");
        if (drop) {
            order = order.substring(0, order.length() - "+drop".length());
        }
        SectionRuntime runtime = SectionRuntime.get(level);
        switch (order) {
            case "down" -> Collections.reverse(sections);
            case "shuffle" -> Collections.shuffle(sections, new Random(seed));
            default -> { }
        }
        int minY = minSection * 16;
        int maxY = maxSection * 16 + 15;
        boolean dropAfterEach = drop;
        long started = System.nanoTime();
        SectionRuntime.generatingReads(minY, maxY, () -> {
            for (int[] section : sections) {
                level.getBlockState(new BlockPos(section[0] * 16, section[1] * 16, section[2] * 16));
                if (dropAfterEach) {
                    runtime.dropGenerationColumnsForMeasure();
                    com.maxy.section.generation.CarverReplay.clearForMeasure();
                }
            }
            return null;
        });
        long generated = System.nanoTime();
        long tasksBefore = runtime.generationTaskCount();
        long skipsBefore;
        synchronized (runtime.deferredWriteBus()) {
            skipsBefore = runtime.deferredWriteBus().emptySkipCount();
        }
        if (unload) {
            for (int[] section : sections) {
                runtime.dematerializeSection(net.minecraft.core.SectionPos.asLong(section[0], section[1], section[2]));
            }
        }
        long all = 0;
        int count = 0;
        List<String> lines = new ArrayList<>();
        for (int cx = chunkX - radius + 1; cx <= chunkX + radius - 1; cx++) {
            for (int cz = chunkZ - radius + 1; cz <= chunkZ + radius - 1; cz++) {
                for (int sy = minSection + 1; sy <= maxSection - 1; sy++) {
                    int fx = cx;
                    int fz = cz;
                    int fy = sy;
                    long hash = SectionRuntime.generatingReads(minY, maxY, () -> hash(level, fx, fy, fz));
                    lines.add("GENDIGEST " + cx + " " + sy + " " + cz + " " + Long.toHexString(hash));
                    all = all * 31 + hash;
                    count++;
                }
            }
        }
        for (String line : lines) {
            MaxYMod.LOGGER.info(line);
        }
        String summary = "GENDIGEST total " + count + " sections hash " + Long.toHexString(all) + " order " + order
                + " generated in " + (generated - started) / 1_000_000 + " ms" + marksReport(runtime, tasksBefore, skipsBefore);
        MaxYMod.LOGGER.info(summary);
        source.sendSuccess(() -> Component.literal(summary), false);
        return count;
    }

    private static String marksReport(SectionRuntime runtime, long tasksBefore, long skipsBefore) {
        com.maxy.section.generation.VanillaSectionDeferredWriteBus bus = runtime.deferredWriteBus();
        synchronized (bus) {
            return " | marks completed " + bus.marks().completedCount() + " empty " + bus.marks().emptyCount()
                    + " emptyInstalls " + runtime.knownEmptyInstallCount() + " emptySkips " + bus.emptySkipCount() + " genTasks " + runtime.generationTaskCount()
                    + " | hashing pass: emptySkips " + (bus.emptySkipCount() - skipsBefore) + " genTasks "
                    + (runtime.generationTaskCount() - tasksBefore);
        }
    }

    private static long hash(ServerLevel level, int sx, int sy, int sz) {
        long hash = 1125899906842597L;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    pos.set(sx * 16 + x, sy * 16 + y, sz * 16 + z);
                    hash = hash * 1099511628211L + Block.BLOCK_STATE_REGISTRY.getId(level.getBlockState(pos));
                }
            }
        }
        return hash;
    }
}
