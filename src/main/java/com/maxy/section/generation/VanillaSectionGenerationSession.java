package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * Per-target-section generation state. One session owns exactly one output section and one
 * read-only column context; it never creates a section array indexed by the column section count.
 */
public final class VanillaSectionGenerationSession {
    private static final long STRUCTURE_INDEX_CACHE_KEY = Long.MIN_VALUE;

    private final ServerLevel level;
    private final ChunkAccess chunk;
    private final int sectionY;
    private final ChunkGenerator generator;
    private final RandomState randomState;
    private final BiomeManager biomeManager;
    private final long seed;
    private final StructureManager structureManager;
    private final Registry<Biome> biomes;
    private final ColumnGenerationContext column;
    private final boolean generateStructures;
    private final VanillaSectionStructureIndex.ColumnStructureSource structureColumnSource;
    private final VanillaSectionFinalStateSource finalStateSource;
    private final VanillaSectionDeferredWriteBus deferredWriteBus;
    private final long sectionPos;
    private final GeneratedSectionAccess access;
    private final List<SectionStatus> stageTrace = new ArrayList<>();
    private final List<net.minecraft.core.BlockPos> postProcessing = new ArrayList<>();

    private LevelChunkSection targetSection;
    private VanillaSectionColumnReader reader;
    private VanillaSectionTargetChunkAccess targetChunk;
    private NoiseSectionTargetChunkAccess noiseTargetChunk;
    private NoiseChunk preparedNoiseChunk;
    private VanillaSectionStructureIndex structureIndex;
    private VanillaSectionFeatureRegion featureRegion;
    private SectionGeneratorStageInvoker stageInvoker;
    private NoiseChunk noiseChunk;
    private SectionStatus status = SectionStatus.EMPTY;
    private SectionStatus stageStartStatus = SectionStatus.EMPTY;
    private int stageStartTargetWrites;
    private int surfaceWriteCount;
    private int featureRegionPlacementCount;
    private int structurePlacementCount;
    private int structureIntersectionCount;
    private boolean structureDeferred;
    @Nullable
    private String structureDeferralReason;
    private int structureMissingDependencyCount;
    private int structureWaitingColumnCount;
    private int structureMissingStartCount;
    private boolean featuresDeferred;
    @Nullable
    private String featureDeferralReason;
    private int featureMissingDependencyCount;
    private List<SectionPos> featureMissingSections = List.of();
    private List<ChunkPos> featureMissingColumns = List.of();

    private VanillaSectionGenerationSession(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState,
            ColumnGenerationContext column,
            boolean generateStructures,
            VanillaSectionStructureIndex.ColumnStructureSource structureColumnSource,
            VanillaSectionFinalStateSource finalStateSource,
            VanillaSectionDeferredWriteBus deferredWriteBus) {
        this.level = Objects.requireNonNull(level, "level");
        this.chunk = Objects.requireNonNull(chunk, "chunk");
        this.sectionY = sectionY;
        this.generator = Objects.requireNonNull(generator, "generator");
        this.randomState = Objects.requireNonNull(randomState, "randomState");
        this.seed = level.getSeed();
        this.biomeManager = new BiomeManager(
                (quartX, quartY, quartZ) -> generator.getBiomeSource()
                        .getNoiseBiome(quartX, quartY, quartZ, randomState.sampler()),
                BiomeManager.obfuscateSeed(this.seed));
        this.structureManager = level.structureManager();
        this.biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        this.column = Objects.requireNonNull(column, "column");
        this.generateStructures = generateStructures;
        this.structureColumnSource = Objects.requireNonNull(structureColumnSource, "structureColumnSource");
        this.finalStateSource = Objects.requireNonNull(finalStateSource, "finalStateSource");
        this.deferredWriteBus = Objects.requireNonNull(deferredWriteBus, "deferredWriteBus");
        this.sectionPos = SectionPos.asLong(chunk.getPos().x, sectionY, chunk.getPos().z);
        this.targetSection = new LevelChunkSection(this.biomes);
        this.access = new GeneratedSectionAccess(this);
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY) {
        VanillaSectionGenerationAdapter.requireSupported(level.getChunkSource().getGenerator());
        return create(
                level,
                chunk,
                sectionY,
                level.getChunkSource().getGenerator(),
                level.getChunkSource().randomState());
    }

