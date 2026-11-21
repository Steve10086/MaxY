package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

/**
 * Read-only column context for one target section.
 *
 * <p>The reader never writes and never materializes another section. Blocks inside the target
 * section are served from the in-progress output section; blocks outside it are served from the
 * read-only final-state source when the column is already loaded, then from an already populated
 * neighbour section. If neither is available the read is reported as a base-noise fallback and
 * returns air; it deliberately does not create a full-column {@code NoiseColumn}, because that
 * turns one surface read into a whole-column noise build. Base-noise fallback reads and
 * final-state hits are counted separately.</p>
 */
public final class VanillaSectionColumnReader {
    private final ChunkAccess chunk;
    private final LevelHeightAccessor worldHeight;
    private final ColumnGenerationContext column;
    private final int targetSectionY;
    private final int targetMinY;
    private final int targetMaxY;
    private final LevelChunkSection targetSection;
    private final VanillaSectionFinalStateSource finalStateSource;
    private int noiseColumnSamples;
    private int neighbourSectionReads;
    private int finalStateReads;
    private int baseNoiseFallbackReads;
    private int surfaceProfileReads;
    @Nullable
    private SurfacePass surfacePass;

    public VanillaSectionColumnReader(
            ChunkAccess chunk,
            ColumnGenerationContext column,
            int targetSectionY,
            LevelChunkSection targetSection) {
        this(
                chunk,
                column,
                targetSectionY,
                targetSection,
                VanillaSectionFinalStateSource.unavailable());
    }

    public VanillaSectionColumnReader(
            ChunkAccess chunk,
            ColumnGenerationContext column,
            int targetSectionY,
            LevelChunkSection targetSection,
            VanillaSectionFinalStateSource finalStateSource) {
        this(
                chunk,
                column,
                targetSectionY,
                targetSection,
                finalStateSource,
                chunk);
    }

    public VanillaSectionColumnReader(
            ChunkAccess chunk,
            ColumnGenerationContext column,
            int targetSectionY,
            LevelChunkSection targetSection,
            VanillaSectionFinalStateSource finalStateSource,
            LevelHeightAccessor worldHeight) {
        this.chunk = Objects.requireNonNull(chunk, "chunk");
        this.worldHeight = Objects.requireNonNull(worldHeight, "worldHeight");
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
        return this.worldHeight;
    }

    public int targetSectionY() {
        return this.targetSectionY;
    }

    public ColumnGenerationContext column() {
        return this.column;
    }

    public int targetMinY() {
        return this.targetMinY;
    }

