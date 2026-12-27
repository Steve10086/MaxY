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

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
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
    // Diagnostics only: concrete positions the last deferral was blocked on.
    private List<Long> deferralMissingSections = List.of();
    private List<Long> deferralMissingColumns = List.of();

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
        VanillaSectionGenerationSession session = create(level, column, sectionY);
        session.freshColumn = true;
        return session;
    }

    /** The chunk is a blank stand-in for a column that is not loaded (createFresh). */
    private boolean freshColumn;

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

    /** Section keys ({@link SectionPos#asLong()}) the last deferral reported as missing. */
    public List<Long> deferralMissingSections() {
        return this.deferralMissingSections;
    }

    /** Column keys ({@link ChunkPos#toLong()}) the last deferral reported as missing. */
    public List<Long> deferralMissingColumns() {
        return this.deferralMissingColumns;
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
            this.targetChunk.setBiomesFilled(() -> this.targetBiomesFilled);
            if (this.hasNoiseCoverage()) {
                this.targetChunk.setSurfaceNoiseChunkSupplier(() -> this.column.computeIfAbsent(SURFACE_NOISE_CHUNK_KEY, () -> {
                    long started = GenerationTimings.start();
                    NoiseGeneratorSettings settings = noiseGenerator().generatorSettings().value();
                    NoiseChunk shared = NoiseChunk.forChunk(this.noiseFacade(), this.randomState, this.beardifier(), settings,
                            globalFluidPicker(settings), Blender.empty());
                    PreliminarySurfaceLevels.install(shared, this.randomState, noiseGenerator(), this.level);
                    GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.SURFACE_NOISE_CHUNK, started);
                    return shared;
                }));
                this.targetChunk.setNoiseChunkSupplier(() -> {
                    this.prepareNoiseTargetChunk();
                    return this.preparedNoiseChunk;
                });
            }
        }
        return this.targetChunk;
    }

    /**
     * Prepares the noise facade and its {@link NoiseChunk} on the server thread. The vanilla
     * {@code fillFromNoise} worker must not create the noise chunk itself: {@code Beardifier} can
     * re-enter {@code StructureManager} and wait for the server thread.
     */
    /** The column's shared SURFACE noise chunk (see VanillaSectionTargetChunkAccess#setSurfaceNoiseChunkSupplier). */
    private static final long SURFACE_NOISE_CHUNK_KEY = Long.MIN_VALUE + 11L;

    private NoiseSectionTargetChunkAccess noiseFacade() {
        if (this.noiseTargetChunk == null) {
            this.noiseTargetChunk = new NoiseSectionTargetChunkAccess(
                    this.reader(),
                    this.biomes,
                    this.boundedAccessor(),
                    this.targetSection,
                    this.postProcessing::add);
        }
        return this.noiseTargetChunk;
    }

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
                    this.beardifier(),
                    settings,
                    globalFluidPicker(settings),
                    Blender.empty());
            PreliminarySurfaceLevels.install(this.preparedNoiseChunk, this.randomState, noiseGenerator(), this.level);
            this.noiseTargetChunk.setNoiseChunk(this.preparedNoiseChunk);
        }
        return this.noiseTargetChunk;
    }

    // Test switch: GameTests compare the decoded section against fillFromNoise.
    private static volatile boolean noiseBlockDecodeEnabled = true;

    public static void setNoiseBlockDecodeEnabled(boolean enabled) {
        noiseBlockDecodeEnabled = enabled;
    }

    /**
     * Section NOISE from the column metadata's exact blocks ({@link ColumnNoiseBlocks}): the
     * column pass already evaluated this section's noise, so it is decoded instead of evaluated
     * again. False (the caller runs {@code fillFromNoise}) when the metadata has no blocks or the
     * generator overrides {@code fillFromNoise}, whose own output the column pass did not see.
     */
    public boolean fillNoiseFromColumnBlocks() {
        ColumnMetadata metadata = this.column.metadata();
        ChunkPos pos = this.chunk.getPos();
        if (!noiseBlockDecodeEnabled
                || metadata == null
                || metadata.columnKey() != pos.toLong()
                || metadata.noiseBlocks() == null
                || !metadata.noiseBlocks().covers(SectionPos.sectionToBlockCoord(this.sectionY))
                || OVERRIDES_FILL_FROM_NOISE.get(this.generator.getClass())) {
            return false;
        }
        metadata.noiseBlocks().fill(
                this.targetSection,
                SectionPos.sectionToBlockCoord(this.sectionY),
                pos.getMinBlockX(),
                pos.getMinBlockZ(),
                this.postProcessing::add);
        return true;
    }

    private static final ClassValue<Boolean> OVERRIDES_FILL_FROM_NOISE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("fillFromNoise", Blender.class, RandomState.class, StructureManager.class,
                        net.minecraft.world.level.chunk.ChunkAccess.class).getDeclaringClass() != NoiseBasedChunkGenerator.class;
            } catch (NoSuchMethodException exception) {
                return true;
            }
        }
    };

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

    /**
     * Raw NOISE-stage profile of the target column, when its metadata carries one.
     */
    @Nullable
    public ColumnNoiseProfile surfaceNoiseProfile() {
        ColumnMetadata metadata = this.column.metadata();
        if (metadata == null || metadata.columnKey() != this.chunk.getPos().toLong()) {
            return null;
        }
        return metadata.noiseProfile();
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

    /**
     * Server thread, before NOISE/SURFACE/CARVERS move to a worker: builds the facades and the
     * section NoiseChunk, whose {@code Beardifier} reads the structure manager.
     */
    public void prepareWorkerStages() {
        // Only the Beardifier must be built here: it reads the StructureManager, which waits for
        // the server thread. The NoiseChunk itself (density-function wrapping, the expensive part)
        // is built by the worker on first use, as vanilla builds it inside its worldgen step.
        if (this.hasNoiseCoverage()) {
            this.beardifier();
        }
        this.stageInvoker();
    }

    @Nullable
    private Beardifier preparedBeardifier;

    private Beardifier beardifier() {
        if (this.preparedBeardifier == null) {
            this.preparedBeardifier = Beardifier.forStructuresInChunk(this.structureManager, this.chunk.getPos());
        }
        return this.preparedBeardifier;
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
        // The target section's own biomes were filled from the same source at NOISE.
        if (this.targetBiomesFilled && (quartY >> 2) == this.sectionY
                && (quartX >> 2) == this.chunk.getPos().x && (quartZ >> 2) == this.chunk.getPos().z) {
            return this.targetSection.getNoiseBiome(quartX & 3, quartY & 3, quartZ & 3);
        }
        long key = net.minecraft.core.BlockPos.asLong(quartX, quartY, quartZ);
        return this.column.computeSecondaryIfAbsent(
                key,
                () -> this.generator.getBiomeSource()
                        .getNoiseBiome(quartX, quartY, quartZ, this.randomState.sampler()));
    }

    /**
     * The structures of the session's chunk. A fresh session's blank chunk has none, and none are
     * needed before FEATURES (its NOISE comes from the column metadata, whose fill saw the
     * structures); it is not cached for the column.
     */
    public VanillaSectionStructureIndex structureIndex() {
        return this.freshColumn
                ? VanillaSectionStructureIndex.from(this.chunk, this.structureColumnSource)
                : this.placementStructureIndex();
    }

    /**
     * The structures FEATURES places: the chunk's, or for a fresh session the column's own starts
     * and references ({@link VanillaSectionStructureIndex#fromColumn}), which wait for the column
     * to reach STRUCTURE_REFERENCES.
     */
    public VanillaSectionStructureIndex placementStructureIndex() {
        if (this.structureIndex != null && this.structureIndex.resolutionComplete()) {
            return this.structureIndex;
        }

        VanillaSectionStructureIndex index = this.freshColumn
                ? VanillaSectionStructureIndex.fromColumn(this.chunk.getPos(), this.structureColumnSource)
                : VanillaSectionStructureIndex.from(this.chunk, this.structureColumnSource);
        if (index.resolutionComplete()) {
            this.structureIndex = this.column.computeIfAbsent(
                    STRUCTURE_INDEX_CACHE_KEY,
                    () -> index);
            return this.structureIndex;
        }

        return index;
    }

    // ponytail: metadata for columns that were never initialized, computed from noise on demand
    // for beyond-window feature reads; bounded, per random state.
    private static final java.util.Map<RandomState, java.util.Map<Long, ColumnMetadata>> PROFILE_COLUMNS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final int PROFILE_COLUMN_CAPACITY = 1024;

    /**
     * NOISE-stage approximation of a block outside the FEATURES dependency window: air, the
     * default fluid, lava or the default block, from the column's {@link ColumnNoiseProfile}.
     */
    public BlockState noiseProfileState(int x, int y, int z) {
        if (this.level.isOutsideBuildHeight(y)
                || !(this.generator instanceof NoiseBasedChunkGenerator noiseGenerator)) {
            return Blocks.AIR.defaultBlockState();
        }
        ColumnMetadata metadata = this.profileColumn(ChunkPos.asLong(
                SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)));
        ColumnNoiseProfile profile = metadata == null ? null : metadata.noiseProfile();
        if (profile == null) {
            return Blocks.AIR.defaultBlockState();
        }
        NoiseGeneratorSettings settings = noiseGenerator.generatorSettings().value();
        return switch (profile.category(x & 15, z & 15, y)) {
            case ColumnNoiseProfile.AIR -> Blocks.AIR.defaultBlockState();
            case ColumnNoiseProfile.WATER -> settings.defaultFluid();
            case ColumnNoiseProfile.LAVA -> Blocks.LAVA.defaultBlockState();
            default -> settings.defaultBlock();
        };
    }

    @Nullable
    private ColumnMetadata profileColumn(long columnKey) {
        ChunkPos target = this.chunk.getPos();
        if (Math.abs(ChunkPos.getX(columnKey) - target.x) > 1 || Math.abs(ChunkPos.getZ(columnKey) - target.z) > 1) {
            // Outside the feature region's 3x3 columns: read as air, the same in every execution
            // mode (a worker cannot load or sample arbitrary columns).
            return null;
        }
        ColumnMetadata prefetched = this.prefetchedProfiles.get(columnKey);
        if (prefetched != null) {
            return prefetched;
        }
        ColumnMetadata own = this.column.metadata();
        if (own != null && own.columnKey() == columnKey) {
            return own;
        }
        SectionRuntime runtime = SectionRuntime.get(this.level);
        if (runtime != null && !SectionWorldgenEntry.isTestFixture(this.level)) {
            try {
                return runtime.getColumnMetadata(columnKey);
            } catch (ColumnMetadataUnavailableException ignored) {
                // Not initialized by the column lifecycle; compute it below.
            }
        }
        java.util.Map<Long, ColumnMetadata> cache = PROFILE_COLUMNS.computeIfAbsent(this.randomState, state ->
                new java.util.LinkedHashMap<>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(java.util.Map.Entry<Long, ColumnMetadata> eldest) {
                        return this.size() > PROFILE_COLUMN_CAPACITY;
                    }
                });
        synchronized (cache) {
            ColumnMetadata cached = cache.get(columnKey);
            if (cached != null) {
                return cached;
            }
        }
        ColumnMetadata generated = ColumnMetadata.generateSurfaceOnly(
                this.level,
                new ChunkPos(ChunkPos.getX(columnKey), ChunkPos.getZ(columnKey)),
                this.generator,
                this.randomState);
        synchronized (cache) {
            cache.put(columnKey, generated);
        }
        return generated;
    }

    private final java.util.Map<Long, ColumnMetadata> prefetchedProfiles = new java.util.concurrent.ConcurrentHashMap<>();
    private boolean deferFeatureCommit;
    private boolean featureCommitPending;

    /**
     * Server thread, before FEATURES placement moves to a worker: resolves everything placement
     * would otherwise fetch from the live level (structure index, the 3x3 columns' NOISE
     * profiles) and switches the commit of routed writes to {@link #commitFeatures()}.
     *
     * @return false when FEATURES must stay on the server thread (structures not resolved yet,
     *         non-noise generator)
     */
    public boolean prepareFeatureWorker() {
        if (this.generatorKind() != VanillaSectionGeneratorKind.NOISE || !this.hasNoiseCoverage()) {
            return false;
        }
        if (!this.placementStructureIndex().resolutionComplete()) {
            return false;
        }
        ChunkPos target = this.chunk.getPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long key = ChunkPos.asLong(target.x + dx, target.z + dz);
                ColumnMetadata metadata = this.profileColumn(key);
                if (metadata != null) {
                    this.prefetchedProfiles.put(key, metadata);
                }
            }
        }
        this.deferFeatureCommit = true;
        return true;
    }

    public boolean deferFeatureCommit() {
        return this.deferFeatureCommit;
    }

    public boolean featureCommitPending() {
        return this.featureCommitPending;
    }

    void markFeatureCommitPending() {
        this.featureCommitPending = true;
    }

    /**
     * Server thread: publishes FEATURES' routed writes, applies writes routed in from neighbours
     * and marks the section complete in the write bus. No-op unless a worker placement left a
     * commit pending.
     */
    public void commitFeatures() {
        if (!this.featureCommitPending) {
            return;
        }
        this.featureCommitPending = false;
        VanillaSectionFeatureRegion region = this.featureRegion();
        region.commitPlacement();
        region.applyRoutedWrites();
        this.deferredWriteBus.markCompleted(
                net.minecraft.core.SectionPos.of(this.chunk.getPos(), this.sectionY), this.targetSection.hasOnlyAir());
    }

    /**
     * The section completed before and came out as only air (see {@link SectionMarks}): NOISE, SURFACE, CARVERS and
     * FEATURES have nothing to add to it, and neither need its neighbours at CARVERS for its sake.
     */
    public boolean knownEmpty() {
        return this.generatorKind() != VanillaSectionGeneratorKind.DEBUG
                && this.generatorKind() != VanillaSectionGeneratorKind.UNSUPPORTED
                && this.deferredWriteBus.isKnownEmpty(this.sectionPos);
    }

    /** Provenance of this session's FEATURES run, or null when FEATURES did not run. */
    @Nullable
    public WriteProvenance featureProvenance() {
        return this.featureRegion == null ? null : this.featureRegion.provenance();
    }

    public VanillaSectionFeatureRegion featureRegion() {
        if (this.featureRegion == null) {
            // Section-local writes: the FEATURES write radius of the pyramid, never the column.
            int verticalRadius = VanillaSectionGenerationPipeline.FEATURE_WRITE_RADIUS.vertical();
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
            if (column != null && !SectionWorldgenEntry.isTestFixture(level)) {
                return column.cache();
            }
            if (column != null && generator == level.getChunkSource().getGenerator()) {
                return column.cache();
            }
        }

        if (SectionWorldgenEntry.isTestFixture(level)) {
            // GameTest constructs explicit noise generators for feature fixtures. Those sessions
            // use test metadata derived from the same generator; the production path above reads
            // only persisted column metadata and never creates it in a section stage.
            // Noise generators get production metadata (with the exact NOISE blocks section NOISE
            // decodes); neighbours stay surface-only.
            ColumnMetadata target = generator instanceof NoiseBasedChunkGenerator
                    ? ColumnMetadata.generate(level, chunk.getPos(), generator, randomState, level.structureManager())
                    : ColumnMetadata.generateSurfaceOnly(level, chunk.getPos(), generator, randomState);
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
    // Whether the target section's biomes are the biome source's (filled at NOISE, or a section
    // from NOISE or later): only then biomeAtQuart reads them instead of sampling.
    private boolean targetBiomesFilled;

    boolean targetBiomesFilled() {
        return this.targetBiomesFilled;
    }

    public void fillTargetSectionBiomes() {
        this.targetBiomesFilled = true;
        int chunkX = SectionPos.x(this.sectionPos);
        int chunkZ = SectionPos.z(this.sectionPos);
        int quartX = chunkX * 4;
        int quartY = this.sectionY * 4;
        int quartZ = chunkZ * 4;
        net.minecraft.world.level.biome.BiomeSource biomeSource = this.generator.getBiomeSource();
        net.minecraft.world.level.biome.Climate.Sampler sampler = this.randomState.sampler();
        if (biomeSource instanceof net.minecraft.world.level.biome.MultiNoiseBiomeSource multiNoise) {
            ColumnClimate2DCache cache = ColumnClimate2DCache.of(this.column, chunkX, chunkZ, sampler);
            if (cache != null) {
                ColumnClimate2DCache.MutableContext ctx = new ColumnClimate2DCache.MutableContext();
                this.targetSection.fillBiomesFromNoise(
                        (qx, qy, qz, s) -> cache.getNoiseBiome(multiNoise, qx, qy, qz, s, ctx),
                        sampler,
                        quartX,
                        quartY,
                        quartZ);
                return;
            }
        }
        this.targetSection.fillBiomesFromNoise(
                biomeSource,
                sampler,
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
            PreliminarySurfaceLevels.install(this.noiseChunk, this.randomState, noiseGenerator(), this.level);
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
        List<Long> columns = new ArrayList<>();
        index.waitingColumns().forEach(column -> columns.add(column.toLong()));
        index.missingStartColumns().forEach(column -> columns.add(column.toLong()));
        this.deferralMissingSections = List.of();
        this.deferralMissingColumns = List.copyOf(columns);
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
        List<Long> sections = new ArrayList<>();
        exception.missingBlocks().forEach(block -> sections.add(SectionPos.asLong(block)));
        exception.missingSections().forEach(section -> sections.add(section.asLong()));
        List<Long> columns = new ArrayList<>();
        exception.missingColumns().forEach(column -> columns.add(column.toLong()));
        this.deferralMissingSections = List.copyOf(sections);
        this.deferralMissingColumns = List.copyOf(columns);
    }

    public int stageTargetWrites() {
        return this.targetWriteCount() - this.stageStartTargetWrites;
    }

    /** {@code biomesFilled}: the section comes from NOISE or later, so its biomes are the source's. */
    public void replaceTargetSection(LevelChunkSection section, boolean biomesFilled) {
        this.targetSection = Objects.requireNonNull(section, "section");
        this.targetBiomesFilled = biomesFilled;
        if (this.reader != null) {
            throw new IllegalStateException("Cannot replace the target section after the column reader is created");
        }
        if (this.targetChunk != null) {
            throw new IllegalStateException("Cannot replace the target section after the facade is created");
        }
    }

    public void installIntoTargetChunk() {
        if (this.sectionY < this.chunk.getMinSection() || this.sectionY >= this.chunk.getMaxSection()) {
            throw new IllegalStateException("Target section " + this.sectionY + " is outside the column");
        }
        com.maxy.section.ColumnSections.install(this.chunk, this.sectionY, this.targetSection);
    }

    private static Aquifer.FluidPicker globalFluidPicker(NoiseGeneratorSettings settings) {
        Aquifer.FluidPicker tiered = com.maxy.world.MaxYWorldTypes.fluidPicker(settings);
        if (tiered != null) {
            return tiered;
        }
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
