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
    private boolean surfacePass;
    private int surfaceScanMinY;
    private int surfaceColumnX;
    private int surfaceColumnZ;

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

    /**
     * Enters a SURFACE pass backed by the column's raw NOISE profile. While active, reads outside
     * the target section come from the profile (see
     * {@link VanillaSectionColumnReader#beginSurfacePass}) and {@link #getMinBuildHeight()} reports
     * the bottom of the target section instead of the level bottom, so vanilla's per-column loop
     * stops there.
     * The stone-run scan below a block ({@code stoneDepthBelow}) then also stops at the section
     * bottom; where it would have continued, {@link #ceilingStoneBottom} supplies the exact run
     * bottom from the profile.
     */
    public void beginSurfacePass(ColumnNoiseProfile profile, BlockState defaultBlock, BlockState defaultFluid) {
        this.reader.beginSurfacePass(profile, defaultBlock, defaultFluid);
        // The test switch's full scan walks to the level bottom, as vanilla does.
        this.surfaceScanMinY = surfaceLoopSkipEnabled
                ? Math.max(this.reader.levelMinY(), this.reader.targetMinY())
                : this.reader.levelMinY();
        this.surfacePass = true;
    }

    // Test switch: GameTests compare the seeded loop against the full vanilla scan.
    private static volatile boolean surfaceLoopSkipEnabled = true;
    private boolean surfaceStateSeeded;

    public static void setSurfaceLoopSkipEnabled(boolean enabled) {
        surfaceLoopSkipEnabled = enabled;
    }

    private int seededStoneAbove;
    private int seededWaterHeight;

    /**
     * {@code SurfaceSystemMixin} hook for vanilla's loop start ({@code WORLD_SURFACE_WG + 1}). In a
     * profiled SURFACE pass the loop starts at this section's top instead of the surface; the state
     * vanilla would have accumulated over the skipped blocks is replayed from the NOISE profile and
     * seeded into the loop by {@link #seededStoneAbove} / {@link #seededWaterHeight}. Blocks above
     * the target are never rewritten (they read as skipped solids), so the result is identical
     * while a section's cost no longer grows with its depth below the surface.
     */
    public int surfaceLoopHeight(int localX, int localZ, int vanillaHeight) {
        this.surfaceStateSeeded = false;
        this.surfaceColumnX = localX;
        this.surfaceColumnZ = localZ;
        ColumnNoiseProfile profile = this.reader.surfaceProfile();
        int targetMax = this.reader.targetMaxY();
        if (!this.surfacePass || profile == null) {
            return vanillaHeight;
        }
        if (targetMax - 1 > profile.maxY() || vanillaHeight <= this.reader.levelMinY()) {
            // A ColumnNoiseWindow leaves real blocks the column data does not know: above the
            // window's top, or in a block column where the window found no block (heightmap at the
            // level bottom; below the window the continued category is air). The loop starts at
            // the section top with air above, so the rules run on them. For exact column data both
            // cases are air down to the section, where vanilla's loop state is these same seeds.
            // (Elsewhere the loop keeps vanilla's start: SURFACE's badlands and iceberg
            // extensions write above the heightmap before the loop and must not be counted.)
            this.seededStoneAbove = 0;
            this.seededWaterHeight = Integer.MIN_VALUE;
            this.surfaceStateSeeded = true;
            return targetMax - 2;
        }
        if (!surfaceLoopSkipEnabled || vanillaHeight + 1 <= targetMax) {
            return vanillaHeight;
        }
        long state = profile.surfaceScanState(localX, localZ, vanillaHeight + 1, targetMax);
        this.seededStoneAbove = (int) (state >>> 32);
        this.seededWaterHeight = (int) state;
        this.surfaceStateSeeded = true;
        return targetMax - 2;
    }

    public int seededStoneAbove(int vanillaInitial) {
        return this.surfaceStateSeeded ? this.seededStoneAbove : vanillaInitial;
    }

    public int seededWaterHeight(int vanillaInitial) {
        return this.surfaceStateSeeded ? this.seededWaterHeight : vanillaInitial;
    }

    /**
     * {@code SurfaceSystemMixin} hook for vanilla's stone-run bottom ({@code k2}) before its scan
     * below a block. The scan stops at {@link #getMinBuildHeight()}; when every block it reads is
     * stone, the run continues below the section, and its exact bottom is the profile's run
     * bottom at the first unread block. If the scan meets a non-stone block it overwrites this.
     */
    public int ceilingStoneBottom(int vanillaInitial) {
        ColumnNoiseProfile profile = this.reader.surfaceProfile();
        if (!this.surfacePass || profile == null) {
            return vanillaInitial;
        }
        return profile.solidRunBottom(this.surfaceColumnX, this.surfaceColumnZ, this.surfaceScanMinY - 1);
    }

    public void endSurfacePass() {
        this.surfacePass = false;
        this.reader.endSurfacePass();
    }

    public int levelMinY() {
        return this.reader.levelMinY();
    }

    public int levelHeight() {
        return this.reader.levelHeight();
    }

    public int targetSectionY() {
        return SectionPos.blockToSectionCoord(this.reader.targetMinY());
    }

    /** The column's generation context (shared per-column caches). */
    public ColumnGenerationContext columnContext() {
        return this.reader.column();
    }

    @javax.annotation.Nullable
    private java.util.function.BooleanSupplier biomesFilled;

    public void setBiomesFilled(java.util.function.BooleanSupplier filled) {
        this.biomesFilled = filled;
    }

    /** The target section's own biome at a quart inside it once filled from the source, else null. */
    @javax.annotation.Nullable
    public net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> targetBiome(int quartX, int quartY, int quartZ) {
        if (this.biomesFilled == null || !this.biomesFilled.getAsBoolean()
                || (quartX >> 2) != this.getPos().x || (quartZ >> 2) != this.getPos().z
                || (quartY >> 2) != SectionPos.blockToSectionCoord(this.reader.targetMinY())) {
            return null;
        }
        return this.reader.targetSection().getNoiseBiome(quartX & 3, quartY & 3, quartZ & 3);
    }

    public void setPreparedNoiseChunk(NoiseChunk noiseChunk) {
        this.preparedNoiseChunk = Objects.requireNonNull(noiseChunk, "noiseChunk");
    }

    // Built on first use: FEATURES sessions build this facade but never read the noise chunk,
    // and wrapping the density functions was a sixth of a section's FEATURES time.
    @javax.annotation.Nullable
    private java.util.function.Supplier<NoiseChunk> noiseChunkSupplier;

    public void setNoiseChunkSupplier(java.util.function.Supplier<NoiseChunk> supplier) {
        this.noiseChunkSupplier = supplier;
    }

    // SURFACE reads only the preliminary surface from its noise chunk: one per column serves every
    // section's pass (building it per section, with its eager flat caches, was a fifth of SURFACE).
    @javax.annotation.Nullable
    private java.util.function.Supplier<NoiseChunk> surfaceNoiseChunkSupplier;

    public void setSurfaceNoiseChunkSupplier(java.util.function.Supplier<NoiseChunk> supplier) {
        this.surfaceNoiseChunkSupplier = supplier;
    }

    @Override
    public NoiseChunk getOrCreateNoiseChunk(Function<ChunkAccess, NoiseChunk> noiseChunkCreator) {
        if (this.surfacePass && this.surfaceNoiseChunkSupplier != null) {
            return this.surfaceNoiseChunkSupplier.get();
        }
        if (this.preparedNoiseChunk == null && this.noiseChunkSupplier != null) {
            this.preparedNoiseChunk = this.noiseChunkSupplier.get();
        }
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
        // Unlocked: the target section belongs to this generation task alone.
        return this.reader.targetSection().setBlockState(
                SectionPos.sectionRelative(pos.getX()),
                SectionPos.sectionRelative(y),
                SectionPos.sectionRelative(pos.getZ()),
                state,
                false);
    }

    @Override
    public int getHeight(Heightmap.Types type, int localX, int localZ) {
        ChunkPos pos = this.reader.chunk().getPos();
        return this.reader.height(type, pos.getMinBlockX() + localX, pos.getMinBlockZ() + localZ);
    }

    @Override
    public int getMinBuildHeight() {
        if (this.surfacePass) {
            return this.surfaceScanMinY;
        }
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

    /**
     * Vanilla stages build their {@code WorldGenerationContext} from this accessor
     * ({@code CarvingContext}, surface block-column write guard). It must describe the level, not
     * the target section: a 16-block accessor makes {@code CarvingContext.getMinGenY()} the section
     * bottom and {@code getGenDepth()} 16, so caves only carve the bottom eight layers of every
     * section and all of them fall under {@code lavaLevel = aboveBottom(8)}, i.e. a lava band in
     * every section. Writes outside the target section are still discarded by
     * {@link #setBlockState}, so widening the accessor does not widen the write range.
     */
    @Override
    public LevelHeightAccessor getHeightAccessorForGeneration() {
        return this.reader.levelHeightAccessor();
    }

    /** Section-bounded accessor; only the noise facade uses it to clamp {@code fillFromNoise}. */
    protected LevelHeightAccessor boundedHeightAccessor() {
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

    /**
     * Generated block entities stay on this facade (its own {@code ProtoChunk} map), never on the
     * live column: the generated section is not part of the {@code LevelChunk} until it is
     * materialized, so the live chunk still reports air there and rejects the entity ("state air
     * does not allow it"), and a fresh column's throwaway ProtoChunk would drop it. The runtime
     * carries them as NBT to materialization (see {@link #generatedBlockEntities()}).
     */
    @Override
    public void setBlockEntity(BlockEntity blockEntity) {
        if (this.reader.isTargetY(blockEntity.getBlockPos().getY())) {
            super.setBlockEntity(blockEntity);
        }
    }

    @Override
    @Nullable
    public BlockEntity getBlockEntity(BlockPos pos) {
        if (this.reader.isTargetY(pos.getY())) {
            return super.getBlockEntity(pos);
        }
        return null;
    }

    /** Block entities generated into the target section during this session. */
    public java.util.List<BlockEntity> generatedBlockEntities() {
        return java.util.List.copyOf(this.blockEntities.values());
    }

    @Override
    public void addEntity(Entity entity) {
    }

    @Override
    public void removeBlockEntity(BlockPos pos) {
        if (this.reader.isTargetY(pos.getY())) {
            super.removeBlockEntity(pos);
        }
    }
}