    /**
     * Creates a session for a column that is not loaded and has no {@code LevelChunk}.
     *
     * <p>The synthetic column is bounded to the target section's 16 blocks. It is not a
     * full-height facade: the session and target chunk therefore cannot allocate or iterate the
     * configured column height. Column metadata and block reads outside the target section still
     * resolve through the normal column metadata/generator path.</p>
     */
    public static VanillaSectionGenerationSession createFresh(
            ServerLevel level,
            ChunkPos chunkPos,
            int sectionY) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(chunkPos, "chunkPos");
        VanillaSectionGenerationAdapter.requireSupported(level.getChunkSource().getGenerator());
        int minBlockY = SectionPos.sectionToBlockCoord(sectionY);
        ProtoChunk column = new ProtoChunk(
                chunkPos,
                UpgradeData.EMPTY,
                LevelHeightAccessor.create(minBlockY, 16),
                level.registryAccess().registryOrThrow(Registries.BIOME),
                null);
        return create(level, column, sectionY);
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ColumnGenerationContext column) {
        VanillaSectionGenerationAdapter.requireSupported(level.getChunkSource().getGenerator());
        return new VanillaSectionGenerationSession(
                level,
                chunk,
                sectionY,
                level.getChunkSource().getGenerator(),
                level.getChunkSource().randomState(),
                column,
                worldGeneratesStructures(level),
                columnStructureSource(level),
                VanillaSectionFinalStateSource.loadedColumns(level),
                runtimeDeferredWriteBus(level));
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState) {
        return create(level, chunk, sectionY, generator, randomState, worldGeneratesStructures(level));
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState,
            boolean generateStructures) {
        return new VanillaSectionGenerationSession(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                runtimeColumnContext(level, chunk, generator, randomState),
                generateStructures,
                columnStructureSource(level),
                VanillaSectionFinalStateSource.loadedColumns(level),
                runtimeDeferredWriteBus(level));
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState,
            boolean generateStructures,
            VanillaSectionStructureIndex.ColumnStructureSource structureColumnSource) {
        return create(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                generateStructures,
                structureColumnSource,
                VanillaSectionFinalStateSource.loadedColumns(level),
                runtimeDeferredWriteBus(level));
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState,
            VanillaSectionFinalStateSource finalStateSource) {
        return create(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                worldGeneratesStructures(level),
                columnStructureSource(level),
                finalStateSource,
                runtimeDeferredWriteBus(level));
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState,
            VanillaSectionFinalStateSource finalStateSource,
            VanillaSectionDeferredWriteBus deferredWriteBus) {
        return create(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                worldGeneratesStructures(level),
                columnStructureSource(level),
                finalStateSource,
                deferredWriteBus);
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState,
            boolean generateStructures,
            VanillaSectionStructureIndex.ColumnStructureSource structureColumnSource,
            VanillaSectionFinalStateSource finalStateSource) {
        return create(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                generateStructures,
                structureColumnSource,
                finalStateSource,
                runtimeDeferredWriteBus(level));
    }

    public static VanillaSectionGenerationSession create(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            ChunkGenerator generator,
            RandomState randomState,
            boolean generateStructures,
            VanillaSectionStructureIndex.ColumnStructureSource structureColumnSource,
            VanillaSectionFinalStateSource finalStateSource,
            VanillaSectionDeferredWriteBus deferredWriteBus) {
        return new VanillaSectionGenerationSession(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                runtimeColumnContext(level, chunk, generator, randomState),
                generateStructures,
                structureColumnSource,
                finalStateSource,
                deferredWriteBus);
    }

    public ServerLevel level() {
        return this.level;
    }

    public ChunkAccess chunk() {
        return this.chunk;
    }

    public int sectionY() {
        return this.sectionY;
    }

    public long sectionPos() {
        return this.sectionPos;
    }

    public ChunkGenerator generator() {
        return this.generator;
    }

    public VanillaSectionGeneratorKind generatorKind() {
        return VanillaSectionGenerationAdapter.kind(this.generator);
    }

    public SectionGeneratorStageInvoker stageInvoker() {
        if (this.stageInvoker == null) {
            this.stageInvoker = new SectionGeneratorStageInvoker(
                    this.level,
                    this.generator,
                    this.randomState,
                    this.structureManager);
        }
        return this.stageInvoker;
    }

    public RandomState randomState() {
        return this.randomState;
    }

    public BiomeManager biomeManager() {
        return this.biomeManager;
    }

    public long seed() {
        return this.seed;
    }

    public StructureManager structureManager() {
        return this.structureManager;
    }

    public Registry<Biome> biomes() {
        return this.biomes;
    }

    public ColumnGenerationContext column() {
        return this.column;
    }

    public VanillaSectionFinalStateSource finalStateSource() {
        return this.finalStateSource;
    }

    public LevelChunkSection targetSection() {
        return this.targetSection;
    }

    public SectionStatus status() {
        return this.status;
    }

    /**
     * Seeds a fresh session with the status a resumed section already reached. This keeps
     * {@code stageStartStatus} correct when a deferred FEATURES or STRUCTURE_REFERENCES stage is
     * retried without replaying earlier stages.
     */
    public void resumeFrom(SectionStatus status) {
        Objects.requireNonNull(status, "status");
        if (this.status != SectionStatus.EMPTY || !this.stageTrace.isEmpty()) {
            throw new IllegalStateException("Section generation has already started");
        }
        this.status = status;
    }

    public GeneratedSectionAccess access() {
        return this.access;
    }

    public List<SectionStatus> stageTrace() {
        return List.copyOf(this.stageTrace);
    }

    public List<net.minecraft.core.BlockPos> postProcessing() {
        return List.copyOf(this.postProcessing);
    }

    public int discardedWriteCount() {
        int discarded = this.targetChunk == null ? 0 : this.targetChunk.discardedWrites();
        if (this.noiseTargetChunk != null) {
            discarded += this.noiseTargetChunk.discardedWrites();
        }
        return discarded;
    }

    public int targetWriteCount() {
        int writes = this.targetChunk == null ? 0 : this.targetChunk.targetWrites();
        if (this.noiseTargetChunk != null) {
            writes += this.noiseTargetChunk.targetWrites();
        }
        return writes;
    }

    public void recordSurfaceWrites(int writes) {
        this.surfaceWriteCount += Math.max(0, writes);
    }

    public int surfaceWriteCount() {
        return this.surfaceWriteCount;
    }

    public int noiseColumnSamples() {
        return this.reader == null ? 0 : this.reader.noiseColumnSamples();
    }

    public int neighbourSectionReads() {
        return this.reader == null ? 0 : this.reader.neighbourSectionReads();
    }

    public int columnFinalStateReadCount() {
        return this.reader == null ? 0 : this.reader.finalStateReads();
    }

    public int columnBaseNoiseFallbackReadCount() {
        return this.reader == null ? 0 : this.reader.baseNoiseFallbackReads();
    }

    public int featureFinalStateReadCount() {
        return this.featureRegion == null ? 0 : this.featureRegion.finalStateReads();
    }

    public int finalStateReadCount() {
        return this.columnFinalStateReadCount() + this.featureFinalStateReadCount();
    }

    public int baseNoiseFallbackReadCount() {
        return this.columnBaseNoiseFallbackReadCount();
    }

    public boolean structureDeferred() {
        return this.structureDeferred;
    }

    @Nullable
    public String structureDeferralReason() {
        return this.structureDeferralReason;
    }

    public int structureMissingDependencyCount() {
        return this.structureMissingDependencyCount;
    }

    public int structureWaitingColumnCount() {
        return this.structureWaitingColumnCount;
    }

    public int structureMissingStartCount() {
        return this.structureMissingStartCount;
    }

    public boolean featuresDeferred() {
        return this.featuresDeferred;
    }

    @Nullable
    public String featureDeferralReason() {
        return this.featureDeferralReason;
    }

    public int featureMissingDependencyCount() {
        return this.featureMissingDependencyCount;
    }

    public java.util.List<SectionPos> featureMissingSections() {
        return this.featureMissingSections;
    }

    public java.util.List<ChunkPos> featureMissingColumns() {
        return this.featureMissingColumns;
    }

    public int postProcessingCount() {
        return this.postProcessing.size();
    }

    public void truncatePostProcessing(int size) {
        if (size < 0 || size > this.postProcessing.size()) {
            throw new IllegalArgumentException("Invalid post-processing snapshot size " + size);
        }
        while (this.postProcessing.size() > size) {
            this.postProcessing.remove(this.postProcessing.size() - 1);
        }
    }

    public LevelHeightAccessor boundedAccessor() {
        return LevelHeightAccessor.create(SectionPos.sectionToBlockCoord(this.sectionY), 16);
    }

    public VanillaSectionColumnReader reader() {
        if (this.reader == null) {
            this.reader = new VanillaSectionColumnReader(
                    this.chunk,
                    this.column,
                    this.sectionY,
                    this.targetSection,
                    this.finalStateSource,
                    this.level);
        }
        return this.reader;
    }

    public VanillaSectionTargetChunkAccess targetChunk() {
        if (this.targetChunk == null) {
            this.targetChunk = new VanillaSectionTargetChunkAccess(
                    this.reader(),
                    this.biomes,
                    this.boundedAccessor(),
                    this.targetSection,
                    this.postProcessing::add);
            if (this.hasNoiseCoverage()) {
                this.prepareNoiseTargetChunk();
                this.targetChunk.setPreparedNoiseChunk(this.preparedNoiseChunk);
            }
        }
        return this.targetChunk;
    }

    /**
     * Prepares the noise facade and its {@link NoiseChunk} on the server thread. The vanilla
     * {@code fillFromNoise} worker must not create the noise chunk itself: {@code Beardifier} can
     * re-enter {@code StructureManager} and wait for the server thread.
     */
    public NoiseSectionTargetChunkAccess prepareNoiseTargetChunk() {
        if (!this.hasNoiseCoverage()) {
            throw new IllegalStateException("Noise target section is outside the generator height");
        }
        if (this.noiseTargetChunk == null) {
            this.noiseTargetChunk = new NoiseSectionTargetChunkAccess(
                    this.reader(),
                    this.biomes,
                    this.boundedAccessor(),
                    this.targetSection,
                    this.postProcessing::add);
        }
        if (this.preparedNoiseChunk == null) {
            NoiseGeneratorSettings settings = noiseGenerator().generatorSettings().value();
            this.preparedNoiseChunk = NoiseChunk.forChunk(
                    this.noiseTargetChunk,
                    this.randomState,
                    Beardifier.forStructuresInChunk(this.structureManager, this.noiseTargetChunk.getPos()),
                    settings,
                    globalFluidPicker(settings),
                    Blender.empty());
            this.noiseTargetChunk.setNoiseChunk(this.preparedNoiseChunk);
        }
        return this.noiseTargetChunk;
    }

    /**
     * Surface rules must only run on sections that can contain the column's surface. Running the
     * vanilla surface system on every section lets its downward scan repaint stone below the
     * surface, which produces grass/sand/water stacked under the actual terrain.
     */
    public boolean surfaceIntersectsTargetSection() {
        int columnMin = Integer.MAX_VALUE;
        int columnMax = Integer.MIN_VALUE;
        for (int z = 0; z < ColumnMetadata.COLUMN_WIDTH; z++) {
            for (int x = 0; x < ColumnMetadata.COLUMN_WIDTH; x++) {
                int height = this.column.height(
                        net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG,
                        net.minecraft.world.level.ChunkPos.getX(this.column.columnKey()) * 16 + x,
                        net.minecraft.world.level.ChunkPos.getZ(this.column.columnKey()) * 16 + z);
                if (height < columnMin) {
                    columnMin = height;
                }
                if (height > columnMax) {
                    columnMax = height;
                }
            }
        }
        if (columnMin == Integer.MAX_VALUE) {
            return false;
        }

        int sectionMin = SectionPos.sectionToBlockCoord(this.sectionY);
        int sectionMax = sectionMin + 15;
        int surfaceDepthMargin = 8;
        return sectionMax >= columnMin - surfaceDepthMargin && sectionMin <= columnMax;
    }

    public boolean hasNoiseCoverage() {
        if (!(this.generator instanceof NoiseBasedChunkGenerator noiseGenerator)) {
            return false;
        }
        NoiseGeneratorSettings settings = noiseGenerator.generatorSettings().value();
        int targetMin = SectionPos.sectionToBlockCoord(this.sectionY);
        int targetMax = targetMin + 16;
        int noiseMin = settings.noiseSettings().minY();
        int noiseMax = noiseMin + settings.noiseSettings().height();
        return targetMax > noiseMin && targetMin < noiseMax;
    }

    private NoiseBasedChunkGenerator noiseGenerator() {
        if (this.generator instanceof NoiseBasedChunkGenerator noiseGenerator) {
            return noiseGenerator;
        }
        throw new IllegalStateException(
                "Generator " + this.generator.getClass().getName() + " is not noise-based");
    }

    public VanillaSectionTargetChunkAccess prepareCarverTarget() {
        VanillaSectionTargetChunkAccess target = this.targetChunk();
        if (this.hasNoiseCoverage()) {
            this.prepareNoiseTargetChunk();
            target.setPreparedNoiseChunk(this.preparedNoiseChunk);
        }
        return target;
    }

    /**
     * Fills only the target section from the flat generator's layer list.
     *
     * <p>{@link FlatLevelSource#fillFromNoise} indexes its layer list from the chunk's minimum
     * build height, so calling it with a section-bounded facade would start at layer zero for every
     * section. This writer preserves the world layer index while allocating and writing only the
     * target section.</p>
     */
    public void fillFlatSection() {
        if (!(this.generator instanceof FlatLevelSource flat)) {
            throw new IllegalStateException(
                    "Flat section fill requires FlatLevelSource, got "
                            + this.generator.getClass().getName());
        }
        var layers = flat.settings().getLayers();
        int worldMin = this.level.getMinBuildHeight();
        int targetMin = SectionPos.sectionToBlockCoord(this.sectionY);
        ChunkPos chunkPos = this.chunk.getPos();
        VanillaSectionTargetChunkAccess target = this.targetChunk();
        Heightmap oceanFloor = target.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = target.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        for (int localY = 0; localY < 16; localY++) {
            int worldY = targetMin + localY;
            int layerIndex = worldY - worldMin;
            if (layerIndex < 0 || layerIndex >= layers.size()) {
                continue;
            }
            BlockState state = layers.get(layerIndex);
            if (state == null) {
                continue;
            }
            for (int localX = 0; localX < 16; localX++) {
                for (int localZ = 0; localZ < 16; localZ++) {
                    target.setBlockState(
                            mutable.set(
                                    chunkPos.getMinBlockX() + localX,
                                    worldY,
                                    chunkPos.getMinBlockZ() + localZ),
                            state,
                            false);
                    oceanFloor.update(localX, worldY, localZ, state);
                    worldSurface.update(localX, worldY, localZ, state);
                }
            }
        }
    }

    public Holder<Biome> biomeAtQuart(int quartX, int quartY, int quartZ) {
        long key = net.minecraft.core.BlockPos.asLong(quartX, quartY, quartZ);
        return this.column.computeSecondaryIfAbsent(
                key,
                () -> this.generator.getBiomeSource()
                        .getNoiseBiome(quartX, quartY, quartZ, this.randomState.sampler()));
    }

    public VanillaSectionStructureIndex structureIndex() {
        if (this.structureIndex != null && this.structureIndex.resolutionComplete()) {
            return this.structureIndex;
        }

        VanillaSectionStructureIndex index =
                VanillaSectionStructureIndex.from(this.chunk, this.structureColumnSource);
        if (index.resolutionComplete()) {
            this.structureIndex = this.column.computeIfAbsent(
                    STRUCTURE_INDEX_CACHE_KEY,
                    () -> index);
            return this.structureIndex;
        }

        return index;
    }

    public VanillaSectionFeatureRegion featureRegion() {
        if (this.featureRegion == null) {
            int minSection = this.chunk.getMinSection();
            int maxSection = this.chunk.getMaxSection() - 1;
            int verticalRadius = Math.max(this.sectionY - minSection, maxSection - this.sectionY);
            this.featureRegion = new VanillaSectionFeatureRegion(
                    this,
                    Math.max(0, verticalRadius),
                    VanillaSectionFeatureRegion.FEATURE_HORIZONTAL_WRITE_RADIUS,
                    this.finalStateSource,
                    this.deferredWriteBus);
        }
        return this.featureRegion;
    }

    public VanillaSectionDeferredWriteBus deferredWriteBus() {
        return this.deferredWriteBus;
    }

    public int structureStartCount() {
        return this.structureIndex().startCount();
    }

    public int structureReferenceCount() {
        return this.structureIndex().referenceCount();
    }

    public int featurePlacementCount() {
        return this.featureRegionPlacementCount;
    }

    public int structurePlacementCount() {
        return this.structurePlacementCount;
    }

    public int structureIntersectionCount() {
        return this.structureIntersectionCount;
    }

    public int featureTargetWriteCount() {
        return this.featureRegion == null ? 0 : this.featureRegion.targetWrites();
    }

    public int featureDeferredWriteCount() {
        return this.featureRegion == null ? 0 : this.featureRegion.deferredWrites();
    }

    public int featureDrainedWriteCount() {
        return this.featureRegion == null ? 0 : this.featureRegion.drainedWrites();
    }

    public int featureBusPendingWriteCount() {
        return this.deferredWriteBus.pendingWriteCount();
    }

    public int featureBusDeferredWriteCount() {
        return this.deferredWriteBus.deferredWriteCount();
    }

    public int featureBusDrainedWriteCount() {
        return this.deferredWriteBus.drainedWriteCount();
    }

    public int featureBusOverwrittenWriteCount() {
        return this.deferredWriteBus.overwrittenWriteCount();
    }

    public int featureBusLateWriteCount() {
        return this.deferredWriteBus.lateWriteCount();
    }

    public java.util.Map<Long, Integer> featureBusPendingWritesBySection() {
        return this.deferredWriteBus.pendingWritesBySection();
    }

    public java.util.Map<Long, Integer> featureBusLateWritesBySection() {
        return this.deferredWriteBus.lateWritesBySection();
    }

    public int featureRejectedWriteCount() {
        return this.featureRegion == null ? 0 : this.featureRegion.rejectedWrites();
    }

    public int featureDuplicateWriteCount() {
        return this.featureRegion == null ? 0 : this.featureRegion.duplicateWrites();
    }

    public java.util.Map<Long, Integer> featureDeferredWritesBySection() {
        return this.featureRegion == null ? java.util.Map.of() : this.featureRegion.deferredWritesBySection();
    }

    public boolean generateStructures() {
        return this.generateStructures;
    }

    private static boolean worldGeneratesStructures(ServerLevel level) {
        if (level.getServer() == null) {
            return true;
        }
        return level.getServer().getWorldData().worldGenOptions().generateStructures();
    }

    private static VanillaSectionDeferredWriteBus runtimeDeferredWriteBus(ServerLevel level) {
        SectionRuntime runtime = SectionRuntime.get(level);
        return runtime == null
                ? new VanillaSectionDeferredWriteBus()
                : runtime.deferredWriteBus();
    }

    private static ColumnGenerationContext runtimeColumnContext(
            ServerLevel level,
            ChunkAccess chunk,
            ChunkGenerator generator,
            RandomState randomState) {
        long columnKey = chunk.getPos().toLong();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime != null) {
            VanillaColumnGenerationContext column = runtime.getGenerationColumn(columnKey);
            if (column != null && !(level.getServer() instanceof GameTestServer)) {
                return column.cache();
            }
            if (column != null && generator == level.getChunkSource().getGenerator()) {
                return column.cache();
            }
        }

        if (level.getServer() instanceof GameTestServer) {
            // GameTest constructs explicit noise generators for feature fixtures. Those sessions
            // use test metadata derived from the same generator; the production path above reads
            // only persisted column metadata and never creates it in a section stage.
            ColumnMetadata target =
                    ColumnMetadata.generateSurfaceOnly(level, chunk.getPos(), generator, randomState);
            Map<Long, ColumnMetadata> metadataCache = new HashMap<>();
            metadataCache.put(columnKey, target);
            ColumnMetadataProvider provider = key -> metadataCache.computeIfAbsent(
                    key,
                    column -> ColumnMetadata.generateSurfaceOnly(
                            level,
                            new ChunkPos(ChunkPos.getX(column), ChunkPos.getZ(column)),
                            generator,
                            randomState));
            return new ColumnGenerationContext(columnKey, target, provider);
        }

        return new ColumnGenerationContext(columnKey);
    }

    private static VanillaSectionStructureIndex.ColumnStructureSource columnStructureSource(ServerLevel level) {
        return chunkPos -> {
            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime != null) {
                return runtime.getColumnStructureData(chunkPos);
            }

            LevelChunk loaded = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
            return loaded == null
                    ? null
                    : VanillaSectionStructureIndex.ColumnStructureData.from(loaded);
        };
    }

    public void recordFeaturePlacements(int placements) {
        this.featureRegionPlacementCount = placements;
    }

    public void recordStructurePlacements(int intersections, int placements) {
        this.structureIntersectionCount = intersections;
        this.structurePlacementCount = placements;
    }

    /**
     * Populates the target section's 4x4x4 biome container from the same biome source/random state
     * used by the section stages. Without this the facade keeps the default plains biome, which
     * makes surface rules and feature biome selection disagree with the column.
     */
    public void fillTargetSectionBiomes() {
        int quartX = SectionPos.x(this.sectionPos) * 4;
        int quartY = this.sectionY * 4;
        int quartZ = SectionPos.z(this.sectionPos) * 4;
        this.targetSection.fillBiomesFromNoise(
                this.generator.getBiomeSource(),
                this.randomState.sampler(),
                quartX,
                quartY,
                quartZ);
    }

    public NoiseChunk noiseChunk() {
        if (this.noiseChunk == null) {
            NoiseGeneratorSettings settings = noiseGenerator().generatorSettings().value();
            this.noiseChunk = NoiseChunk.forChunk(
                    this.chunk,
                    this.randomState,
                    Beardifier.forStructuresInChunk(this.structureManager, this.chunk.getPos()),
                    settings,
                    globalFluidPicker(settings),
                    Blender.empty());
        }
        return this.noiseChunk;
    }

    public void beginStage(SectionStatus stage) {
        this.stageStartStatus = this.status;
        this.stageStartTargetWrites = this.targetWriteCount();
        this.status = stage;
        this.stageTrace.add(stage);
        if (stage == SectionStatus.STRUCTURE_STARTS || stage == SectionStatus.STRUCTURE_REFERENCES) {
            this.structureDeferred = false;
            this.structureDeferralReason = null;
            this.structureMissingDependencyCount = 0;
            this.structureWaitingColumnCount = 0;
            this.structureMissingStartCount = 0;
        }
        if (stage == SectionStatus.FEATURES) {
            this.featuresDeferred = false;
            this.featureDeferralReason = null;
            this.featureMissingDependencyCount = 0;
        }
    }

    public void deferStructures(VanillaSectionStructureIndex index) {
        Objects.requireNonNull(index, "index");
        if (this.status == SectionStatus.STRUCTURE_REFERENCES) {
            this.status = this.stageStartStatus;
        }
        if (!this.stageTrace.isEmpty()
                && this.stageTrace.get(this.stageTrace.size() - 1) == SectionStatus.STRUCTURE_REFERENCES) {
            this.stageTrace.remove(this.stageTrace.size() - 1);
        }
        this.structureDeferred = true;
        this.structureDeferralReason = index.deferralReason();
        this.structureMissingDependencyCount = index.missingDependencyCount();
        this.structureWaitingColumnCount = index.waitingColumnCount();
        this.structureMissingStartCount = index.missingStartCount();
    }

    public void deferFeatures(VanillaSectionFeatureDependencyException exception) {
        Objects.requireNonNull(exception, "exception");
        if (this.status == SectionStatus.FEATURES) {
            this.status = this.stageStartStatus;
        }
        if (!this.stageTrace.isEmpty()
                && this.stageTrace.get(this.stageTrace.size() - 1) == SectionStatus.FEATURES) {
            this.stageTrace.remove(this.stageTrace.size() - 1);
        }
        this.featuresDeferred = true;
        this.featureDeferralReason = exception.getMessage();
        this.featureMissingDependencyCount = exception.missingDependencyCount();
        java.util.Set<SectionPos> missingSections = new java.util.LinkedHashSet<>(exception.missingSections());
        for (net.minecraft.core.BlockPos blockPos : exception.missingBlocks()) {
            missingSections.add(SectionPos.of(blockPos));
        }
        this.featureMissingSections = List.copyOf(missingSections);
        this.featureMissingColumns = List.copyOf(exception.missingColumns());
    }

    public int stageTargetWrites() {
        return this.targetWriteCount() - this.stageStartTargetWrites;
    }

    public void replaceTargetSection(LevelChunkSection section) {
        this.targetSection = Objects.requireNonNull(section, "section");
        if (this.reader != null) {
            throw new IllegalStateException("Cannot replace the target section after the column reader is created");
        }
        if (this.targetChunk != null) {
            throw new IllegalStateException("Cannot replace the target section after the facade is created");
        }
    }

    public void installIntoTargetChunk() {
        int index = this.chunk.getSectionIndexFromSectionY(this.sectionY);
        if (index < 0) {
            throw new IllegalStateException("Target section " + this.sectionY + " is outside the column");
        }
        ((ChunkAccessAccessor) this.chunk).maxy$getSectionsArray()[index] = this.targetSection;
    }

    private static Aquifer.FluidPicker globalFluidPicker(NoiseGeneratorSettings settings) {
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        int seaLevel = settings.seaLevel();
        Aquifer.FluidStatus water = new Aquifer.FluidStatus(seaLevel, settings.defaultFluid());
        return (x, y, z) -> y < Math.min(-54, seaLevel) ? lava : water;
    }

    static final class GeneratedSectionAccess implements com.maxy.section.SectionAccess {
        private final VanillaSectionGenerationSession session;

        private GeneratedSectionAccess(VanillaSectionGenerationSession session) {
            this.session = session;
        }

        @Override
        public long getPos() {
            return this.session.sectionPos;
        }

        @Override
        public SectionStatus getStatus() {
            return this.session.status;
        }

        @Override
        public boolean isEmpty() {
            return this.session.targetSection.hasOnlyAir();
        }

        public LevelChunkSection section() {
            return this.session.targetSection;
        }
    }
}