    @Nullable
    public ColumnNoiseProfile surfaceProfile() {
        SurfacePass pass = this.surfacePass;
        return pass == null ? null : pass.profile;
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

    /**
     * Build height of the level that owns the column. Unlike {@link #worldMinY()} this never
     * collapses to the target section for a fresh, section-bounded {@code ProtoChunk}. Vanilla
     * {@code WorldGenerationContext} anchors ({@code aboveBottom}, {@code bottom}, carver
     * {@code lavaLevel}, cave Y ranges) must resolve against this range, not the section.
     */
    public int levelMinY() {
        return this.worldHeight.getMinBuildHeight();
    }

    public int levelHeight() {
        return this.worldHeight.getHeight();
    }

    public LevelHeightAccessor levelHeightAccessor() {
        return LevelHeightAccessor.create(this.levelMinY(), this.levelHeight());
    }

    public LevelChunkSection targetSection() {
        return this.targetSection;
    }

    public boolean isTargetY(int y) {
        return y >= this.targetMinY && y < this.targetMaxY;
    }

    /**
     * Starts a SURFACE pass. Until {@link #endSurfacePass()} every read outside the target section
     * but inside this column returns the raw {@code NOISE}-stage block from the column profile,
     * which is what vanilla {@code SurfaceSystem.buildSurface} observes for a whole chunk.
     *
     * <p>Final state, live neighbour sections and the air fallback are all wrong for SURFACE:
     * final state is post-surface/post-carver (carved air resets the stone depth), and air above
     * the section resets {@code stoneDepthAbove}/{@code waterHeight} at every section top, which
     * paints surface material under the terrain and leaves sea floors as stone.</p>
     *
     * <p>Solids above the target section are returned as a non-default solid so vanilla does not
     * evaluate the rule chain for blocks whose writes would be discarded anyway; that does not
     * change any value it accumulates (stone depth, water height, run bottom) because those only
     * test air/fluid/solid. Below the target section the default block is returned unchanged, so
     * the eroded-badlands pillar check ({@code is(defaultBlock)}) still stops at real stone.</p>
     */
    public void beginSurfacePass(ColumnNoiseProfile profile, BlockState defaultBlock, BlockState defaultFluid) {
        this.surfacePass = new SurfacePass(
                Objects.requireNonNull(profile, "profile"),
                Objects.requireNonNull(defaultBlock, "defaultBlock"),
                Objects.requireNonNull(defaultFluid, "defaultFluid"));
    }

    public void endSurfacePass() {
        this.surfacePass = null;
    }

    public boolean inSurfacePass() {
        return this.surfacePass != null;
    }

    public BlockState getBlockState(BlockPos pos) {
        int y = pos.getY();
        if (this.isTargetY(y)) {
            return this.targetSection.getBlockState(
                    SectionPos.sectionRelative(pos.getX()),
                    SectionPos.sectionRelative(y),
                    SectionPos.sectionRelative(pos.getZ()));
        }

        SurfacePass pass = this.surfacePass;
        if (pass != null
                && SectionPos.blockToSectionCoord(pos.getX()) == this.chunk.getPos().x
                && SectionPos.blockToSectionCoord(pos.getZ()) == this.chunk.getPos().z) {
            this.surfaceProfileReads++;
            return pass.state(pos.getX() & 15, y, pos.getZ() & 15, y >= this.targetMaxY);
        }

        BlockState finalState = this.finalStateSource.getBlockState(pos.getX(), y, pos.getZ());
        if (finalState != null) {
            this.finalStateReads++;
            return finalState;
        }

        if (!this.chunk.isOutsideBuildHeight(y)) {
            int index = this.chunk.getSectionIndex(y);
            if (index >= 0) {
                LevelChunkSection section = this.chunk.getSection(index);
                if (section != null && !section.hasOnlyAir()) {
                    this.neighbourSectionReads++;
                    return this.chunk.getBlockState(pos);
                }
            }
        }

        this.baseNoiseFallbackReads++;
        return Blocks.AIR.defaultBlockState();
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
        return this.column.height(type, worldX, worldZ);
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

    public int surfaceProfileReads() {
        return this.surfaceProfileReads;
    }

    // Test switch: GameTests compare against evaluating rules below the target too.
    private static volatile boolean skipBelowTargetRules = true;

    public static void setSkipBelowTargetRules(boolean skip) {
        skipBelowTargetRules = skip;
    }

    private static final class SurfacePass {
        private final ColumnNoiseProfile profile;
        private final BlockState defaultBlock;
        private final BlockState defaultFluid;
        private final BlockState skippedSolid;

        private SurfacePass(ColumnNoiseProfile profile, BlockState defaultBlock, BlockState defaultFluid) {
            this.profile = profile;
            this.defaultBlock = defaultBlock;
            this.defaultFluid = defaultFluid.getFluidState().isEmpty()
                    ? Blocks.WATER.defaultBlockState()
                    : defaultFluid;
            this.skippedSolid = defaultBlock.is(Blocks.BEDROCK)
                    ? Blocks.STONE.defaultBlockState()
                    : Blocks.BEDROCK.defaultBlockState();
        }

        private BlockState state(int localX, int y, int localZ, boolean aboveTarget) {
            return switch (this.profile.category(localX, localZ, y)) {
                case ColumnNoiseProfile.AIR -> Blocks.AIR.defaultBlockState();
                case ColumnNoiseProfile.WATER -> this.defaultFluid;
                case ColumnNoiseProfile.LAVA -> Blocks.LAVA.defaultBlockState();
                // Outside the target a surface rule's result is discarded, so neither side may
                // read as the default block (that is what triggers rule evaluation). Below the
                // target the blocks only feed the stone-run scan, which treats any solid alike.
                case ColumnNoiseProfile.DEFAULT_SOLID ->
                        aboveTarget || skipBelowTargetRules ? this.skippedSolid : this.defaultBlock;
                default -> this.skippedSolid;
            };
        }
    }

}
