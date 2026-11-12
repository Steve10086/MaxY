package com.maxy.section.generation;

import java.util.Objects;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ColumnPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.material.FluidState;

/**
 * Read-only column context for one target section.
 *
 * <p>The reader never writes and never materializes another section. Blocks inside the target
 * section are served from the in-progress output section; blocks outside it are served from the
 * read-only final-state source when the column is already loaded, then from an already populated
 * neighbour section, otherwise from a lazy vanilla noise column. All noise columns are transient
 * read caches scoped to the stage, not persisted section data. Base-noise fallback reads and
 * final-state hits are counted separately.</p>
 */
public final class VanillaSectionColumnReader {
    private final ChunkAccess chunk;
    private final NoiseBasedChunkGenerator generator;
    private final RandomState randomState;
    private final ColumnGenerationContext column;
    private final int targetSectionY;
    private final int targetMinY;
    private final int targetMaxY;
    private final LevelChunkSection targetSection;
    private final VanillaSectionFinalStateSource finalStateSource;
    private final Long2ObjectOpenHashMap<NoiseColumn> columns = new Long2ObjectOpenHashMap<>();

    private int noiseColumnSamples;
    private int neighbourSectionReads;
    private int finalStateReads;
    private int baseNoiseFallbackReads;

    public VanillaSectionColumnReader(
            ChunkAccess chunk,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            ColumnGenerationContext column,
            int targetSectionY,
            LevelChunkSection targetSection) {
        this(
                chunk,
                generator,
                randomState,
                column,
                targetSectionY,
                targetSection,
                VanillaSectionFinalStateSource.unavailable());
    }

    public VanillaSectionColumnReader(
            ChunkAccess chunk,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            ColumnGenerationContext column,
            int targetSectionY,
            LevelChunkSection targetSection,
            VanillaSectionFinalStateSource finalStateSource) {
        this.chunk = Objects.requireNonNull(chunk, "chunk");
        this.generator = Objects.requireNonNull(generator, "generator");
        this.randomState = Objects.requireNonNull(randomState, "randomState");
        this.column = Objects.requireNonNull(column, "column");
        this.targetSectionY = targetSectionY;
        this.targetMinY = SectionPos.sectionToBlockCoord(targetSectionY);
        this.targetMaxY = this.targetMinY + 16;
        this.targetSection = Objects.requireNonNull(targetSection, "targetSection");
        this.finalStateSource = Objects.requireNonNull(finalStateSource, "finalStateSource");
    }

    public ChunkAccess chunk() {
        return this.chunk;
    }

    public LevelHeightAccessor heightAccessor() {
        return this.chunk;
    }

    public int targetSectionY() {
        return this.targetSectionY;
    }

    public int targetMinY() {
        return this.targetMinY;
    }

    public int targetMaxY() {
        return this.targetMaxY;
    }

    public int worldMinY() {
        return this.chunk.getMinBuildHeight();
    }

    public int worldMaxY() {
        return this.chunk.getMaxBuildHeight();
    }

    public LevelChunkSection targetSection() {
        return this.targetSection;
    }

    public boolean isTargetY(int y) {
        return y >= this.targetMinY && y < this.targetMaxY;
    }

    public BlockState getBlockState(BlockPos pos) {
        int y = pos.getY();
        if (this.isTargetY(y)) {
            return this.targetSection.getBlockState(
                    SectionPos.sectionRelative(pos.getX()),
                    SectionPos.sectionRelative(y),
                    SectionPos.sectionRelative(pos.getZ()));
        }

        BlockState finalState = this.finalStateSource.getBlockState(pos.getX(), y, pos.getZ());
        if (finalState != null) {
            this.finalStateReads++;
            return finalState;
        }

        if (!this.chunk.isOutsideBuildHeight(y)) {
            int index = this.chunk.getSectionIndex(y);
            LevelChunkSection[] sections = this.chunk.getSections();
            if (index >= 0 && index < sections.length) {
                LevelChunkSection section = sections[index];
                if (section != null && !section.hasOnlyAir()) {
                    this.neighbourSectionReads++;
                    return this.chunk.getBlockState(pos);
                }
            }
        }

        this.baseNoiseFallbackReads++;
        return this.column(pos.getX(), pos.getZ()).getBlock(y);
    }

    public FluidState getFluidState(BlockPos pos) {
        return this.getBlockState(pos).getFluidState();
    }

    public int surfaceHeight(int localX, int localZ) {
        int worldX = this.chunk.getPos().getMinBlockX() + localX;
        int worldZ = this.chunk.getPos().getMinBlockZ() + localZ;
        return this.height(Heightmap.Types.WORLD_SURFACE_WG, worldX, worldZ);
    }

    public int height(Heightmap.Types type, int worldX, int worldZ) {
        long key = heightKey(type, worldX, worldZ);
        return this.column.computeIfAbsent(
                key,
                () -> this.generator.getBaseHeight(worldX, worldZ, type, this.chunk, this.randomState));
    }

    public int noiseColumnSamples() {
        return this.noiseColumnSamples;
    }

    public int neighbourSectionReads() {
        return this.neighbourSectionReads;
    }

    public int finalStateReads() {
        return this.finalStateReads;
    }

    public int baseNoiseFallbackReads() {
        return this.baseNoiseFallbackReads;
    }

    private NoiseColumn column(int worldX, int worldZ) {
        long key = ColumnPos.asLong(worldX, worldZ);
        NoiseColumn cached = this.columns.get(key);
        if (cached != null) {
            return cached;
        }

        NoiseColumn sampled = this.generator.getBaseColumn(worldX, worldZ, this.chunk, this.randomState);
        this.columns.put(key, sampled);
        this.noiseColumnSamples++;
        return sampled;
    }

    private static long heightKey(Heightmap.Types type, int worldX, int worldZ) {
        return ColumnPos.asLong(worldX, worldZ) ^ ((long) (type.ordinal() + 1) << 56);
    }
}
