package com.maxy.section;

import java.util.Arrays;
import java.util.BitSet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Server-side shadow of the vanilla column sky sources built only from loaded sections.
 *
 * <p>Unloaded sections are equivalent to air. The per-column map is updated
 * incrementally when sections load or unload and never reads stored dormant
 * payloads.</p>
 */
public final class SectionSkyLightSources extends ChunkSkyLightSources {
    private static final int SECTION_SIZE = 16;
    private static final int COLUMN_COUNT = SECTION_SIZE * SECTION_SIZE;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final SectionRuntime runtime;
    private final ServerLevel level;
    private final LevelChunk chunk;
    private final int minY;
    private final int minSection;
    private final int maxSection;
    private final int[] sourceYs = new int[COLUMN_COUNT];
    private final BitSet loadedSections = new BitSet();
    private final BlockPos.MutableBlockPos mutablePos1 = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos mutablePos2 = new BlockPos.MutableBlockPos();
    private int highestLoadedSectionY = Integer.MIN_VALUE;
    private long version;
    private long scannedBlocks;

    public SectionSkyLightSources(SectionRuntime runtime, ServerLevel level, LevelChunk chunk) {
        super(level);
        this.runtime = runtime;
        this.level = level;
        this.chunk = chunk;
        this.minY = level.getMinBuildHeight() - 1;
        this.minSection = level.getMinSection();
        this.maxSection = level.getMaxSection();
        Arrays.fill(this.sourceYs, this.minY);
    }

    @Override
    public void fillFrom(ChunkAccess chunk) {
        Arrays.fill(this.sourceYs, this.minY);
        this.loadedSections.clear();
        this.highestLoadedSectionY = Integer.MIN_VALUE;
        this.scannedBlocks = 0L;

        int highestLoaded = Integer.MIN_VALUE;
        for (int sectionY = this.minSection; sectionY < this.maxSection; sectionY++) {
            long pos = this.sectionPos(sectionY);
            LevelChunkSection section = this.sectionAt(sectionY);
            boolean loaded = this.runtime.isSectionLoaded(pos)
                    || (section != null && !section.hasOnlyAir());
            if (loaded) {
                this.loadedSections.set(sectionY - this.minSection);
                highestLoaded = sectionY;
            }
        }

        if (highestLoaded == Integer.MIN_VALUE) {
            return;
        }

        this.highestLoadedSectionY = highestLoaded;
        for (int sectionY = highestLoaded; sectionY >= this.minSection; sectionY--) {
            if (!this.loadedSections.get(sectionY - this.minSection)) {
                continue;
            }

            LevelChunkSection section = this.sectionAt(sectionY);
            if (section != null && !section.hasOnlyAir()) {
                this.applyLoadedSection(sectionY, section, false);
            }
        }

        this.markColumnsWithSourcesDirty();
    }

    private void markColumnsWithSourcesDirty() {
        for (int z = 0; z < SECTION_SIZE; z++) {
            for (int x = 0; x < SECTION_SIZE; x++) {
                if (this.sourceYs[index(x, z)] > this.minY) {
                    this.markColumnDirty(x, z);
                }
            }
        }
    }

    @Override
    public boolean update(BlockGetter level, int x, int y, int z) {
        int localX = x & (SECTION_SIZE - 1);
        int localZ = z & (SECTION_SIZE - 1);
        int sourceY = this.recomputeColumn(localX, localZ, Integer.MIN_VALUE);
        return this.setSource(index(localX, localZ), sourceY);
    }

    @Override
    public int getLowestSourceY(int x, int z) {
        return this.sourceYs[index(x & (SECTION_SIZE - 1), z & (SECTION_SIZE - 1))];
    }

    @Override
    public int getHighestLowestSourceY() {
        int highest = this.minY;
        for (int sourceY : this.sourceYs) {
            if (sourceY > highest) {
                highest = sourceY;
            }
        }

        return highest;
    }

    public void onSectionLoaded(long pos) {
        int sectionY = SectionPos.y(pos);
        if (sectionY < this.minSection || sectionY >= this.maxSection) {
            return;
        }

        this.loadedSections.set(sectionY - this.minSection);
        if (sectionY > this.highestLoadedSectionY) {
            this.highestLoadedSectionY = sectionY;
        }

        LevelChunkSection section = this.sectionAt(sectionY);
        if (section != null && !section.hasOnlyAir()) {
            this.applyLoadedSection(sectionY, section, true);
        }
    }

