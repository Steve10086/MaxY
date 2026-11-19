package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * The exact blocks vanilla {@code NoiseBasedChunkGenerator.doFill} writes for one chunk column,
 * run-length encoded per block column, plus its fluid post-processing marks. The column metadata
 * pass already evaluates every one of these blocks; section NOISE decodes its 16 blocks from here
 * instead of evaluating the same noise a second time.
 *
 * <p>Runs are stored top-down per block column, as in {@link ColumnNoiseProfile}: run {@code k}
 * covers {@code tops[k]} down to {@code tops[k + 1] + 1}, the last run down to {@code minY}.</p>
 */
public final class ColumnNoiseBlocks {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final int COLUMNS = ColumnMetadata.SURFACE_VALUE_COUNT;

    private final int minY;
    private final int maxY;
    private final int[] offsets;
    private final int[] tops;
    private final int[] states;
    private final BlockState[] palette;
    /** {@code ((y - minY) << 8) | (z << 4) | x}, ascending, so a section's marks are one range. */
    private final int[] marks;

    private ColumnNoiseBlocks(int minY, int maxY, int[] offsets, int[] tops, int[] states, BlockState[] palette, int[] marks) {
        this.minY = minY;
        this.maxY = maxY;
        this.offsets = offsets;
        this.tops = tops;
        this.states = states;
        this.palette = palette;
        this.marks = marks;
    }

    /**
     * Whether the recorded range holds every block of the section starting at {@code sectionMinY}.
     * Outside a ColumnNoiseWindow nothing was recorded: such sections evaluate their noise.
     */
    public boolean covers(int sectionMinY) {
        return sectionMinY >= this.minY && sectionMinY + 15 <= this.maxY;
    }

    public int runCount() {
        return this.tops.length;
    }

    /**
     * Writes the blocks of {@code [sectionMinY, sectionMinY + 15]} into {@code section} and reports
     * their post-processing marks, exactly as {@code doFill} does for that range.
     */
    public void fill(LevelChunkSection section, int sectionMinY, int minBlockX, int minBlockZ, Consumer<BlockPos> postProcessing) {
        int sectionMaxY = sectionMinY + 15;
        for (int column = 0; column < COLUMNS; column++) {
            int x = column & 15;
            int z = column >> 4;
            int end = this.offsets[column + 1];
            for (int run = this.offsets[column]; run < end; run++) {
                int hi = Math.min(this.tops[run], sectionMaxY);
                int lo = Math.max(run + 1 < end ? this.tops[run + 1] + 1 : this.minY, sectionMinY);
                if (lo > sectionMaxY) {
                    continue;
                }
                if (hi < sectionMinY) {
                    break;
                }
                BlockState state = this.palette[this.states[run]];
                if (state == AIR) {
                    continue;
                }
                for (int y = lo; y <= hi; y++) {
                    section.setBlockState(x, y & 15, z, state, false);
                }
            }
        }
        int from = Math.max(0, sectionMinY - this.minY) << 8;
        int to = (sectionMaxY + 1 - this.minY) << 8;
        int index = Arrays.binarySearch(this.marks, from);
        for (index = index < 0 ? -index - 1 : index; index < this.marks.length && this.marks[index] < to; index++) {
            int mark = this.marks[index];
            postProcessing.accept(new BlockPos(minBlockX + (mark & 15), (mark >> 8) + this.minY, minBlockZ + ((mark >> 4) & 15)));
        }
    }

    /** Collects blocks in sampler order: block columns may interleave, y strictly decreasing within one. */
    public static final class Builder {
        private final int minY;
        private final int maxY;
        private final IntArrayList[] columnTops = new IntArrayList[COLUMNS];
        private final IntArrayList[] columnStates = new IntArrayList[COLUMNS];
        private final BlockState[] last = new BlockState[COLUMNS];
        private final Reference2IntOpenHashMap<BlockState> paletteIndex = new Reference2IntOpenHashMap<>();
        private final List<BlockState> palette = new ArrayList<>();
        private final IntArrayList marks = new IntArrayList();

        public Builder(int minY, int maxY) {
            this.minY = minY;
            this.maxY = maxY;
            for (int column = 0; column < COLUMNS; column++) {
                this.columnTops[column] = new IntArrayList(8);
                this.columnStates[column] = new IntArrayList(8);
            }
        }

        public void accept(int localX, int localZ, int y, BlockState state) {
            int column = localZ * 16 + localX;
            if (this.last[column] == state) {
                return;
            }
            this.last[column] = state;
            this.columnTops[column].add(y);
            this.columnStates[column].add(this.paletteIndex.computeIfAbsent(state, key -> {
                this.palette.add(state);
                return this.palette.size() - 1;
            }));
        }

        public void markPostProcessing(int localX, int localZ, int y) {
            this.marks.add(((y - this.minY) << 8) | (localZ << 4) | localX);
        }

        public ColumnNoiseBlocks build() {
            int[] offsets = new int[COLUMNS + 1];
            for (int column = 0; column < COLUMNS; column++) {
                offsets[column + 1] = offsets[column] + this.columnTops[column].size();
            }
            int[] tops = new int[offsets[COLUMNS]];
            int[] states = new int[offsets[COLUMNS]];
            for (int column = 0; column < COLUMNS; column++) {
                this.columnTops[column].getElements(0, tops, offsets[column], this.columnTops[column].size());
                this.columnStates[column].getElements(0, states, offsets[column], this.columnStates[column].size());
            }
            int[] sortedMarks = this.marks.toIntArray();
            Arrays.sort(sortedMarks);
            return new ColumnNoiseBlocks(this.minY, this.maxY, offsets, tops, states, this.palette.toArray(BlockState[]::new), sortedMarks);
        }
    }
}
