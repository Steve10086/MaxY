package com.maxy.section;

import java.util.function.Predicate;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Looking for a column's highest matching block over the sections a sparse chunk holds. Vanilla's heightmap looks block by
 * block down to the level's minimum, which is the level's whole height (a million blocks and more) and reads every section
 * that is not held as air, so it also finds no ground below the held sections. Work here is proportional to the held
 * sections, and what lies below them is the caller's to say.
 */
public final class HeightmapScan {
    /** No matching block in a held section. */
    public static final int NONE = Integer.MIN_VALUE;

    private HeightmapScan() {
    }

    /**
     * The height (block Y + 1) of the highest block matching {@code opaque} at or below {@code startY} in the column
     * ({@code localX}, {@code localZ}) among the held sections, or {@link #NONE}.
     */
    public static int highestAtOrBelow(ChunkAccess chunk, Predicate<BlockState> opaque, int localX, int localZ, int startY) {
        SectionTable table = ColumnSections.table(chunk);
        if (table == null) {
            return NONE;
        }
        int[] ys = table.ys();
        int startSection = SectionPos.blockToSectionCoord(startY);
        int slot = java.util.Arrays.binarySearch(ys, startSection);
        slot = slot >= 0 ? slot : -slot - 2;
        for (; slot >= 0; slot--) {
            LevelChunkSection section = table.get(ys[slot]);
            if (section == null || section.hasOnlyAir()) {
                continue;
            }
            int top = ys[slot] == startSection ? startY & 15 : 15;
            for (int y = top; y >= 0; y--) {
                if (opaque.test(section.getBlockState(localX, y, localZ))) {
                    return SectionPos.sectionToBlockCoord(ys[slot]) + y + 1;
                }
            }
        }
        return NONE;
    }

    /** The block Y of the bottom of the lowest held section, or {@code fallback} when the chunk holds none. */
    public static int lowestHeldBase(ChunkAccess chunk, int fallback) {
        SectionTable table = ColumnSections.table(chunk);
        if (table == null || table.size() == 0) {
            return fallback;
        }
        return SectionPos.sectionToBlockCoord(table.ys()[0]);
    }

    /** The block Y of the top of the highest held section, or {@code fallback} when the chunk holds none. */
    public static int highestHeldTop(ChunkAccess chunk, int fallback) {
        SectionTable table = ColumnSections.table(chunk);
        if (table == null || table.size() == 0) {
            return fallback;
        }
        int[] ys = table.ys();
        return SectionPos.sectionToBlockCoord(ys[ys.length - 1]) + 15;
    }
}