    public void onSectionUnloaded(long pos) {
        int sectionY = SectionPos.y(pos);
        if (sectionY < this.minSection || sectionY >= this.maxSection) {
            return;
        }

        int bitIndex = sectionY - this.minSection;
        if (!this.loadedSections.get(bitIndex)) {
            return;
        }

        this.loadedSections.clear(bitIndex);
        if (sectionY == this.highestLoadedSectionY) {
            this.highestLoadedSectionY = this.findHighestLoadedSection();
        }

        int sectionMinY = SectionPos.sectionToBlockCoord(sectionY);
        int sectionMaxY = sectionMinY + SECTION_SIZE - 1;
        for (int x = 0; x < SECTION_SIZE; x++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                int index = index(x, z);
                int sourceY = this.sourceYs[index];
                if (sourceY <= sectionMinY || sourceY > sectionMaxY + 1) {
                    continue;
                }

                int newSourceY = this.recomputeColumn(x, z, sectionY);
                if (this.setSource(index, newSourceY)) {
                    this.markColumnDirty(x, z);
                }
            }
        }
    }

    public void onColumnUnloaded() {
        boolean changed = false;
        for (int index = 0; index < COLUMN_COUNT; index++) {
            if (this.sourceYs[index] != this.minY) {
                this.sourceYs[index] = this.minY;
                changed = true;
            }
        }

        this.loadedSections.clear();
        this.highestLoadedSectionY = Integer.MIN_VALUE;
        if (changed) {
            this.version++;
        }
    }

    public int getHighestLoadedSectionY() {
        return this.highestLoadedSectionY;
    }

    public long getVersion() {
        return this.version;
    }

    public long getScannedBlockCount() {
        return this.scannedBlocks;
    }

    public void resetScannedBlockCount() {
        this.scannedBlocks = 0L;
    }

    private void applyLoadedSection(int sectionY, LevelChunkSection section, boolean markDirty) {
        int sectionMinY = SectionPos.sectionToBlockCoord(sectionY);
        int sectionMaxY = sectionMinY + SECTION_SIZE - 1;
        for (int x = 0; x < SECTION_SIZE; x++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                int index = index(x, z);
                int currentSourceY = this.sourceYs[index];
                // Scan while the source is still inside this section. A source equal to
                // sectionMaxY can still rise to sectionMaxY + 1 when the top block occludes,
                // so only a source strictly above the section is guaranteed stale-free.
                if (currentSourceY > sectionMaxY) {
                    continue;
                }

                int sourceY = this.findSourceInSection(section, sectionY, x, z);
                if (sourceY > currentSourceY && this.setSource(index, sourceY) && markDirty) {
                    this.markColumnDirty(x, z);
                }
            }
        }
    }

    private int findSourceInSection(LevelChunkSection section, int sectionY, int x, int z) {
        int baseY = SectionPos.sectionToBlockCoord(sectionY);
        int worldX = this.chunk.getPos().getMinBlockX() + x;
        int worldZ = this.chunk.getPos().getMinBlockZ() + z;
        BlockState aboveState = AIR;

        for (int localY = SECTION_SIZE - 1; localY >= 0; localY--) {
            int y = baseY + localY;
            BlockState state = section.getBlockState(x, localY, z);
            this.scannedBlocks++;
            this.mutablePos1.set(worldX, y + 1, worldZ);
            this.mutablePos2.set(worldX, y, worldZ);
            if (isEdgeOccluded(this.level, this.mutablePos1, aboveState, this.mutablePos2, state)) {
                return y + 1;
            }

            aboveState = state;
        }

        return this.minY;
    }

    private int recomputeColumn(int x, int z, int excludedSectionY) {
        int worldX = this.chunk.getPos().getMinBlockX() + x;
        int worldZ = this.chunk.getPos().getMinBlockZ() + z;
        BlockState aboveState = AIR;

        for (int sectionY = this.highestLoadedSectionY; sectionY >= this.minSection; sectionY--) {
            if (sectionY == excludedSectionY || !this.loadedSections.get(sectionY - this.minSection)) {
                aboveState = AIR;
                continue;
            }

            LevelChunkSection section = this.sectionAt(sectionY);
            if (section == null || section.hasOnlyAir()) {
                aboveState = AIR;
                continue;
            }

            int baseY = SectionPos.sectionToBlockCoord(sectionY);
            for (int localY = SECTION_SIZE - 1; localY >= 0; localY--) {
                int y = baseY + localY;
                BlockState state = section.getBlockState(x, localY, z);
                this.scannedBlocks++;
                this.mutablePos1.set(worldX, y + 1, worldZ);
                this.mutablePos2.set(worldX, y, worldZ);
                if (isEdgeOccluded(this.level, this.mutablePos1, aboveState, this.mutablePos2, state)) {
                    return y + 1;
                }

                aboveState = state;
            }
        }

        return this.minY;
    }

    private int findHighestLoadedSection() {
        int index = this.loadedSections.length() - 1;
        return index < 0 ? Integer.MIN_VALUE : this.minSection + index;
    }

    private long sectionPos(int sectionY) {
        return SectionPos.asLong(this.chunk.getPos().x, sectionY, this.chunk.getPos().z);
    }

    private LevelChunkSection sectionAt(int sectionY) {
        int index = this.chunk.getSectionIndexFromSectionY(sectionY);
        if (index < 0 || index >= this.chunk.getSectionsCount()) {
            return null;
        }

        return this.chunk.getSection(index);
    }

    private boolean setSource(int index, int sourceY) {
        if (this.sourceYs[index] == sourceY) {
            return false;
        }

        this.sourceYs[index] = sourceY;
        this.version++;
        return true;
    }

    private void markColumnDirty(int x, int z) {
        if (this.highestLoadedSectionY == Integer.MIN_VALUE) {
            return;
        }

        this.runtime.markSkyLightColumnDirty(this.chunk, x, z, this.sourceYs[index(x, z)]);
    }

    private static boolean isEdgeOccluded(
            BlockGetter level,
            BlockPos abovePos,
            BlockState aboveState,
            BlockPos statePos,
            BlockState state) {
        if (state.getLightBlock(level, statePos) != 0) {
            return true;
        }

        VoxelShape aboveShape = LightEngine.getOcclusionShape(level, abovePos, aboveState, Direction.DOWN);
        VoxelShape stateShape = LightEngine.getOcclusionShape(level, statePos, state, Direction.UP);
        return Shapes.faceShapeOccludes(aboveShape, stateShape);
    }

    private static int index(int x, int z) {
        return x + z * SECTION_SIZE;
    }
}
