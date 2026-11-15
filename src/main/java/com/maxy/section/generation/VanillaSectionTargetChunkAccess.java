package com.maxy.section.generation;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.annotation.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.material.FluidState;

/**
 * A {@link ChunkAccess} facade bounded to one 16x16x16 target section.
 *
 * <p>Vanilla surface and carver code can run against this facade unchanged. Reads outside the
 * target section are delegated to the read-only column reader; writes outside the target section
 * are counted and discarded, never redirected into another section. The generation height
 * accessor is bounded to the target section so vanilla write guards cannot spill into a
 * neighbouring section, while callers that need full-column arithmetic use the source column
 * directly.</p>
 */
public class VanillaSectionTargetChunkAccess extends ProtoChunk {
    private final VanillaSectionColumnReader reader;
    private final ChunkAccess columnSource;
    private final Consumer<BlockPos> postProcessing;
    private int targetWrites;
    private int discardedWrites;
    @Nullable
    private CarvingMask carvingMask;
    @Nullable
    private NoiseChunk preparedNoiseChunk;
    @Nullable
    private SectionViewFactory sectionViewFactory;

    public VanillaSectionTargetChunkAccess(
            VanillaSectionColumnReader reader,
            Registry<Biome> biomes,
            LevelHeightAccessor boundedAccessor,
            LevelChunkSection targetSection,
            Consumer<BlockPos> postProcessing) {
        super(
                reader.chunk().getPos(),
                UpgradeData.EMPTY,
                boundedAccessor,
                biomes,
                null);
        this.reader = Objects.requireNonNull(reader, "reader");
        this.columnSource = reader.chunk();
        this.postProcessing = Objects.requireNonNull(postProcessing, "postProcessing");
        this.sections[0] = Objects.requireNonNull(targetSection, "targetSection");
    }

    public int targetWrites() {
        return this.targetWrites;
    }

    public int discardedWrites() {
        return this.discardedWrites;
    }

    public void setPreparedNoiseChunk(NoiseChunk noiseChunk) {
        this.preparedNoiseChunk = Objects.requireNonNull(noiseChunk, "noiseChunk");
    }

    @Override
    public NoiseChunk getOrCreateNoiseChunk(Function<ChunkAccess, NoiseChunk> noiseChunkCreator) {
        if (this.preparedNoiseChunk == null) {
            throw new IllegalStateException(
                    "Noise chunk must be prepared on the server thread before stage execution");
        }
        return this.preparedNoiseChunk;
    }

    void restoreWriteCounts(int targetWrites, int discardedWrites) {
        this.targetWrites = targetWrites;
        this.discardedWrites = discardedWrites;
    }

    public void setSectionViewFactory(@Nullable SectionViewFactory sectionViewFactory) {
        this.sectionViewFactory = sectionViewFactory;
    }

    @Override
    public LevelChunkSection getSection(int index) {
        if (this.sectionViewFactory != null) {
            int sectionY = this.getMinBuildHeight() / 16 + index;
            return this.sectionViewFactory.section(this.getPos(), sectionY);
        }
        return super.getSection(index);
    }

    @FunctionalInterface
    public interface SectionViewFactory {
        LevelChunkSection section(ChunkPos pos, int sectionY);
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return this.reader.getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return this.reader.getFluidState(pos);
    }

    @Override
    @Nullable
    public BlockState setBlockState(BlockPos pos, BlockState state, boolean isMoving) {
        int y = pos.getY();
        if (!this.reader.isTargetY(y)) {
            this.discardedWrites++;
            return null;
        }

        this.targetWrites++;
        return this.reader.targetSection().setBlockState(
                SectionPos.sectionRelative(pos.getX()),
                SectionPos.sectionRelative(y),
                SectionPos.sectionRelative(pos.getZ()),
                state);
    }

    @Override
    public int getHeight(Heightmap.Types type, int localX, int localZ) {
        ChunkPos pos = this.reader.chunk().getPos();
        return this.reader.height(type, pos.getMinBlockX() + localX, pos.getMinBlockZ() + localZ);
    }

    @Override
    public int getMinBuildHeight() {
        return this.reader.worldMinY();
    }

    @Override
    public int getMaxBuildHeight() {
        return this.reader.worldMaxY();
    }

    @Override
    public int getHeight() {
        return this.reader.worldMaxY() - this.reader.worldMinY();
    }

    @Override
    public int getSectionsCount() {
        return 1;
    }

    @Override
    public int getSectionIndex(int y) {
        return this.reader.isTargetY(y) ? 0 : -1;
    }

    @Override
    public int getSectionIndexFromSectionY(int sectionY) {
        return sectionY == this.reader.targetSectionY() ? 0 : -1;
    }

    @Override
    public int getSectionYFromSectionIndex(int sectionIndex) {
        return this.reader.targetSectionY() + sectionIndex;
    }

    @Override
    public LevelHeightAccessor getHeightAccessorForGeneration() {
        return this.levelHeightAccessor;
    }

    @Override
    public void markPosForPostprocessing(BlockPos pos) {
        this.postProcessing.accept(pos.immutable());
    }

    @Override
    public CarvingMask getOrCreateCarvingMask(GenerationStep.Carving step) {
        if (this.carvingMask == null) {
            this.carvingMask = new VanillaSectionCarvingMask(this.reader.targetSectionY());
        }
        return this.carvingMask;
    }

    public void setCarvingMask(CarvingMask mask) {
        this.carvingMask = mask;
    }

    @Override
    public void setBlockEntity(BlockEntity blockEntity) {
        if (this.reader.isTargetY(blockEntity.getBlockPos().getY())) {
            this.columnSource.setBlockEntity(blockEntity);
        }
    }

    @Override
    @Nullable
    public BlockEntity getBlockEntity(BlockPos pos) {
        if (this.reader.isTargetY(pos.getY())) {
            return this.columnSource.getBlockEntity(pos);
        }
        return null;
    }

    @Override
    public void addEntity(Entity entity) {
    }

    @Override
    public void removeBlockEntity(BlockPos pos) {
        if (this.reader.isTargetY(pos.getY())) {
            this.columnSource.removeBlockEntity(pos);
        }
    }
}
