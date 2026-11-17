package com.maxy.section;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import javax.annotation.Nullable;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.network.SectionNetwork;
import com.maxy.section.generation.ColumnMetadata;
import com.maxy.section.generation.ColumnMetadataStorage;
import com.maxy.section.generation.ColumnMetadataStore;
import com.maxy.section.generation.ColumnMetadataUnavailableException;
import com.maxy.section.generation.SectionGenerationDriver;
import com.maxy.section.generation.SectionGenerationExecutor;
import com.maxy.section.generation.SectionGenerationPinListener;
import com.maxy.section.generation.SectionGenerationRun;
import com.maxy.section.generation.SectionGenerationScheduler;
import com.maxy.section.generation.SectionWorldgenEntry;
import com.maxy.section.generation.VanillaColumnGenerationContext;
import com.maxy.section.generation.VanillaSectionGenerationAdapter;
import com.maxy.section.generation.VanillaSectionDeferredWriteBus;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGeneratedWindow;
import com.maxy.section.contract.LoadedSectionSet;
import com.maxy.section.generation.VanillaSectionGenerationPipeline;
import com.maxy.section.generation.VanillaSectionGenerationSession;
import com.maxy.section.generation.VanillaSectionStructureIndex;
import com.maxy.section.store.ColumnStore;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionStore;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.storage.LevelResource;

public final class SectionRuntime {
    private static final Reference2ObjectOpenHashMap<ServerLevel, SectionRuntime> RUNTIMES =
            new Reference2ObjectOpenHashMap<>();
    private static final int VIEW_TICKET_LEVEL = SectionLevel.byStatus(FullSectionStatus.ENTITY_TICKING);
    private static final int PLAYER_VIEW_TICKET_LEVEL = SectionLevel.byStatus(FullSectionStatus.FULL);
    private static final int MAX_ENTITY_EXTRACTION_CHUNKS_PER_TICK = 8;
    private static final int GENERATION_SCHEDULER_WORK_PER_TICK = 16;
    private static final long FORCED_VIEW_UUID_NAMESPACE = 0x4D41585900000000L;
    private static final ThreadLocal<Integer> BLOCK_ENTITY_MATERIALIZE_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Set<Long>> SECTION_MATERIALIZE_GUARD = ThreadLocal.withInitial(HashSet::new);
    private static final ThreadLocal<ColumnCaptureBatch> COLUMN_CAPTURE = new ThreadLocal<>();

    private final ServerLevel level;
    private final SectionLightLifecycle lightLifecycle;
    private SectionDistanceManager distanceManager;
    private SectionMap sectionMap;
    private final SectionStore store;
    private final Map<UUID, SectionTrackingView> views;
    private final Map<UUID, SectionTrackingView> simulationViews;
    private final Map<UUID, SectionTrackingView> blockSimulationViews;
    private final Map<UUID, Integer> viewLevels;
    private final Map<Long, UUID> forcedViewIds;
    private final Map<Long, Set<UUID>> playerViewsBySection;
    private final Map<Long, Set<UUID>> simulationViewsBySection;
    private final Map<Long, Set<UUID>> blockSimulationViewsBySection;
    private final Map<Long, Set<UUID>> forcedViewsBySection;
    private final Long2ObjectOpenHashMap<ColumnStore> columns;
    private final Long2ObjectOpenHashMap<ColumnSectionIndex> columnSections;
    private final Long2ObjectOpenHashMap<LongOpenHashSet> blockEntitiesBySection;
    private final Long2ObjectOpenHashMap<VanillaColumnGenerationContext> generationColumns;
    private final Long2ObjectOpenHashMap<VanillaSectionStructureIndex.ColumnStructureData> structureColumns;
    private final ColumnMetadataStore columnMetadata;
    private final VanillaSectionDeferredWriteBus deferredWriteBus;
    private final VanillaSectionGeneratedWindow generatedSections;
    private final GeneratedSectionLifecycle generatedSectionLifecycle;
    private final LongOpenHashSet generatedFeatureSections;
    private final Long2ObjectOpenHashMap<LongOpenHashSet> generatedFeatureSectionsByChunk;
    private final Long2ObjectOpenHashMap<LongOpenHashSet> pendingRebuildsByChunk;
    private final SectionGenerationPinListener generationPins;
    private final SectionGenerationDriver generationDriver;
    private final Long2IntOpenHashMap generationColumnPins;
    private final Long2IntOpenHashMap skyLightRetryAtTick;
    private final Long2ObjectOpenHashMap<CompletableFuture<SectionGenerationScheduler.RequestResult>>
            pendingGeneratedAccess;
    private final ArrayDeque<Long> completedGeneratedAccess;
    private final Object generatedAccessLock = new Object();
    private long generationAccessRequests;
    private long generationActiveViewRequests;
    private long generationDeduplicatedRequests;
    private final Map<Long, Integer> activeCounts;
    private final Long2ObjectOpenHashMap<LinkedHashSet<Long>> activeByChunk;
    private final Long2ObjectOpenHashMap<LinkedHashSet<Long>> blockTickingByChunk;
    private final Set<Long> chunksNeedingReextraction;
    private final Set<Long> chunksNeedingEntityExtraction;
    private final LinkedHashSet<Long> pendingSkyLightChunks;
    private final Map<Long, Visibility> pendingVisibilityChanges;
    private final Map<UUID, Entity> pendingEntityActivations;
    private final Long2ObjectOpenHashMap<LongOpenHashSet> pendingNetworkSections;
    private final LongSet pendingNetworkFullChunks;
    private final LongSet accessTouchedThisTick = new LongOpenHashSet();
    private final ThreadLocal<int[]> randomTickSectionYs = ThreadLocal.withInitial(() -> new int[0]);
    private long tickCount;
    private long sectionTickOrder;
    private long lastTickNanos;
    private long randomTickCalls;
    private long randomTickSections;

    public enum SectionAccessStatus {
        READY,
        STRICT_VIEW_REJECTED,
        GENERATION_REQUESTED,
        LIGHT_PENDING,
        NO_COLUMN,
        MATERIALIZE_FAILED
    }

    public enum GenerationTrigger {
        ACCESS,
        ACTIVE_VIEW
    }

    public record GenerationTriggerCounts(
            long accessRequests,
            long activeViewRequests,
            long deduplicatedRequests) {
    }

    public record SectionAccessResult(
            SectionAccessStatus status,
            @Nullable SectionHolder holder,
            @Nullable SectionData data,
            @Nullable LevelChunkSection section) {
        public boolean isReady() {
            return this.status == SectionAccessStatus.READY;
        }
    }

    private record SectionSaveResult(int saved, LongSet failed) {
    }

    private record LateWriteTarget(
            LevelChunkSection section,
            @Nullable SectionData data,
            @Nullable LevelChunk chunk,
            boolean exposed) {
    }

    private record ColumnCaptureBatch(
            Map<Long, SectionTicks.CapturedTicks> ticks,
            Map<Long, Map<BlockPos, CompoundTag>> blockEntities) {
        private boolean contains(long pos) {
            return this.ticks.containsKey(pos);
        }
    }

    private SectionRuntime(ServerLevel level) {
        VanillaSectionGenerationAdapter.requireSupported(level.getChunkSource().getGenerator());
        this.level = level;
        this.lightLifecycle = new VanillaSectionLightAdapter(level);
        this.sectionMap = new SectionMap();
        this.distanceManager = new SectionDistanceManager(this.sectionMap);
        this.store = new SectionStore(createStorage(level));
        this.columnMetadata = new ColumnMetadataStore(createColumnMetadataStorage(level));
        this.views = new HashMap<>();
        this.simulationViews = new HashMap<>();
        this.blockSimulationViews = new HashMap<>();
        this.viewLevels = new HashMap<>();
        this.forcedViewIds = new HashMap<>();
        this.playerViewsBySection = new HashMap<>();
        this.simulationViewsBySection = new HashMap<>();
        this.blockSimulationViewsBySection = new HashMap<>();
        this.forcedViewsBySection = new HashMap<>();
        this.columns = new Long2ObjectOpenHashMap<>();
        this.columnSections = new Long2ObjectOpenHashMap<>();
        this.blockEntitiesBySection = new Long2ObjectOpenHashMap<>();
        this.generationColumns = new Long2ObjectOpenHashMap<>();
        this.structureColumns = new Long2ObjectOpenHashMap<>();
        this.deferredWriteBus = new VanillaSectionDeferredWriteBus();
        this.generatedSections = new VanillaSectionGeneratedWindow();
        this.generatedSectionLifecycle = new GeneratedSectionLifecycle();
        this.generatedFeatureSections = new LongOpenHashSet();
        this.generatedFeatureSectionsByChunk = new Long2ObjectOpenHashMap<>();
        this.pendingRebuildsByChunk = new Long2ObjectOpenHashMap<>();
        this.generationColumnPins = new Long2IntOpenHashMap();
        this.skyLightRetryAtTick = new Long2IntOpenHashMap();
        this.pendingGeneratedAccess = new Long2ObjectOpenHashMap<>();
        this.completedGeneratedAccess = new ArrayDeque<>();
        this.generationPins = new RuntimeGenerationPins();
        this.generationDriver = new SectionGenerationDriver(
                this.level,
                VanillaSectionGenerationPipeline.pyramid(),
                this::runScheduledGenerationStage,
                this.generationPins);
        this.deferredWriteBus.setLateWriteListener(this::onLateWritePublished);
        this.activeCounts = new HashMap<>();
        this.activeByChunk = new Long2ObjectOpenHashMap<>();
        this.blockTickingByChunk = new Long2ObjectOpenHashMap<>();
        this.chunksNeedingReextraction = new HashSet<>();
        this.chunksNeedingEntityExtraction = new HashSet<>();
        this.pendingSkyLightChunks = new LinkedHashSet<>();
        this.pendingVisibilityChanges = new HashMap<>();
        this.pendingEntityActivations = new HashMap<>();
        this.pendingNetworkSections = new Long2ObjectOpenHashMap<>();
        this.pendingNetworkFullChunks = new LongOpenHashSet();
    }

    @Nullable
    private static SectionStorage createStorage(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (server == null || level.registryAccess() == null) {
            MaxYMod.LOGGER.warn(
                    "MaxY section storage is unavailable for dimension {}; section persistence is disabled",
                    level.dimension().location());
            return null;
        }

        try {
            Path worldRoot = server.getWorldPath(LevelResource.ROOT);
            SectionStorage storage = new SectionStorage(worldRoot, level.dimension(), level.registryAccess());
            MaxYMod.LOGGER.info(
                    "MaxY section storage attached for dimension {} at {}",
                    level.dimension().location(),
                    storage.getDimensionRoot());
            return storage;
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn(
                    "Failed to attach MaxY section storage for dimension {}; section persistence is disabled",
                    level.dimension().location(),
                    exception);
            return null;
        }
    }

    @Nullable
    private static ColumnMetadataStorage createColumnMetadataStorage(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (server == null || level.registryAccess() == null) {
            return null;
        }

        try {
            Path worldRoot = server.getWorldPath(LevelResource.ROOT);
            ColumnMetadataStorage storage = new ColumnMetadataStorage(
                    worldRoot,
                    level.dimension(),
                    level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME));
            MaxYMod.LOGGER.info(
                    "MaxY column metadata storage attached for dimension {} at {}",
                    level.dimension().location(),
                    storage.getDimensionRoot());
            return storage;
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn(
                    "Failed to attach MaxY column metadata storage for dimension {}",
                    level.dimension().location(),
                    exception);
            return null;
        }
    }

    public static SectionRuntime get(ServerLevel level) {
        return RUNTIMES.get(level);
    }

    public static Collection<SectionRuntime> all() {
        return List.copyOf(RUNTIMES.values());
    }

    public static void onServerStarted(MinecraftServer server) {
        for (ServerLevel level : server.getAllLevels()) {
            onLevelLoad(level);
            MaxYMod.LOGGER.info(
                    "MaxY dimension {} minBuildHeight={} height={}",
                    level.dimension().location(),
                    level.getMinBuildHeight(),
                    level.getHeight());
        }
    }

    public static void onLevelLoad(ServerLevel level) {
        RUNTIMES.computeIfAbsent(level, key -> new SectionRuntime(level));
    }

    public static void onLevelUnload(ServerLevel level) {
        SectionRuntime runtime = RUNTIMES.remove(level);
        if (runtime != null) {
            runtime.close();
        }
    }

    public static void onServerStopping() {
        List<SectionRuntime> runtimes = List.copyOf(RUNTIMES.values());
        RUNTIMES.clear();
        for (SectionRuntime runtime : runtimes) {
            runtime.close();
        }
    }

    public static boolean tryBeginBlockEntityMaterialization() {
        if (BLOCK_ENTITY_MATERIALIZE_DEPTH.get() > 0) {
            return false;
        }

        BLOCK_ENTITY_MATERIALIZE_DEPTH.set(1);
        return true;
    }

    public static void endBlockEntityMaterialization() {
        BLOCK_ENTITY_MATERIALIZE_DEPTH.remove();
    }

    public ServerLevel getLevel() {
        return this.level;
    }

    public SectionStore getStore() {
        return this.store;
    }

    @Nullable
    public SectionStorage getStorage() {
        return this.store.getStorage();
    }

    @Nullable
    public ColumnStore getColumnStore(long chunkKey) {
        return this.columns.get(chunkKey);
    }

    /**
     * Column-level structure data for a neighbour referenced by STRUCTURE_REFERENCES. Vanilla
     * generates structure starts for referenced columns before a chunk can resolve its references;
     * P3's section view does not necessarily include those columns. Load only the structure stages
     * of the referenced column (never noise/blocks), and cache the immutable data for the section
     * pipeline. This is column data preparation, not section-stage block creation.
     */
    @Nullable
    public VanillaSectionStructureIndex.ColumnStructureData getColumnStructureData(ChunkPos pos) {
        long chunkKey = pos.toLong();
        ColumnStore loaded = this.columns.get(chunkKey);
        if (loaded != null) {
            return VanillaSectionStructureIndex.ColumnStructureData.from(loaded.getChunk());
        }

        VanillaSectionStructureIndex.ColumnStructureData cached = this.structureColumns.get(chunkKey);
        if (cached != null) {
            return cached;
        }

        try {
            this.initializeColumnMetadata(chunkKey);
            ChunkAccess chunk = this.level
                    .getChunkSource()
                    .getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_REFERENCES, true);
            if (chunk == null) {
                return null;
            }

            VanillaSectionStructureIndex.ColumnStructureData data =
                    VanillaSectionStructureIndex.ColumnStructureData.from(chunk);
            this.structureColumns.put(chunkKey, data);
            return data;
        } catch (RuntimeException exception) {
            // The caller keeps the section deferred and retries after the column becomes
            // available; do not synthesize empty structure data.
            MaxYMod.LOGGER.debug(
                    "Failed to prepare structure column data for {}",
                    pos,
                    exception);
            return null;
        }
    }

    @Nullable
    public ColumnMetadata peekColumnMetadata(long chunkKey) {
        return this.columnMetadata.get(chunkKey);
    }

    /**
     * Creates the 2D column metadata at the column-generation boundary and persists it. This is
     * the only place allowed to produce a missing metadata snapshot; section stages only read it.
     */
    public ColumnMetadata initializeColumnMetadata(long chunkKey) {
        ColumnMetadata existing = this.columnMetadata.get(chunkKey);
        if (existing != null) {
            return existing;
        }

        ColumnMetadata loaded = this.columnMetadata.load(chunkKey);
        if (loaded != null) {
            return loaded;
        }

        ChunkPos columnPos = new ChunkPos(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey));
        ColumnMetadata generated = ColumnMetadata.generate(this.level, columnPos);
        if (!this.columnMetadata.save(generated)) {
            throw new ColumnMetadataUnavailableException(
                    chunkKey, "failed to persist column metadata during column initialization");
        }
        return generated;
    }

    private ColumnMetadata initializeColumnMetadataForTest(long chunkKey) {
        ColumnMetadata existing = this.columnMetadata.get(chunkKey);
        if (existing != null) {
            return existing;
        }
        ChunkPos columnPos = new ChunkPos(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey));
        ColumnMetadata generated = ColumnMetadata.generateSurfaceOnly(this.level, columnPos);
        this.columnMetadata.put(generated);
        return generated;
    }

    public static void ensureColumnMetadataForGeneration(ServerLevel level, ChunkPos columnPos) {
        SectionRuntime runtime = RUNTIMES.get(level);
        if (runtime == null) {
            throw new ColumnMetadataUnavailableException(
                    columnPos.toLong(), "no MaxY runtime is registered for the level");
        }
        runtime.initializeColumnMetadata(columnPos.toLong());
    }

    public ColumnMetadata getColumnMetadata(long chunkKey) {
        ColumnMetadata existing = this.columnMetadata.get(chunkKey);
        if (existing != null) {
            return existing;
        }

        ColumnMetadata loaded = this.columnMetadata.load(chunkKey);
        if (loaded != null) {
            return loaded;
        }

        throw new ColumnMetadataUnavailableException(
                chunkKey, "column metadata was not initialized by the column lifecycle");
    }

    @Nullable
    public VanillaColumnGenerationContext getGenerationColumn(long chunkKey) {
        VanillaColumnGenerationContext existing = this.generationColumns.get(chunkKey);
        if (existing != null) {
            return existing;
        }

        ColumnMetadata metadata = this.columnMetadata.get(chunkKey);
        if (metadata == null) {
            metadata = this.columnMetadata.load(chunkKey);
        }
        if (metadata == null) {
            return null;
        }

        ColumnStore column = this.columns.get(chunkKey);
        VanillaColumnGenerationContext created = column == null
                ? new VanillaColumnGenerationContext(chunkKey, metadata, this::getColumnMetadata)
                : new VanillaColumnGenerationContext(column, metadata, this::getColumnMetadata);
        this.generationColumns.put(chunkKey, created);
        return created;
    }

    public VanillaSectionDeferredWriteBus deferredWriteBus() {
        return this.deferredWriteBus;
    }

    public VanillaSectionGeneratedWindow generatedSectionWindow() {
        return this.generatedSections;
    }

    public boolean publishGeneratedSection(
            SectionPos sectionPos,
            LevelChunkSection section,
            SectionStatus status) {
        LevelChunkSection previousFeatures = this.generatedSections.getSection(
                sectionPos,
                SectionStatus.FEATURES);
        boolean published = this.generatedSections.publish(sectionPos, section, status);
        if (published && status.isOrAfter(SectionStatus.FEATURES)) {
            long pos = sectionPos.asLong();
            if (previousFeatures != null && previousFeatures == section) {
                this.generatedSectionLifecycle.begin(pos);
            } else {
                this.generatedSectionLifecycle.restart(pos);
                this.demoteGeneratedSectionExposure(pos);
            }
            this.markGeneratedFeatureSection(pos);
            ColumnSectionIndex index = this.columnSections.get(SectionPosKey.chunkKey(pos));
            if (index != null) {
                index.add(pos);
            }
            this.applyPendingLateWrites(pos);
            this.deferredWriteBus.endRebuild(sectionPos);
            if (this.consumePendingRebuild(pos)) {
                this.materializeSection(pos);
            }
        }
        return published;
    }

    private boolean consumePendingRebuild(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        LongOpenHashSet pending = this.pendingRebuildsByChunk.get(chunkKey);
        if (pending == null) {
            return false;
        }
        boolean removed = pending.remove(pos);
        if (pending.isEmpty()) {
            this.pendingRebuildsByChunk.remove(chunkKey);
        }
        return removed;
    }

    @Nullable
    public LevelChunkSection getGeneratedSection(SectionPos sectionPos, SectionStatus requiredStatus) {
        return this.generatedSections.getSection(sectionPos, requiredStatus);
    }

    public boolean hasGeneratedSection(SectionPos sectionPos, SectionStatus requiredStatus) {
        return this.generatedSections.containsAtLeast(sectionPos, requiredStatus);
    }

    /**
     * Returns the authoritative stored section, if the store holds one. This is intentionally
     * separate from generated-window content: a loaded column can have dematerialized sections
     * whose final state lives only in {@link SectionStore}.
     */
    @Nullable
    public LevelChunkSection getStoredSection(long sectionPos) {
        return storedSection(this.store.get(sectionPos));
    }

    public boolean hasStoredSection(long sectionPos, SectionStatus requiredStatus) {
        SectionData data = this.store.get(sectionPos);
        return data != null
                && data.getStatus().isOrAfter(requiredStatus)
                && storedSection(data) != null;
    }

    public boolean retainGeneratedSection(SectionPos sectionPos) {
        return this.generatedSections.retain(sectionPos);
    }

    public boolean releaseGeneratedSection(SectionPos sectionPos) {
        return this.generatedSections.release(sectionPos);
    }

    public int discardGeneratedSections(ChunkPos chunkPos) {
        return this.generatedSections.discardColumn(chunkPos);
    }

    private void discardGeneratedSection(long sectionPos) {
        this.deferredWriteBus.endRebuild(SectionPos.of(sectionPos));
        this.generatedSections.discard(SectionPos.of(sectionPos));
        this.generatedSectionLifecycle.remove(sectionPos);
        this.generatedFeatureSections.remove(sectionPos);
        long chunkKey = SectionPosKey.chunkKey(sectionPos);
        LongOpenHashSet positions = this.generatedFeatureSectionsByChunk.get(chunkKey);
        if (positions != null) {
            positions.remove(sectionPos);
            if (positions.isEmpty()) {
                this.generatedFeatureSectionsByChunk.remove(chunkKey);
            }
        }
        ColumnSectionIndex index = this.columnSections.get(chunkKey);
        if (index != null) {
            index.remove(sectionPos);
        }
    }

    /**
     * Whether this section has already been produced or materialized by P3 FEATURES generation.
     * This record intentionally outlives generated-window eviction, so an evicted generated section
     * is not requested again. Column unload and level close clear the matching records.
     */
    public boolean isGeneratedFeatureSection(long pos) {
        return this.generatedFeatureSections.contains(pos);
    }

    public int generatedFeatureSectionCount() {
        return this.generatedFeatureSections.size();
    }

    public VanillaSectionGeneratedWindow.Metrics generatedSectionMetrics() {
        return this.generatedSections.metrics();
    }

    public GeneratedSectionLifecycle generatedSectionLifecycle() {
        return this.generatedSectionLifecycle;
    }

    @Nullable
    public GeneratedSectionLifecycle.Stage generatedSectionStage(long pos) {
        return this.generatedSectionLifecycle.stage(pos);
    }

    public List<GeneratedSectionLifecycle.Stage> generatedSectionLifecycleTrace(long pos) {
        return this.generatedSectionLifecycle.trace(pos);
    }

    public boolean isGeneratedSectionFull(long pos) {
        return this.generatedSectionLifecycle.isFull(pos);
    }

    public GeneratedSectionLifecycle.Metrics generatedSectionLifecycleMetrics() {
        return this.generatedSectionLifecycle.metrics();
    }

    public int generatedSectionFullCount() {
        return this.generatedSectionLifecycle.metrics().fullSections();
    }

    public int generatedSectionLightWaitCount() {
        return this.generatedSectionLifecycle.metrics().lightWaitingSections();
    }

    /**
     * The per-level generation scheduler. It is connected to the production section runner and
     * publishes generated CARVERS/FEATURES sections into the exposure window; FULL and
     * generated-only network delivery remain later P3.4 work.
     */
    public SectionGenerationScheduler generationScheduler() {
        return this.generationDriver.scheduler();
    }

    /**
     * Pin listener used by the production scheduler. Exposed so integration tests can drive the
     * real generation runner through an equivalent scheduler while still exercising the runtime's
     * generated-window pins and cancellation cleanup.
     */
    public SectionGenerationPinListener generationPinListener() {
        return this.generationPins;
    }

    public CompletableFuture<SectionGenerationScheduler.RequestResult> requestGeneratedSection(
            long sectionPos,
            SectionStatus targetStatus) {
        return this.generationDriver.request(sectionPos, targetStatus);
    }

    /**
     * Rebuilds one section from scratch for in-game validation.
     *
     * <p>This is intentionally section-scoped: it cancels the section's generation task, drops
     * its generated-window/lifecycle/store state, replaces only that section's live chunk slot
     * with an empty section, and requests a fresh FEATURES run through the normal driver/access
     * path. It does not touch neighbouring sections or force-load a column.</p>
     *
     * @return {@code true} when a fresh generation request was accepted
     */
    public boolean rebuildSection(long sectionPos) {
        if (!this.isSectionYInRange(sectionPos)) {
            return false;
        }

        long chunkKey = SectionPosKey.chunkKey(sectionPos);
        ColumnStore column = this.columns.get(chunkKey);
        this.cancelGeneratedSection(sectionPos);
        this.discardGeneratedSection(sectionPos);

        VanillaColumnGenerationContext generationContext = this.generationColumns.get(chunkKey);
        if (generationContext != null) {
            generationContext.cache().resetFeaturePlan();
        }
        this.deferredWriteBus.discardSection(SectionPos.of(sectionPos));
        this.deferredWriteBus.beginRebuild(SectionPos.of(sectionPos));

        if (column != null) {
            LevelChunk chunk = column.getChunk();
            int index = sectionIndex(chunk, SectionPosKey.y(sectionPos));
            if (index < 0) {
                this.deferredWriteBus.endRebuild(SectionPos.of(sectionPos));
                return false;
            }
            if (this.isSectionMaterialized(sectionPos, column)) {
                this.dematerializeSection(sectionPos);
            }
            if (!this.store.delete(sectionPos)) {
                this.deferredWriteBus.endRebuild(SectionPos.of(sectionPos));
                return false;
            }
            sectionsOf(chunk)[index] = new LevelChunkSection(
                    this.level.registryAccess().registryOrThrow(Registries.BIOME));
            ColumnSectionIndex indexAtColumn = this.columnSections.get(chunkKey);
            if (indexAtColumn != null) {
                indexAtColumn.remove(sectionPos);
                indexAtColumn.add(sectionPos);
            }
            this.pendingRebuildsByChunk
                    .computeIfAbsent(chunkKey, ignored -> new LongOpenHashSet())
                    .add(sectionPos);
        } else {
            if (!this.store.delete(sectionPos)) {
                this.deferredWriteBus.endRebuild(SectionPos.of(sectionPos));
                return false;
            }
        }

        boolean requested = this.requestGeneratedAccess(sectionPos, GenerationTrigger.ACCESS);
        if (!requested) {
            this.deferredWriteBus.endRebuild(SectionPos.of(sectionPos));
            LongOpenHashSet pending = this.pendingRebuildsByChunk.get(chunkKey);
            if (pending != null) {
                pending.remove(sectionPos);
                if (pending.isEmpty()) {
                    this.pendingRebuildsByChunk.remove(chunkKey);
                }
            }
        }
        return requested;
    }

    public boolean hasPendingGeneratedAccess(long sectionPos) {
        synchronized (this.generatedAccessLock) {
            return this.pendingGeneratedAccess.containsKey(sectionPos);
        }
    }

    public int pendingGeneratedAccessCount() {
        synchronized (this.generatedAccessLock) {
            return this.pendingGeneratedAccess.size();
        }
    }

    public GenerationTriggerCounts generationTriggerCounts() {
        synchronized (this.generatedAccessLock) {
            return new GenerationTriggerCounts(
                    this.generationAccessRequests,
                    this.generationActiveViewRequests,
                    this.generationDeduplicatedRequests);
        }
    }

    public int pendingGeneratedAccessCount(long sectionPos) {
        synchronized (this.generatedAccessLock) {
            return this.pendingGeneratedAccess.containsKey(sectionPos) ? 1 : 0;
        }
    }

    public int queuedGeneratedAccessCount() {
        synchronized (this.generatedAccessLock) {
            return this.completedGeneratedAccess.size();
        }
    }

    public boolean cancelGeneratedSection(long sectionPos) {
        boolean cancelled = this.generationDriver.cancel(sectionPos) > 0;
        this.clearPendingGeneratedAccess(sectionPos);
        this.deferredWriteBus.endRebuild(SectionPos.of(sectionPos));
        if (!this.generatedSectionLifecycle.isFull(sectionPos)) {
            this.generatedSectionLifecycle.remove(sectionPos);
        }
        return cancelled;
    }

    public int cancelGeneratedColumn(ChunkPos chunkPos) {
        long chunkKey = chunkPos.toLong();
        int cancelled = this.generationDriver.cancelColumn(chunkKey);
        this.clearGeneratedAccessForColumn(chunkKey);
        this.discardPartialGeneratedSections(chunkPos);
        this.deferredWriteBus.discardColumn(chunkPos);
        return cancelled;
    }

    private void clearPendingGeneratedAccess(long sectionPos) {
        CompletableFuture<SectionGenerationScheduler.RequestResult> future;
        synchronized (this.generatedAccessLock) {
            future = this.pendingGeneratedAccess.remove(sectionPos);
            while (this.completedGeneratedAccess.remove(Long.valueOf(sectionPos))) {
                // Remove every queued exposure for this section, not just the first occurrence.
            }
        }

        if (future != null && !future.isDone()) {
            future.cancel(false);
        }
    }

    private void clearGeneratedAccessForColumn(long chunkKey) {
        List<CompletableFuture<SectionGenerationScheduler.RequestResult>> futures = new ArrayList<>();
        synchronized (this.generatedAccessLock) {
            Iterator<Long2ObjectMap.Entry<CompletableFuture<SectionGenerationScheduler.RequestResult>>>
                    iterator = this.pendingGeneratedAccess.long2ObjectEntrySet().iterator();
            while (iterator.hasNext()) {
                Long2ObjectMap.Entry<CompletableFuture<SectionGenerationScheduler.RequestResult>> entry =
                        iterator.next();
                if (SectionPosKey.chunkKey(entry.getLongKey()) == chunkKey) {
                    futures.add(entry.getValue());
                    iterator.remove();
                }
            }
            this.completedGeneratedAccess.removeIf(
                    pos -> SectionPosKey.chunkKey(pos.longValue()) == chunkKey);
        }

        for (CompletableFuture<SectionGenerationScheduler.RequestResult> future : futures) {
            if (!future.isDone()) {
                future.cancel(false);
            }
        }
    }

    private int discardPartialGeneratedSections(ChunkPos chunkPos) {
        return this.generatedSections.discardColumnBefore(chunkPos, SectionStatus.FEATURES);
    }

    private void discardCancelledGeneratedSection(long sectionPos) {
        SectionPos pos = SectionPos.of(sectionPos);
        SectionStatus status = this.generatedSections.status(pos);
        if (status != null && status.isBefore(SectionStatus.FEATURES)) {
            this.generatedSections.discard(pos);
        }
    }

    public int generationColumnPinCount() {
        int pinned = 0;
        for (int count : this.generationColumnPins.values()) {
            if (count > 0) {
                pinned++;
            }
        }
        return pinned;
    }

    public Set<Long> getLoadedChunkKeys() {
        return Set.copyOf(this.columns.keySet());
    }

    public SectionHolder ensureSection(long pos, FullSectionStatus status) {
        return this.ensureSectionAccess(pos, status).holder();
    }

    public SectionAccessResult ensureSectionAccess(long pos, FullSectionStatus status) {
        Objects.requireNonNull(status, "status");
        if (status == FullSectionStatus.INACCESSIBLE) {
            throw new IllegalArgumentException("ensureSection only supports loadable statuses");
        }

        SectionHolder existing = this.sectionMap.getSection(pos);
        if (!this.level.players().isEmpty() && !this.isWithinAnyView(pos) && !this.isForcedChunk(pos)) {
            return new SectionAccessResult(SectionAccessStatus.STRICT_VIEW_REJECTED, existing, null, null);
        }

        boolean addedAccess = this.distanceManager.addTicket(
                SectionTicketType.ACCESS,
                pos,
                SectionLevel.byStatus(FullSectionStatus.FULL),
                pos);
        this.accessTouchedThisTick.add(pos);
        if (addedAccess && (existing == null
                || existing.getTicketLevel() > SectionLevel.FULL_SECTION_LEVEL)) {
            this.distanceManager.runAllUpdates();
        }

        SectionHolder holder = this.sectionMap.getSection(pos);
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (this.requiresGeneratedAccess(pos, column)
                && this.requestGeneratedAccess(pos, GenerationTrigger.ACCESS)) {
            return new SectionAccessResult(
                    SectionAccessStatus.GENERATION_REQUESTED,
                    holder,
                    null,
                    null);
        }

        if (holder == null) {
            return new SectionAccessResult(SectionAccessStatus.MATERIALIZE_FAILED, null, null, null);
        }

        if (column == null) {
            return new SectionAccessResult(SectionAccessStatus.NO_COLUMN, holder, null, null);
        }

        if (!holder.isDataLevel() || SECTION_MATERIALIZE_GUARD.get().contains(pos)) {
            return new SectionAccessResult(SectionAccessStatus.MATERIALIZE_FAILED, holder, null, null);
        }

        this.materializeSection(pos);
        GeneratedSectionLifecycle.Stage generatedStage = this.generatedSectionLifecycle.stage(pos);
        if (generatedStage != null && generatedStage != GeneratedSectionLifecycle.Stage.FULL) {
            return new SectionAccessResult(
                    SectionAccessStatus.LIGHT_PENDING,
                    holder,
                    this.store.get(pos),
                    this.generatedSections.getSection(SectionPos.of(pos), SectionStatus.FEATURES));
        }

        SectionData data = this.store.get(pos);
        LevelChunkSection section = data != null
                && data.getAccess() instanceof VanillaSectionAccess access
                ? access.getSection()
                : null;
        if (section == null || !this.isSectionMaterialized(pos, column)) {
            if (this.requiresGeneratedAccess(pos, column)
                    && this.requestGeneratedAccess(pos, GenerationTrigger.ACCESS)) {
                return new SectionAccessResult(
                        SectionAccessStatus.GENERATION_REQUESTED,
                        holder,
                        data,
                        null);
            }
            return new SectionAccessResult(SectionAccessStatus.MATERIALIZE_FAILED, holder, data, null);
        }

        return new SectionAccessResult(SectionAccessStatus.READY, holder, data, section);
    }

    private boolean hasGeneratedFeaturesSection(long pos) {
        return this.generatedSections.containsAtLeast(
                SectionPos.of(pos),
                SectionStatus.FEATURES);
    }

    private boolean requiresGeneratedAccess(long pos, @Nullable ColumnStore column) {
        if (this.hasGeneratedFeaturesSection(pos) || this.isGeneratedFeatureSection(pos)) {
            return false;
        }

        return !this.hasUsableChunkSection(pos, column);
    }

    private boolean hasUsableChunkSection(long pos, @Nullable ColumnStore column) {
        if (column == null) {
            return false;
        }

        LevelChunk chunk = column.getChunk();
        int index = sectionIndex(chunk, SectionPosKey.y(pos));
        return index >= 0 && sectionsOf(chunk)[index] != null;
    }

    private boolean requestGeneratedAccess(long pos, GenerationTrigger trigger) {
        Objects.requireNonNull(trigger, "trigger");
        if (!this.isSectionYInRange(pos) || this.isGeneratedFeatureSection(pos)) {
            return false;
        }

        synchronized (this.generatedAccessLock) {
            if (this.pendingGeneratedAccess.containsKey(pos)) {
                this.generationDeduplicatedRequests++;
                return true;
            }

            if (trigger == GenerationTrigger.ACCESS) {
                this.generationAccessRequests++;
            } else {
                this.generationActiveViewRequests++;
            }

            CompletableFuture<SectionGenerationScheduler.RequestResult> future;
            try {
                long columnKey = SectionPosKey.chunkKey(pos);
                if (this.level.getServer() instanceof net.minecraft.gametest.framework.GameTestServer) {
                    this.initializeColumnMetadataForTest(columnKey);
                } else {
                    this.initializeColumnMetadata(columnKey);
                }
                future = this.generationDriver.request(pos, SectionStatus.FEATURES);
            } catch (RuntimeException exception) {
                MaxYMod.LOGGER.warn(
                        "Failed to request generated section access at {}",
                        formatPos(pos),
                        exception);
                return false;
            }

            this.pendingGeneratedAccess.put(pos, future);
            future.whenComplete((result, error) ->
                    this.onGeneratedAccessRequestCompleted(pos, result, error));
            return true;
        }
    }

    private void onGeneratedAccessRequestCompleted(
            long pos,
            @Nullable SectionGenerationScheduler.RequestResult result,
            @Nullable Throwable error) {
        boolean success = error == null
                && result != null
                && result.achievedStatus() != null
                && result.achievedStatus().isOrAfter(SectionStatus.FEATURES);
        synchronized (this.generatedAccessLock) {
            this.pendingGeneratedAccess.remove(pos);
            if (success) {
                this.completedGeneratedAccess.addLast(pos);
            }
        }

        if (error != null && !(error instanceof CancellationException)) {
            MaxYMod.LOGGER.warn(
                    "Generated section access request failed at {}",
                    formatPos(pos),
                    unwrapCompletion(error));
        }
    }

    private static Throwable unwrapCompletion(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private void flushCompletedGeneratedAccess() {
        while (true) {
            long pos;
            synchronized (this.generatedAccessLock) {
                Long queued = this.completedGeneratedAccess.pollFirst();
                if (queued == null) {
                    return;
                }
                pos = queued.longValue();
            }

            SectionPos sectionPos = SectionPos.of(pos);
            if (!this.generatedSections.containsAtLeast(sectionPos, SectionStatus.FEATURES)) {
                continue;
            }

            this.applyPendingLateWrites(pos);
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder == null || !holder.isDataLevel()) {
                continue;
            }

            this.materializeSection(pos);
            this.attachAccess(holder);
        }
    }

    public void touchSectionAccess(long pos) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        if (this.accessTouchedThisTick.contains(pos)) {
            return;
        }

        if (this.isWithinAnyView(pos)) {
            return;
        }

        if (!this.level.players().isEmpty() && !this.isForcedChunk(pos)) {
            return;
        }

        if (!this.isSectionLoaded(pos)
                && !this.distanceManager.hasTicket(pos, SectionTicketType.ACCESS)) {
            return;
        }

        this.accessTouchedThisTick.add(pos);
        SectionHolder holder = this.sectionMap.getSection(pos);
        boolean addedAccess = this.distanceManager.addTicket(
                SectionTicketType.ACCESS,
                pos,
                SectionLevel.byStatus(FullSectionStatus.FULL),
                pos);
        if (addedAccess && (holder == null
                || holder.getTicketLevel() > SectionLevel.FULL_SECTION_LEVEL)) {
            this.distanceManager.runAllUpdates();
        }
    }

    public boolean isSectionLoaded(long pos) {
        SectionHolder holder = this.sectionMap.getSection(pos);
        if (holder == null || !holder.isDataLevel()) {
            return false;
        }

        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        return column != null && this.isSectionMaterialized(pos, column);
    }

    public BitSet snapshotLoadedSections(LevelChunk chunk) {
        ColumnSectionIndex index = this.columnSections.get(chunk.getPos().toLong());
        return index == null ? new BitSet() : index.materializedIndexes(chunk);
    }

    public LoadedSectionSet loadedSectionSet(LevelChunk chunk) {
        ColumnSectionIndex index = this.columnSections.get(chunk.getPos().toLong());
        return index == null ? LoadedSectionSet.empty() : index.materializedSections();
    }

    /**
     * Compact materialized-section view used by the vanilla light initializer. The vanilla method
     * iterates a section array and converts array indexes back to section Y values; both the array
     * and the index mapping must come from the same ordered loaded set.
     */
    public LevelChunkSection[] getLoadedSectionsForLight(LevelChunk chunk) {
        int[] sectionYs = this.getLoadedSectionYsForLight(chunk);
        LevelChunkSection[] sections = new LevelChunkSection[sectionYs.length];
        LevelChunkSection[] source = sectionsOf(chunk);
        for (int i = 0; i < sectionYs.length; i++) {
            int index = sectionIndex(chunk, sectionYs[i]);
            sections[i] = index < 0 ? null : source[index];
        }
        return sections;
    }

    public int[] getLoadedSectionYsForLight(LevelChunk chunk) {
        List<Long> positions = this.materializedPositions(chunk);
        int[] sectionYs = new int[positions.size()];
        for (int i = 0; i < positions.size(); i++) {
            sectionYs[i] = SectionPosKey.y(positions.get(i));
        }
        return sectionYs;
    }

    public int getLoadedSectionCountForLight(LevelChunk chunk) {
        return this.materializedPositions(chunk).size();
    }

    private List<Long> materializedPositions(LevelChunk chunk) {
        ColumnSectionIndex index = this.columnSections.get(chunk.getPos().toLong());
        if (index == null) {
            return List.of();
        }

        List<Long> positions = new ArrayList<>(index.materializedSize());
        index.materializedSections().forEach(positions::add);
        positions.sort(Comparator.comparingInt(SectionPosKey::y));
        return positions;
    }

    @Nullable
    public SectionHolder getSectionHolder(long pos) {
        return this.sectionMap.getSection(pos);
    }

    private boolean isSectionMaterialized(long pos, ColumnStore column) {
        LevelChunk chunk = column.getChunk();
        int index = sectionIndex(chunk, SectionPosKey.y(pos));
        if (index < 0) {
            return false;
        }

        LevelChunkSection section = sectionsOf(chunk)[index];
        SectionData data = this.store.get(pos);
        return data != null
                && data.getAccess() instanceof VanillaSectionAccess access
                && access.getSection() == section;
    }

    public boolean hasSectionHolder(long pos) {
        return this.sectionMap.getSection(pos) != null;
    }

    public void updateView(ServerPlayer player, long centerSectionPos) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        int serverViewDistance = this.level.getServer().getPlayerList().getViewDistance();
        int viewRadius = Mth.clamp(player.requestedViewDistance(), 2, Math.max(2, serverViewDistance));
        int simulationRadius = this.level.getServer().getPlayerList().getSimulationDistance();
        this.updateView(
                player.getUUID(),
                centerSectionPos,
                viewRadius,
                simulationRadius);
    }

    public void updateView(UUID viewId, long centerSectionPos) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        this.updateView(
                viewId,
                centerSectionPos,
                this.level.getServer().getPlayerList().getViewDistance());
    }

    public void updateView(UUID viewId, long centerSectionPos, int horizontalRadius) {
        int radius = Math.max(0, horizontalRadius);
        this.updateView(viewId, centerSectionPos, radius, radius);
    }

    public void updateView(UUID viewId, long centerSectionPos, int viewRadius, int simulationRadius) {
        int sectionsCount = this.level.getSectionsCount();
        int maxVerticalRadius = maxVerticalRadius(sectionsCount);
        int viewRadiusXZ = Math.max(0, viewRadius);
        int viewRadiusY = Math.min(viewRadiusXZ, maxVerticalRadius);
        int simulationRadiusXZ = Math.min(Math.max(0, simulationRadius), viewRadiusXZ);
        int simulationRadiusY = Math.min(Math.max(0, simulationRadius), viewRadiusY);
        int blockRadiusXZ = Math.min(Math.max(0, simulationRadius) + 1, viewRadiusXZ);
        int blockRadiusY = Math.min(Math.max(0, simulationRadius) + 1, viewRadiusY);

        int minSection = this.level.getMinSection();
        int maxSection = this.level.getMaxSection();
        int sectionY = Math.max(minSection, Math.min(maxSection - 1, SectionPosKey.y(centerSectionPos)));
        long clampedCenter = SectionPosKey.asLong(
                SectionPosKey.x(centerSectionPos),
                sectionY,
                SectionPosKey.z(centerSectionPos));

        this.viewLevels.put(viewId, PLAYER_VIEW_TICKET_LEVEL);
        this.updateView(viewId, SectionTrackingView.of(
                clampedCenter,
                viewRadiusXZ,
                viewRadiusY));
        this.updateSimulationView(viewId, SectionTrackingView.of(
                clampedCenter,
                simulationRadiusXZ,
                simulationRadiusY));
        this.updateBlockSimulationView(viewId, SectionTrackingView.of(
                clampedCenter,
                blockRadiusXZ,
                blockRadiusY));
    }

    public static int maxVerticalRadius(int sectionsCount) {
        return SectionVerticalWindow.maxVerticalRadius(sectionsCount);
    }

    private void updateView(UUID viewId, SectionTrackingView newView) {
        SectionTrackingView oldView = this.views.get(viewId);
        if (newView.equals(oldView)) {
            return;
        }

        newView.difference(
                oldView,
                pos -> this.addPlayerView(pos, viewId),
                pos -> this.removePlayerView(pos, viewId));
        this.views.put(viewId, newView);
    }

    private void updateSimulationView(UUID viewId, SectionTrackingView newView) {
        SectionTrackingView oldView = this.simulationViews.get(viewId);
        if (newView.equals(oldView)) {
            return;
        }

        newView.difference(
                oldView,
                pos -> this.addSimulationView(pos, viewId),
                pos -> this.removeSimulationView(pos, viewId));
        this.simulationViews.put(viewId, newView);
    }

    private void updateBlockSimulationView(UUID viewId, SectionTrackingView newView) {
        SectionTrackingView oldView = this.blockSimulationViews.get(viewId);
        if (newView.equals(oldView)) {
            return;
        }

        newView.difference(
                oldView,
                pos -> this.addBlockSimulationView(pos, viewId),
                pos -> this.removeBlockSimulationView(pos, viewId));
        this.blockSimulationViews.put(viewId, newView);
    }

    private void updateForcedView(UUID viewId, SectionTrackingView newView) {
        SectionTrackingView oldView = this.views.get(viewId);
        if (newView.equals(oldView)) {
            return;
        }

        newView.difference(
                oldView,
                pos -> this.addForcedView(pos, viewId),
                pos -> this.removeForcedView(pos, viewId));
        this.views.put(viewId, newView);
    }

    public void removeView(UUID viewId) {
        SectionTrackingView view = this.views.remove(viewId);
        if (view == null) {
            return;
        }

        view.difference(null, pos -> {
            this.removePlayerView(pos, viewId);
            this.removeForcedView(pos, viewId);
        }, pos -> {
        });
        this.removeSimulationViews(viewId);
        this.viewLevels.remove(viewId);
    }

    private void addPlayerView(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }

        Set<UUID> viewIds = this.playerViewsBySection.computeIfAbsent(pos, ignored -> new HashSet<>());
        if (viewIds.add(viewId) && viewIds.size() == 1) {
            this.addViewTicket(
                    SectionTicketType.PLAYER,
                    pos,
                    this.viewLevels.getOrDefault(viewId, VIEW_TICKET_LEVEL));
        }
    }

    private void removePlayerView(long pos, UUID viewId) {
        Set<UUID> viewIds = this.playerViewsBySection.get(pos);
        if (viewIds == null || !viewIds.remove(viewId)) {
            return;
        }

        if (viewIds.isEmpty()) {
            this.playerViewsBySection.remove(pos);
            this.removeViewTicket(
                    SectionTicketType.PLAYER,
                    pos,
                    this.viewLevels.getOrDefault(viewId, VIEW_TICKET_LEVEL));
        }
    }

    private void addSimulationView(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }

        Set<UUID> viewIds = this.simulationViewsBySection.computeIfAbsent(pos, ignored -> new HashSet<>());
        if (viewIds.add(viewId) && viewIds.size() == 1) {
            this.addViewTicket(SectionTicketType.SIMULATION, pos, VIEW_TICKET_LEVEL);
        }
    }

    private void removeSimulationView(long pos, UUID viewId) {
        Set<UUID> viewIds = this.simulationViewsBySection.get(pos);
        if (viewIds == null || !viewIds.remove(viewId)) {
            return;
        }

        if (viewIds.isEmpty()) {
            this.simulationViewsBySection.remove(pos);
            this.removeViewTicket(SectionTicketType.SIMULATION, pos, VIEW_TICKET_LEVEL);
        }
    }

    private void addBlockSimulationView(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }

        Set<UUID> viewIds = this.blockSimulationViewsBySection.computeIfAbsent(pos, ignored -> new HashSet<>());
        if (viewIds.add(viewId) && viewIds.size() == 1) {
            this.addViewTicket(SectionTicketType.BLOCK_SIMULATION, pos, SectionLevel.BLOCK_TICKING_LEVEL);
        }
    }

    private void removeBlockSimulationView(long pos, UUID viewId) {
        Set<UUID> viewIds = this.blockSimulationViewsBySection.get(pos);
        if (viewIds == null || !viewIds.remove(viewId)) {
            return;
        }

        if (viewIds.isEmpty()) {
            this.blockSimulationViewsBySection.remove(pos);
            this.removeViewTicket(
                    SectionTicketType.BLOCK_SIMULATION,
                    pos,
                    SectionLevel.BLOCK_TICKING_LEVEL);
        }
    }

    private void removeSimulationViews(UUID viewId) {
        SectionTrackingView simulationView = this.simulationViews.remove(viewId);
        if (simulationView != null) {
            simulationView.difference(null, pos -> this.removeSimulationView(pos, viewId), pos -> {
            });
        }

        SectionTrackingView blockView = this.blockSimulationViews.remove(viewId);
        if (blockView != null) {
            blockView.difference(null, pos -> this.removeBlockSimulationView(pos, viewId), pos -> {
            });
        }
    }

    private void addForcedView(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }

        Set<UUID> viewIds = this.forcedViewsBySection.computeIfAbsent(pos, ignored -> new HashSet<>());
        if (viewIds.add(viewId) && viewIds.size() == 1) {
            this.addViewTicket(SectionTicketType.FORCED, pos, VIEW_TICKET_LEVEL);
        }
    }

    private boolean isSectionYInRange(long pos) {
        int sectionY = SectionPosKey.y(pos);
        return sectionY >= this.level.getMinSection() && sectionY < this.level.getMaxSection();
    }

    private boolean isWithinAnyView(long pos) {
        return this.playerViewsBySection.containsKey(pos)
                || this.simulationViewsBySection.containsKey(pos)
                || this.blockSimulationViewsBySection.containsKey(pos)
                || this.forcedViewsBySection.containsKey(pos);
    }

    private boolean isForcedChunk(long pos) {
        return this.level.getForcedChunks().contains(
                ChunkPos.asLong(SectionPosKey.x(pos), SectionPosKey.z(pos)));
    }

    public void markSectionDirty(long pos) {
        SectionData data = this.store.get(pos);
        if (data != null) {
            data.markDirty();
        }

        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column != null) {
            this.queueSectionNetwork(column.getChunk(), pos, false);
        }
    }

    private void onLateWritePublished(
            SectionPos sectionPos,
            VanillaSectionDeferredWriteBus.DeferredWrite write) {
        this.applyPendingLateWrites(sectionPos.asLong());
    }

    public int applyPendingLateWrites(long pos) {
        SectionPos sectionPos = SectionPos.of(pos);
        if (this.deferredWriteBus.lateWrites(sectionPos).isEmpty()) {
            return 0;
        }

        LateWriteTarget target = this.lateWriteTarget(pos);
        if (target == null) {
            return 0;
        }

        List<VanillaSectionDeferredWriteBus.DeferredWrite> drained =
                this.deferredWriteBus.drainLate(sectionPos);
        if (drained.isEmpty()) {
            return 0;
        }

        int applied = 0;
        RuntimeException failure = null;
        try {
            for (VanillaSectionDeferredWriteBus.DeferredWrite write : drained) {
                target.section().setBlockState(
                        SectionPos.sectionRelative(write.pos().getX()),
                        SectionPos.sectionRelative(write.pos().getY()),
                        SectionPos.sectionRelative(write.pos().getZ()),
                        write.state());
                applied++;
            }
        } catch (RuntimeException exception) {
            failure = exception;
        } finally {
            this.deferredWriteBus.recordLateApplied(applied);
            if (applied < drained.size()) {
                this.deferredWriteBus.requeueLate(
                        sectionPos,
                        drained.subList(applied, drained.size()));
            }
        }

        if (failure != null) {
            MaxYMod.LOGGER.warn(
                    "Failed to apply {} pending late writes at {}",
                    Integer.valueOf(drained.size() - applied),
                    formatPos(pos),
                    failure);
        }

        if (target.data() != null) {
            target.data().markDirty();
        }

        if (target.exposed() && target.chunk() != null) {
            this.onSkySectionLoaded(target.chunk(), pos);
            this.queueSkyLightFlush(target.chunk());
            this.lightLifecycle.onSectionLoaded(pos, target.chunk(), target.section());
            this.queueSectionNetwork(target.chunk(), pos, false);
        }

        return applied;
    }

    @Nullable
    private LateWriteTarget lateWriteTarget(long pos) {
        SectionPos sectionPos = SectionPos.of(pos);
        LevelChunkSection generated = this.generatedSections.getSection(
                sectionPos,
                SectionStatus.FEATURES);
        SectionData data = this.store.get(pos);
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        LevelChunk chunk = column == null ? null : column.getChunk();
        if (generated != null) {
            boolean exposed = data != null
                    && data.getAccess() instanceof VanillaSectionAccess access
                    && access.getSection() == generated;
            return new LateWriteTarget(generated, data, chunk, exposed);
        }

        if (data == null) {
            return null;
        }

        if (data.getAccess() instanceof VanillaSectionAccess access) {
            return new LateWriteTarget(access.getSection(), data, chunk, true);
        }

        LevelChunkSection stored = data.getSection();
        if (stored != null) {
            return new LateWriteTarget(stored, data, chunk, false);
        }

        return null;
    }

    private void removeForcedView(long pos, UUID viewId) {
        Set<UUID> viewIds = this.forcedViewsBySection.get(pos);
        if (viewIds == null || !viewIds.remove(viewId)) {
            return;
        }

        if (viewIds.isEmpty()) {
            this.forcedViewsBySection.remove(pos);
            this.removeViewTicket(SectionTicketType.FORCED, pos, VIEW_TICKET_LEVEL);
        }
    }

    private void addViewTicket(SectionTicketType<UUID> type, long pos, int level) {
        this.distanceManager.addTicket(type, pos, level, viewTicketKey(type, pos));
    }

    private void removeViewTicket(SectionTicketType<UUID> type, long pos, int level) {
        this.distanceManager.removeTicket(type, pos, level, viewTicketKey(type, pos));
    }

    private static UUID viewTicketKey(SectionTicketType<?> type, long pos) {
        return UUID.nameUUIDFromBytes(
                ("maxy:" + type.name() + ":" + pos).getBytes(StandardCharsets.UTF_8));
    }

    public void tick() {
        if (!Config.p3Enabled()) {
            return;
        }

        long startNanos = System.nanoTime();
        int budgetMs = Config.SECTION_TICK_BUDGET_MS.get();
        long budgetNanos = Math.max(1, budgetMs) * 1_000_000L;

        this.syncForcedViews();

        for (ServerPlayer player : this.level.players()) {
            this.updateView(player, SectionPos.asLong(player.blockPosition()));
        }

        this.distanceManager.purgeExpiredTickets(this.tickCount);
        this.distanceManager.runAllUpdates();
        this.generationDriver.tick(GENERATION_SCHEDULER_WORK_PER_TICK);
        this.flushCompletedGeneratedAccess();
        this.reextractPendingChunks(startNanos, budgetNanos);
        this.extractPendingChunkEntities(System.nanoTime(), budgetNanos);

        Set<Long> changed = this.sectionMap.drainChanged();
        if (!changed.isEmpty()) {
            for (long pos : changed) {
                this.applyChangedLevel(pos);
            }
            this.scheduleUnloads(changed);
        }

        int batchSize = budgetMs;
        int processed;
        do {
            processed = this.sectionMap.processUnloads(batchSize, this::onSectionUnloaded);
        } while (processed > 0
                && this.sectionMap.pendingUnloadCount() > 0
                && System.nanoTime() - startNanos < budgetNanos);

        this.lightLifecycle.tick(budgetMs);
        this.flushPendingSkyLight();
        this.advanceGeneratedSectionLifecycles();
        this.accessTouchedThisTick.clear();
        this.tickCount++;
        this.flushPendingVisibilityChanges();
        this.flushPendingEntityActivations();
        this.flushSectionNetwork();
        this.lastTickNanos = System.nanoTime() - startNanos;
        if (Boolean.getBoolean("maxy.benchmark.instrument")
                && this.tickCount > 0
                && this.tickCount % 100 == 0) {
            MaxYMod.LOGGER.info(
                    "[MaxYBenchmark] sectionQueues tick={} active={} holders={} ticketPositions={} "
                            + "entityExtract={} reextract={} skyPending={} networkPending={} lightWaiting={} "
                            + "schedulerQueued={} schedulerPlanning={} schedulerReady={} schedulerCompletion={} "
                            + "schedulerTasks={} schedulerRunning={} schedulerDeferred={} schedulerDependencies={} "
                            + "schedulerTicks={} schedulerLastWork={} schedulerTotalWork={} "
                            + "schedulerRetries={} schedulerDeferrals={} schedulerCompleted={} schedulerFailed={} "
                            + "schedulerRetryStates={} schedulerDeferralReasons={} "
                            + "pendingAccess={} pendingUnloads={}",
                    this.tickCount,
                    this.activeCounts.size(),
                    this.sectionMap.size(),
                    this.distanceManager.size(),
                    this.chunksNeedingEntityExtraction.size(),
                    this.chunksNeedingReextraction.size(),
                    this.pendingSkyLightChunks.size(),
                    this.pendingSectionNetworkCount(),
                    this.generatedSectionLifecycle.metrics().lightWaitingSections(),
                    this.generationDriver.scheduler().queuedWorkCount(),
                    this.generationDriver.scheduler().planningWorkCount(),
                    this.generationDriver.scheduler().readyWorkCount(),
                    this.generationDriver.scheduler().completionWorkCount(),
                    this.generationDriver.scheduler().taskCount(),
                    this.generationDriver.scheduler().runningTaskCount(),
                    this.generationDriver.scheduler().deferredTaskCount(),
                    this.generationDriver.scheduler().dependencyCount(),
                    this.generationDriver.scheduler().tickCalls(),
                    this.generationDriver.scheduler().lastTickWork(),
                    this.generationDriver.scheduler().totalTickWork(),
                    this.generationDriver.scheduler().retryCount(),
                    this.generationDriver.scheduler().deferralCount(),
                    this.generationDriver.scheduler().completedTaskCount(),
                    this.generationDriver.scheduler().failedTaskCount(),
                    this.generationDriver.scheduler().retrySummary(),
                    this.generationDriver.scheduler().deferralSummary(),
                    this.pendingGeneratedAccessCount(),
                    this.sectionMap.pendingUnloadCount());
        }
    }

    private void applyChangedLevel(long pos) {
        SectionHolder holder = this.sectionMap.getSection(pos);
        if (holder == null) {
            return;
        }

        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        boolean wasActive = this.activeCounts.containsKey(pos);
        int level = holder.getTicketLevel();
        if (level > SectionLevel.FULL_SECTION_LEVEL) {
            if (column != null && this.isSectionMaterialized(pos, column)) {
                this.dematerializeSection(pos);
            }
            holder.setFuture(SectionStatus.FULL, null);
        } else if (column != null) {
            this.materializeSection(pos);
        }

        this.updateActiveCaches(pos, holder, column);
        boolean active = column != null && level <= SectionLevel.ENTITY_TICKING_LEVEL;
        if (wasActive && !active) {
            this.scheduleEntityExtraction(pos);
        }
    }

    private void updateActiveCaches(long pos, SectionHolder holder, @Nullable ColumnStore column) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        boolean active = column != null
                && holder.getTicketLevel() <= SectionLevel.ENTITY_TICKING_LEVEL;
        boolean wasActive = this.activeCounts.containsKey(pos);
        if (active) {
            this.activeCounts.put(pos, 1);
            this.activeByChunk.computeIfAbsent(chunkKey, ignored -> new LinkedHashSet<>()).add(pos);
        } else if (wasActive) {
            this.activeCounts.remove(pos);
            this.removeChunkEntry(this.activeByChunk, chunkKey, pos);
        }

        boolean blockTicking = column != null
                && holder.getTicketLevel() <= SectionLevel.BLOCK_TICKING_LEVEL;
        LinkedHashSet<Long> blockTickingSections = this.blockTickingByChunk.get(chunkKey);
        boolean wasBlockTicking = blockTickingSections != null && blockTickingSections.contains(pos);
        if (blockTicking) {
            this.blockTickingByChunk.computeIfAbsent(chunkKey, ignored -> new LinkedHashSet<>()).add(pos);
        } else if (wasBlockTicking) {
            this.removeChunkEntry(this.blockTickingByChunk, chunkKey, pos);
        }

        if (active != wasActive) {
            this.queueVisibility(pos, active ? Visibility.TICKING : Visibility.HIDDEN);
            if (active && SectionWorldgenEntry.isManaged(this.level)) {
                this.requestGeneratedAccess(pos, GenerationTrigger.ACTIVE_VIEW);
            }
        }
    }

    private void removeChunkEntry(Long2ObjectMap<LinkedHashSet<Long>> entries, long chunkKey, long pos) {
        LinkedHashSet<Long> positions = entries.get(chunkKey);
        if (positions == null) {
            return;
        }

        positions.remove(pos);
        if (positions.isEmpty()) {
            entries.remove(chunkKey);
        }
    }

    private void deactivateColumn(long chunkKey) {
        Set<Long> active = this.activeByChunk.remove(chunkKey);
        if (active != null) {
            for (long pos : active) {
                this.activeCounts.remove(pos);
                this.queueVisibility(pos, Visibility.HIDDEN);
            }
        }

        this.blockTickingByChunk.remove(chunkKey);
    }

    private void scheduleUnloads(Set<Long> changed) {
        for (long pos : changed) {
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder != null && holder.getTicketLevel() > SectionLevel.FULL_SECTION_LEVEL) {
                this.sectionMap.markPendingUnload(pos);
            }
        }
    }

    public void queueVisibility(long sectionPos, Visibility visibility) {
        this.pendingVisibilityChanges.put(sectionPos, visibility);
    }

    public void queueEntityActivation(Entity entity) {
        if (entity != null) {
            this.pendingEntityActivations.put(entity.getUUID(), entity);
        }
    }

    public void flushPendingEntityActivations() {
        if (this.pendingEntityActivations.isEmpty()) {
            return;
        }

        Iterator<Map.Entry<UUID, Entity>> iterator = this.pendingEntityActivations.entrySet().iterator();
        while (iterator.hasNext()) {
            Entity entity = iterator.next().getValue();
            if (entity.isRemoved()) {
                iterator.remove();
                continue;
            }

            if (SectionEntityBridge.areEntitiesLoaded(this.level, SectionPosKey.chunkKey(SectionPos.asLong(entity.blockPosition())))) {
                SectionEntityBridge.ensureEntityActive(this.level, entity);
                iterator.remove();
            }
        }
    }

    public void flushPendingVisibilityChanges() {
        if (this.pendingVisibilityChanges.isEmpty()) {
            return;
        }

        Map<Long, Visibility> pending = new HashMap<>(this.pendingVisibilityChanges);
        this.pendingVisibilityChanges.clear();
        for (Map.Entry<Long, Visibility> entry : pending.entrySet()) {
            SectionEntityBridge.updateVisibility(this.level, entry.getKey(), entry.getValue());
        }
    }

    public boolean hasPendingSectionNetwork(long pos) {
        LongOpenHashSet pending = this.pendingNetworkSections.get(SectionPosKey.chunkKey(pos));
        return pending != null && pending.contains(pos);
    }

    public int pendingSectionNetworkCount() {
        int pending = this.pendingNetworkFullChunks.size();
        for (LongOpenHashSet sections : this.pendingNetworkSections.values()) {
            pending += sections.size();
        }
        return pending;
    }

    private void queueSectionNetwork(LevelChunk chunk, long pos, boolean fullChunk) {
        long chunkKey = chunk.getPos().toLong();
        if (fullChunk) {
            this.pendingNetworkFullChunks.add(chunkKey);
            return;
        }

        this.pendingNetworkSections
                .computeIfAbsent(chunkKey, ignored -> new LongOpenHashSet())
                .add(pos);
    }

    public void flushSectionNetwork() {
        if (this.pendingNetworkSections.isEmpty() && this.pendingNetworkFullChunks.isEmpty()) {
            return;
        }

        Long2ObjectOpenHashMap<LongOpenHashSet> pendingSections = new Long2ObjectOpenHashMap<>(this.pendingNetworkSections);
        LongOpenHashSet pendingFull = new LongOpenHashSet(this.pendingNetworkFullChunks);
        Long2ObjectOpenHashMap<LongOpenHashSet> retrySections = new Long2ObjectOpenHashMap<>();
        LongOpenHashSet retryFull = new LongOpenHashSet();
        this.pendingNetworkSections.clear();
        this.pendingNetworkFullChunks.clear();

        for (Long2ObjectMap.Entry<LongOpenHashSet> entry : pendingSections.long2ObjectEntrySet()) {
            ColumnStore column = this.columns.get(entry.getLongKey());
            if (column == null) {
                continue;
            }

            Set<Long> changed = Set.copyOf(entry.getValue());
            if (!this.isNetworkLightReady(column.getChunk(), changed)) {
                retrySections.put(entry.getLongKey(), new LongOpenHashSet(entry.getValue()));
                if (pendingFull.contains(entry.getLongKey())) {
                    retryFull.add(entry.getLongKey());
                }
                continue;
            }

            SectionNetwork.sendChunk(this.level, column.getChunk(), changed);
        }

        for (LongIterator iterator = pendingFull.longIterator(); iterator.hasNext();) {
            long chunkKey = iterator.nextLong();
            if (pendingSections.containsKey(chunkKey)) {
                continue;
            }

            ColumnStore column = this.columns.get(chunkKey);
            if (column != null) {
                if (!this.isNetworkLightReady(column.getChunk(), Set.of())) {
                    retryFull.add(chunkKey);
                    continue;
                }
                SectionNetwork.sendChunk(this.level, column.getChunk(), null);
            }
        }

        this.pendingNetworkSections.putAll(retrySections);
        this.pendingNetworkFullChunks.addAll(retryFull);
    }

    private boolean isNetworkLightReady(LevelChunk chunk, Set<Long> changedSections) {
        long chunkKey = chunk.getPos().toLong();
        if (this.pendingSkyLightChunks.contains(chunkKey)) {
            return false;
        }

        if (!this.level.dimensionType().hasSkyLight()) {
            return true;
        }

        // A global light-engine backlog must not block unrelated columns indefinitely. Readiness is
        // still target-column specific: a full packet waits for every loaded non-empty section to
        // have a sky DataLayer, and an incremental packet checks each changed section.
        LayerLightEventListener skyLight = this.level.getLightEngine().getLayerListener(LightLayer.SKY);
        if (skyLight == null) {
            return true;
        }

        if (changedSections.isEmpty()) {
            return !this.hasMissingSkyLightData(chunk);
        }

        for (long sectionPos : changedSections) {
            ColumnStore column = this.columns.get(chunkKey);
            if (column == null || !this.isSectionMaterialized(sectionPos, column)) {
                continue;
            }

            int sectionY = SectionPos.y(sectionPos);
            int index = sectionIndex(chunk, sectionY);
            if (index < 0) {
                continue;
            }

            LevelChunkSection section = sectionsOf(chunk)[index];
            if (section == null || section.hasOnlyAir()) {
                continue;
            }

            if (skyLight.getDataLayerData(SectionPos.of(chunk.getPos(), sectionY)) == null) {
                return false;
            }
        }

        return true;
    }

    private void syncForcedViews() {
        LongSet forcedChunks = this.level.getForcedChunks();

        LongIterator forcedIterator = forcedChunks.longIterator();
        while (forcedIterator.hasNext()) {
            long chunkKey = forcedIterator.nextLong();
            if (this.forcedViewIds.containsKey(chunkKey)) {
                continue;
            }

            UUID viewId = this.createForcedViewId(chunkKey);
            this.forcedViewIds.put(chunkKey, viewId);
            this.updateForcedView(viewId, this.createForcedView(chunkKey));
        }

        Iterator<Map.Entry<Long, UUID>> viewIterator = this.forcedViewIds.entrySet().iterator();
        while (viewIterator.hasNext()) {
            Map.Entry<Long, UUID> entry = viewIterator.next();
            if (!forcedChunks.contains(entry.getKey().longValue())) {
                this.removeView(entry.getValue());
                viewIterator.remove();
            }
        }
    }

    private SectionTrackingView createForcedView(long chunkKey) {
        int chunkX = ChunkPos.getX(chunkKey);
        int chunkZ = ChunkPos.getZ(chunkKey);
        int verticalRadius = Math.min(
                this.level.getServer().getPlayerList().getViewDistance(),
                maxVerticalRadius(this.level.getSectionsCount()));
        int centerY = this.forcedViewCenterSection(chunkX, chunkZ);
        return SectionTrackingView.of(SectionPos.asLong(chunkX, centerY, chunkZ), 0, verticalRadius);
    }

    private int forcedViewCenterSection(int chunkX, int chunkZ) {
        LevelChunk chunk = this.level.getChunkSource().getChunkNow(chunkX, chunkZ);
        int surfaceY = chunk != null
                ? chunk.getHeight(Heightmap.Types.WORLD_SURFACE, 8, 8)
                : this.level.getHeight(
                        Heightmap.Types.WORLD_SURFACE,
                        SectionPos.sectionToBlockCoord(chunkX) + 8,
                        SectionPos.sectionToBlockCoord(chunkZ) + 8) - 1;
        int sectionY = SectionPos.blockToSectionCoord(surfaceY);
        return Math.max(
                this.level.getMinSection(),
                Math.min(this.level.getMaxSection() - 1, sectionY));
    }

    private UUID createForcedViewId(long chunkKey) {
        long mostSignificantBits = FORCED_VIEW_UUID_NAMESPACE;
        UUID viewId = new UUID(mostSignificantBits, chunkKey);
        while (this.views.containsKey(viewId)) {
            viewId = new UUID(++mostSignificantBits, chunkKey);
        }
        return viewId;
    }

    public void onChunkLoad(LevelChunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        ColumnMetadata metadata = this.columnMetadata.load(chunkKey);
        if (metadata == null && SectionWorldgenEntry.isManaged(this.level)) {
            throw new ColumnMetadataUnavailableException(
                    chunkKey, "loaded managed chunk has no persisted column metadata");
        }
        // GameTest uses a non-managed flat fixture rather than the worldgen pipeline. Its test
        // columns need metadata too, but this branch never runs for a production managed level.
        if (metadata == null && this.level.getServer() instanceof net.minecraft.gametest.framework.GameTestServer) {
            this.initializeColumnMetadataForTest(chunkKey);
        }
        ColumnStore column = new ColumnStore(chunk);
        this.columns.put(chunkKey, column);
        ColumnSectionIndex sectionIndex = new ColumnSectionIndex();
        for (SectionData data : this.store.getByChunk(chunkKey)) {
            sectionIndex.add(data.getPos());
        }
        LongOpenHashSet generated = this.generatedFeatureSectionsByChunk.get(chunkKey);
        if (generated != null) {
            for (long pos : generated) {
                sectionIndex.add(pos);
            }
        }
        this.columnSections.put(chunkKey, sectionIndex);
        if (isEntityMaterializationEnabled()) {
            SectionEntityBridge.queueChunkEntityLoad(this.level, chunkKey);
            this.chunksNeedingEntityExtraction.add(chunkKey);
        }

        if (isBlockMaterializationEnabled()) {
            if (needsPostLoadProcessing(chunk)) {
                this.chunksNeedingReextraction.add(chunkKey);
            } else {
                this.extractInactiveSections(chunk);
            }
        }

        this.installSkyLightSources(chunk);
        this.queueSkyLightFlush(chunk);

        for (SectionHolder holder : this.sectionMap.getByChunk(chunkKey)) {
            long pos = holder.getPos();
            this.applyChangedLevel(pos);
            if (holder.isDataLevel()
                    && (this.level.players().isEmpty()
                            || this.isWithinAnyView(pos)
                            || this.isForcedChunk(pos))) {
                this.distanceManager.addTicket(
                        SectionTicketType.ACCESS,
                        pos,
                        SectionLevel.byStatus(FullSectionStatus.FULL),
                        pos);
                this.accessTouchedThisTick.add(pos);
                this.attachAccess(holder);
            }
        }

        SectionEntityBridge.refreshChunk(this.level, chunkKey, this::isActive);
        this.generationDriver.notifyColumnAvailable(chunkKey);
    }

    public void onChunkUnload(LevelChunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        this.generationDriver.cancelColumn(chunkKey);
        this.clearGeneratedAccessForColumn(chunkKey);
        this.generationColumnPins.remove(chunkKey);
        this.captureMaterializedSectionsForUnload(chunk);
        SectionSaveResult saveResult = this.saveSectionsForChunkDetailed(chunk, true);
        this.store.flush();
        this.chunksNeedingReextraction.remove(chunkKey);
        this.chunksNeedingEntityExtraction.remove(chunkKey);
        this.pendingSkyLightChunks.remove(chunkKey);
        this.skyLightRetryAtTick.remove(chunkKey);
        if (((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources sources) {
            sources.onColumnUnloaded();
        }

        for (SectionData data : this.store.getByChunk(chunkKey)) {
            long pos = data.getPos();
            data.setAccess(null);
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder != null) {
                holder.setFuture(SectionStatus.FULL, null);
            }
            if (saveResult.failed().contains(pos)) {
                data.markDirty();
            } else {
                this.store.remove(pos);
            }
        }

        this.pendingNetworkSections.remove(chunkKey);
        this.pendingNetworkFullChunks.remove(chunkKey);
        this.releaseColumnLifecycle(chunk);
        this.deactivateColumn(chunkKey);
        this.columns.remove(chunkKey);
        this.columnSections.remove(chunkKey);
        this.clearBlockEntityIndex(chunkKey);
        this.generationColumns.remove(chunkKey);
        this.structureColumns.remove(chunkKey);
        this.columnMetadata.remove(chunkKey);
        this.deferredWriteBus.discardColumn(chunk.getPos());
        this.discardGeneratedSections(chunk.getPos());
        this.generatedSectionLifecycle.discardColumn(chunkKey);
        this.discardGeneratedFeatureSections(chunk);
    }

    private void discardGeneratedFeatureSections(LevelChunk chunk) {
        LongOpenHashSet positions = this.generatedFeatureSectionsByChunk.remove(chunk.getPos().toLong());
        if (positions != null) {
            this.generatedFeatureSections.removeAll(positions);
        }
        this.pendingRebuildsByChunk.remove(chunk.getPos().toLong());
    }

    private void markGeneratedFeatureSection(long pos) {
        this.generatedFeatureSections.add(pos);
        this.generatedFeatureSectionsByChunk
                .computeIfAbsent(SectionPosKey.chunkKey(pos), ignored -> new LongOpenHashSet())
                .add(pos);
        ColumnSectionIndex index = this.columnSections.get(SectionPosKey.chunkKey(pos));
        if (index != null) {
            index.add(pos);
        }
    }

    private void clearGeneratedFeatureSections() {
        this.generatedFeatureSections.clear();
        this.generatedFeatureSectionsByChunk.clear();
    }

    private void releaseColumnLifecycle(LevelChunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        for (SectionHolder holder : this.sectionMap.getByChunk(chunkKey)) {
            holder.setFuture(SectionStatus.FULL, null);
        }
        this.distanceManager.removeTicketsForChunk(chunkKey, SectionTicketType.ACCESS);
    }

    public void materializeSection(long pos) {
        SectionHolder holder = this.sectionMap.getSection(pos);
        if (holder == null || !holder.isDataLevel()) {
            return;
        }

        Set<Long> materializing = SECTION_MATERIALIZE_GUARD.get();
        if (!materializing.add(pos)) {
            return;
        }

        try {
            this.materializeSectionInternal(pos);
        } finally {
            materializing.remove(pos);
            if (materializing.isEmpty()) {
                SECTION_MATERIALIZE_GUARD.remove();
            }
        }
    }

    private void materializeSectionInternal(long pos) {
        boolean materializeBlocks = isBlockMaterializationEnabled();
        boolean materializeEntities = isEntityMaterializationEnabled();
        if (!materializeBlocks && !materializeEntities) {
            return;
        }

        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column == null) {
            return;
        }

        LevelChunk chunk = column.getChunk();
        int sectionY = SectionPosKey.y(pos);
        int index = sectionIndex(chunk, sectionY);
        if (index < 0) {
            return;
        }

        ColumnSectionIndex columnIndex = this.columnSections.get(SectionPosKey.chunkKey(pos));
        if (columnIndex != null) {
            columnIndex.add(pos);
        }
        LevelChunkSection[] sections = sectionsOf(chunk);
        LevelChunkSection current = sections[index];
        LevelChunkSection generated = materializeBlocks
                ? this.generatedSectionAtFeatures(pos)
                : null;
        if (generated != null) {
            this.markGeneratedFeatureSection(pos);
        }
        SectionData data = this.store.get(pos);

        if (materializeBlocks && this.isSectionMaterialized(pos, column)) {
            if (columnIndex != null) {
                columnIndex.markMaterialized(pos);
            }
            if (generated == null || current == generated) {
                if (materializeEntities) {
                    if (data != null) {
                        SectionEntityBridge.restoreSectionEntities(this.level, pos, data, true);
                    }
                }
                return;
            }
        }

        if (data == null) {
            data = this.store.load(pos);
        }

        if (materializeBlocks) {
            if (generated != null) {
                data = this.materializeGeneratedSection(pos, chunk, sections, index, generated, data);
            } else {
                LevelChunkSection section = storedSection(data);
                if (section != null) {
                    if (current != null && current != section && !current.hasOnlyAir()) {
                        mergeSections(section, current);
                    }
                } else if (current != null && (data == null || !current.hasOnlyAir())) {
                    section = current;
                } else {
                    section = createEmptySection();
                }

                if (current != section) {
                    sections[index] = section;
                }

                if (data == null) {
                    data = new SectionData(pos, SectionStatus.FULL, new VanillaSectionAccess(pos, section));
                    this.store.put(data);
                } else {
                    data.setStatus(SectionStatus.FULL);
                    data.setAccess(new VanillaSectionAccess(pos, section));
                }

                restoreBlockEntities(chunk, pos, section, data, true);
                SectionTicks.restore(this.level, chunk, pos, data, () -> ++this.sectionTickOrder);
                this.restoreBlockLight(pos, data);

                this.onSkySectionLoaded(chunk, pos);
                this.queueSkyLightFlush(chunk);

                this.lightLifecycle.onSectionLoaded(pos, chunk, section);
                if (this.hasNetworkContent(data, section)) {
                    this.queueSectionNetwork(chunk, pos, false);
                }
            }
        } else if (data != null) {
            data.setStatus(SectionStatus.FULL);
        }

        if (materializeBlocks) {
            this.applyPendingLateWrites(pos);
        }

        if (materializeEntities && data != null) {
            SectionEntityBridge.restoreSectionEntities(this.level, pos, data, true);
        }

        if (columnIndex != null && materializeBlocks && this.isSectionMaterialized(pos, column)) {
            columnIndex.markMaterialized(pos);
        }
    }

    @Nullable
    private SectionData materializeGeneratedSection(
            long pos,
            LevelChunk chunk,
            LevelChunkSection[] sections,
            int index,
            LevelChunkSection generated,
            @Nullable SectionData data) {
        GeneratedSectionLifecycle.Stage stage = this.generatedSectionLifecycle.begin(pos);
        this.updateGeneratedSectionStage(pos, stage);

        if (sections[index] != generated) {
            sections[index] = generated;
        }

        if (data == null) {
            data = this.store.load(pos);
        }
        if (data == null) {
            data = new SectionData(pos, stage.status());
            this.store.put(data);
        }

        if (stage == GeneratedSectionLifecycle.Stage.FEATURES) {
            data.setStatus(SectionStatus.INITIALIZE_LIGHT);
            data.setAccess(null);
            this.initializeGeneratedSectionLight(pos, chunk, generated, data);
            this.generatedSectionLifecycle.complete(pos, GeneratedSectionLifecycle.Stage.FEATURES);
            this.generatedSectionLifecycle.complete(
                    pos,
                    GeneratedSectionLifecycle.Stage.INITIALIZE_LIGHT);
            stage = GeneratedSectionLifecycle.Stage.LIGHT;
            this.updateGeneratedSectionStage(pos, stage);
        }

        if (stage == GeneratedSectionLifecycle.Stage.LIGHT) {
            data.setStatus(SectionStatus.LIGHT);
            if (!this.isGeneratedSectionLightReady(chunk, pos)) {
                return data;
            }

            this.generatedSectionLifecycle.complete(pos, GeneratedSectionLifecycle.Stage.LIGHT);
            stage = GeneratedSectionLifecycle.Stage.SPAWN;
        }

        if (stage == GeneratedSectionLifecycle.Stage.SPAWN) {
            this.runGeneratedSectionSpawnStage(pos, chunk, data);
            this.generatedSectionLifecycle.complete(pos, GeneratedSectionLifecycle.Stage.SPAWN);
            stage = GeneratedSectionLifecycle.Stage.FULL;
        }

        this.markGeneratedSectionFull(pos, chunk, generated, data);
        return data;
    }

    private void initializeGeneratedSectionLight(
            long pos,
            LevelChunk chunk,
            LevelChunkSection section,
            SectionData data) {
        restoreBlockEntities(chunk, pos, section, data, true);
        SectionTicks.restore(this.level, chunk, pos, data, () -> ++this.sectionTickOrder);
        this.restoreBlockLight(pos, data);

        this.onSkySectionLoaded(chunk, pos);
        this.queueSkyLightFlush(chunk);
        this.lightLifecycle.onSectionLoaded(pos, chunk, section);
    }

    /**
     * SPAWN is an explicit no-op barrier for generated sections. Original-mob spawning is a
     * column/vanilla stage ({@code spawnOriginalMobs}); section materialization has no
     * section-scoped spawn work. Keeping the stage explicit gives future section-scoped spawn
     * hooks a deterministic point after light readiness and before FULL/network exposure.
     */
    private void runGeneratedSectionSpawnStage(long pos, LevelChunk chunk, SectionData data) {
    }

    private void markGeneratedSectionFull(
            long pos,
            LevelChunk chunk,
            LevelChunkSection section,
            SectionData data) {
        SectionAccess access = data.getAccess() instanceof VanillaSectionAccess existing
                && existing.getSection() == section
                ? existing
                : new VanillaSectionAccess(pos, section);
        data.setStatus(SectionStatus.FULL);
        data.setAccess(access);

        SectionHolder holder = this.sectionMap.getSection(pos);
        if (holder != null) {
            if (holder.getSectionIfPresent() != access) {
                holder.setFuture(
                        SectionStatus.FULL,
                        CompletableFuture.completedFuture(SectionResult.of(access)));
            }
            holder.setPersistedStatus(SectionStatus.FULL);
        }

        if (this.hasNetworkContent(data, section)) {
            this.queueSectionNetwork(chunk, pos, false);
        }
    }

    private void updateGeneratedSectionStage(long pos, GeneratedSectionLifecycle.Stage stage) {
        if (stage == GeneratedSectionLifecycle.Stage.FULL) {
            return;
        }

        SectionData data = this.store.get(pos);
        if (data != null) {
            data.setStatus(stage.status());
        }

        SectionHolder holder = this.sectionMap.getSection(pos);
        if (holder != null) {
            holder.setPersistedStatus(stage.status());
            holder.setFuture(SectionStatus.FULL, null);
        }
    }

    private void demoteGeneratedSectionExposure(long pos) {
        SectionHolder holder = this.sectionMap.getSection(pos);
        if (holder != null) {
            holder.setFuture(SectionStatus.FULL, null);
            holder.setPersistedStatus(SectionStatus.FEATURES);
        }

        SectionData data = this.store.get(pos);
        if (data == null) {
            return;
        }

        if (data.getAccess() instanceof VanillaSectionAccess) {
            data.setAccess(null);
        }
        data.setStatus(SectionStatus.FEATURES);
    }

    private boolean isGeneratedSectionLightReady(LevelChunk chunk, long pos) {
        long chunkKey = chunk.getPos().toLong();
        if (this.pendingSkyLightChunks.contains(chunkKey)) {
            return false;
        }

        if (!this.level.dimensionType().hasSkyLight()) {
            return true;
        }

        if (this.level.getLightEngine() instanceof SectionLightEngineAccess access
                && access.maxy$hasPendingWork()) {
            return false;
        }

        LayerLightEventListener skyLight = this.level.getLightEngine().getLayerListener(LightLayer.SKY);
        if (skyLight == null) {
            return true;
        }

        int sectionY = SectionPosKey.y(pos);
        int index = sectionIndex(chunk, sectionY);
        if (index < 0) {
            return true;
        }

        LevelChunkSection section = sectionsOf(chunk)[index];
        if (section == null || section.hasOnlyAir()) {
            return true;
        }

        return skyLight.getDataLayerData(SectionPos.of(chunk.getPos(), sectionY)) != null;
    }

    private void advanceGeneratedSectionLifecycles() {
        if (!this.generatedSectionLifecycle.hasLightWaitingSections()) {
            return;
        }

        for (long pos : this.generatedSectionLifecycle.lightWaitingPositions()) {
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder == null || !holder.isDataLevel()) {
                continue;
            }

            if (!this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
                continue;
            }

            this.materializeSection(pos);
        }
    }

    /**
     * Exposure barrier: only a generated section that has reached FEATURES may replace loaded
     * LevelChunk terrain or be exposed through materialization/network paths. CARVERS and earlier
     * entries remain internal final-state inputs for feature reads.
     */
    @Nullable
    private LevelChunkSection generatedSectionAtFeatures(long pos) {
        return this.generatedSections.getSection(SectionPos.of(pos), SectionStatus.FEATURES);
    }

    @Nullable
    private static LevelChunkSection storedSection(@Nullable SectionData data) {
        if (data == null) {
            return null;
        }

        if (data.getAccess() instanceof VanillaSectionAccess vanillaAccess) {
            return vanillaAccess.getSection();
        }

        if (data.getSection() != null) {
            return data.getSection();
        }

        return null;
    }

    public void dematerializeSection(long pos) {
        boolean materializeBlocks = isBlockMaterializationEnabled();
        boolean materializeEntities = isEntityMaterializationEnabled();
        if (!materializeBlocks && !materializeEntities) {
            return;
        }

        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column == null) {
            return;
        }

        LevelChunk chunk = column.getChunk();
        int sectionY = SectionPosKey.y(pos);
        int index = sectionIndex(chunk, sectionY);
        if (index < 0) {
            return;
        }

        ColumnSectionIndex columnIndex = this.columnSections.get(SectionPosKey.chunkKey(pos));
        LevelChunkSection[] sections = sectionsOf(chunk);
        LevelChunkSection current = sections[index];
        SectionData data = this.store.get(pos);
        boolean currentHasBlocks = current != null && !current.hasOnlyAir();
        boolean wasMaterialized = data != null && data.getAccess() != null;
        ColumnCaptureBatch captured = COLUMN_CAPTURE.get();
        boolean batched = captured != null && captured.contains(pos);
        SectionTicks.CapturedTicks capturedTicks = batched ? captured.ticks().get(pos) : null;
        Map<BlockPos, CompoundTag> capturedBlockEntities =
                batched ? captured.blockEntities().get(pos) : null;

        if (materializeEntities && SectionEntityBridge.hasExtractableEntities(this.level, pos)) {
            if (data == null) {
                data = this.store.getOrCreate(pos, SectionStatus.FULL);
            }

            SectionEntityBridge.extractSectionEntities(this.level, pos, data);
        }

        if (materializeBlocks) {
            if (currentHasBlocks) {
                if (data == null) {
                    data = new SectionData(pos, SectionStatus.FULL);
                    this.store.put(data);
                }

                this.captureSectionState(
                        pos,
                        chunk,
                        current,
                        data,
                        capturedTicks,
                        capturedBlockEntities);
            } else if (wasMaterialized) {
                clearSectionData(data);
                data.markDirty();
                if (data.isEmpty()) {
                    this.store.delete(pos);
                }
                if (!batched) {
                    discardPendingBlockEntities(chunk, pos);
                }
            } else if (data == null && !batched) {
                discardPendingBlockEntities(chunk, pos);
            }
        }

        if (materializeBlocks) {
            if (current != null) {
                this.lightLifecycle.onSectionUnloading(pos, chunk, current);
            }
            sections[index] = createEmptySection();
            this.onSkySectionUnloaded(chunk, pos);
            this.queueSkyLightFlush(chunk);
            this.lightLifecycle.onSectionUnloaded(pos, chunk);
            if (this.hasNetworkContent(data, current)) {
                this.queueSectionNetwork(chunk, pos, false);
            }
            this.generatedSectionLifecycle.remove(pos);
        }

        if (columnIndex != null) {
            columnIndex.clearMaterialized(pos);
            if (this.store.get(pos) == null) {
                columnIndex.remove(pos);
            } else {
                columnIndex.add(pos);
            }
        }
    }

    private boolean hasNetworkContent(@Nullable SectionData data, @Nullable LevelChunkSection section) {
        if (section != null && !section.hasOnlyAir()) {
            return true;
        }
        if (data == null) {
            return false;
        }

        return data.hasBlockEntities()
                || data.hasEntities()
                || data.hasBlockTicks()
                || data.hasFluidTicks()
                || data.hasBlockLight()
                || data.hasPostProcessing()
                || data.hasAttachments();
    }

    private void captureSectionState(long pos, LevelChunk chunk, LevelChunkSection section, SectionData data) {
        this.captureSectionState(pos, chunk, section, data, null, null);
    }

    private void captureSectionState(
            long pos,
            LevelChunk chunk,
            LevelChunkSection section,
            SectionData data,
            @Nullable SectionTicks.CapturedTicks capturedTicks,
            @Nullable Map<BlockPos, CompoundTag> capturedBlockEntities) {
        data.setStatus(SectionStatus.FULL);
        if (capturedTicks != null) {
            data.setBlockTicks(capturedTicks.blockTicks());
            data.setFluidTicks(capturedTicks.fluidTicks());
        } else {
            SectionTicks.capture(this.level, chunk, pos, data);
        }
        this.captureBlockLight(pos, data);
        data.setSection(section);
        data.setAccess(null);
        data.markDirty();
        if (capturedBlockEntities != null) {
            this.applyCapturedBlockEntities(data, capturedBlockEntities);
        } else {
            extractBlockEntities(chunk, pos, data);
        }
    }

    private void captureMaterializedSectionsForUnload(LevelChunk chunk) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        long chunkKey = chunk.getPos().toLong();
        ColumnStore column = this.columns.get(chunkKey);
        if (column == null) {
            return;
        }

        List<SectionData> materialized = new ArrayList<>();
        LongOpenHashSet positions = new LongOpenHashSet();
        for (SectionData data : this.store.getByChunk(chunkKey)) {
            long pos = data.getPos();
            if (!this.isSectionMaterialized(pos, column)) {
                continue;
            }

            LevelChunkSection section = column.getSection(SectionPosKey.y(pos));
            if (section == null) {
                continue;
            }

            if (isEntityMaterializationEnabled() && SectionEntityBridge.hasExtractableEntities(this.level, pos)) {
                SectionEntityBridge.extractSectionEntities(this.level, pos, data);
            }

            materialized.add(data);
            positions.add(pos);
        }

        ColumnCaptureBatch batch = this.captureColumnBatch(chunk, positions);
        for (SectionData data : materialized) {
            long pos = data.getPos();
            LevelChunkSection section = column.getSection(SectionPosKey.y(pos));
            if (section == null) {
                continue;
            }

            this.captureSectionState(
                    pos,
                    chunk,
                    section,
                    data,
                    batch == null ? null : batch.ticks().get(pos),
                    batch == null ? null : batch.blockEntities().get(pos));
        }
    }

    private static void clearSectionData(SectionData data) {
        data.setSection(null);
        data.setAccess(null);
        data.clearBlockEntities();
        data.clearBlockTicks();
        data.clearFluidTicks();
        data.clearBlockLight();
        data.clearPostProcessing();
        data.clearAttachments();
    }

    private void captureBlockLight(long pos, SectionData data) {
        SectionPos sectionPos = SectionPos.of(pos);
        byte[] blockLight = copyStoredLightData(
                this.level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos),
                LightLayer.BLOCK,
                sectionPos);
        if (blockLight != null) {
            data.setBlockLight(blockLight);
        }
    }

    @Nullable
    private static byte[] copyStoredLightData(
            @Nullable DataLayer layer, LightLayer lightLayer, SectionPos sectionPos) {
        if (layer == null) {
            return null;
        }

        byte[] data = layer.getData();
        if (data.length != DataLayer.SIZE) {
            MaxYMod.LOGGER.debug(
                    "Skipping {} light at section {} with {} bytes (expected {})",
                    lightLayer,
                    sectionPos,
                    data.length,
                    DataLayer.SIZE);
            return null;
        }

        return data.clone();
    }

    private void restoreBlockLight(long pos, SectionData data) {
        SectionPos sectionPos = SectionPos.of(pos);
        if (data.hasBlockLight()) {
            byte[] blockLight = data.getBlockLight();
            data.clearBlockLight();
            queueLightData(LightLayer.BLOCK, sectionPos, blockLight);
        }
    }

    private void queueLightData(LightLayer lightLayer, SectionPos sectionPos, @Nullable byte[] data) {
        if (data == null) {
            return;
        }

        if (data.length != DataLayer.SIZE) {
            MaxYMod.LOGGER.debug(
                    "Skipping {} light restore at section {} with {} bytes (expected {})",
                    lightLayer,
                    sectionPos,
                    data.length,
                    DataLayer.SIZE);
            return;
        }

        this.level.getLightEngine().queueSectionData(lightLayer, sectionPos, new DataLayer(data.clone()));
    }

    public void extractInactiveSections(LevelChunk chunk) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        long chunkKey = chunk.getPos().toLong();
        ColumnSectionIndex index = this.columnSections.get(chunkKey);
        if (index == null || !this.columns.containsKey(chunkKey)) {
            return;
        }

        List<Long> present = new ArrayList<>(index.presentSize());
        index.forEachPresent(present::add);
        List<Long> materialize = new ArrayList<>();
        LongOpenHashSet dematerialize = new LongOpenHashSet();
        for (long pos : present) {
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder != null && holder.isDataLevel()) {
                materialize.add(pos);
            } else {
                dematerialize.add(pos);
            }
        }

        ColumnCaptureBatch batch = this.captureColumnBatch(chunk, dematerialize);
        ColumnCaptureBatch previous = COLUMN_CAPTURE.get();
        if (batch != null) {
            COLUMN_CAPTURE.set(batch);
        }
        try {
            for (long pos : materialize) {
                this.materializeSection(pos);
            }
            for (long pos : dematerialize) {
                this.dematerializeSection(pos);
            }
        } finally {
            if (previous == null) {
                COLUMN_CAPTURE.remove();
            } else {
                COLUMN_CAPTURE.set(previous);
            }
        }

        for (long pos : present) {
            if (this.store.get(pos) == null && this.sectionMap.getSection(pos) == null) {
                index.remove(pos);
            }
        }
    }

    @Nullable
    private ColumnCaptureBatch captureColumnBatch(LevelChunk chunk, LongSet sectionPositions) {
        if (sectionPositions.isEmpty()) {
            return null;
        }

        return new ColumnCaptureBatch(
                SectionTicks.captureColumn(this.level, chunk, sectionPositions),
                this.captureBlockEntitiesColumn(chunk, sectionPositions));
    }

    public int saveSectionsForChunk(ChunkAccess chunk) {
        return this.saveSectionsForChunk(chunk, true);
    }

    public int saveDirtySectionsForChunk(ChunkAccess chunk) {
        return this.saveSectionsForChunk(chunk, false);
    }

    private int saveSectionsForChunk(ChunkAccess chunk, boolean force) {
        return this.saveSectionsForChunkDetailed(chunk, force).saved();
    }

    private SectionSaveResult saveSectionsForChunkDetailed(ChunkAccess chunk, boolean force) {
        long chunkKey = chunk.getPos().toLong();
        int saved = 0;
        LongOpenHashSet failed = new LongOpenHashSet();
        for (SectionData data : this.store.getByChunk(chunkKey)) {
            if (!data.isDirty() && (!force || data.getAccess() == null)) {
                continue;
            }

            if (this.store.save(data.getPos(), force)) {
                saved++;
            } else {
                failed.add(data.getPos());
            }
        }

        return new SectionSaveResult(saved, failed);
    }

    public SectionStats snapshot() {
        return new SectionStats(
                this.columns.size(),
                this.getActiveSectionCount(),
                this.sectionMap.size(),
                this.sectionMap.size(),
                this.sectionMap.pendingUnloadCount(),
                this.store.size(),
                this.store.chunkCount(),
                this.views.size() - this.forcedViewIds.size(),
                this.forcedViewIds.size(),
                this.distanceManager.size(),
                this.tickCount,
                this.lastTickNanos,
                this.randomTickCalls,
                this.randomTickSections);
    }

    public LoadProof getLoadProof() {
        int sectionsCount = this.level.getSectionsCount();
        int capacity = Math.max(0, sectionsCount - 1);
        int maxActiveSectionsPerColumn = 0;
        int columnsAtCapacity = 0;
        for (Set<Long> column : this.activeByChunk.values()) {
            int size = column.size();
            maxActiveSectionsPerColumn = Math.max(maxActiveSectionsPerColumn, size);
            if (size >= capacity) {
                columnsAtCapacity++;
            }
        }

        return new LoadProof(
                sectionsCount,
                maxActiveSectionsPerColumn,
                columnsAtCapacity,
                this.activeByChunk.size());
    }

    public void scheduleEntityExtraction(long sectionPos) {
        if (!isEntityMaterializationEnabled()) {
            return;
        }

        long chunkKey = SectionPosKey.chunkKey(sectionPos);
        if (!this.columns.containsKey(chunkKey)) {
            return;
        }

        SectionEntityBridge.queueChunkEntityLoad(this.level, chunkKey);
        this.chunksNeedingEntityExtraction.add(chunkKey);
    }

    public boolean isActive(long sectionPos) {
        SectionHolder holder = this.sectionMap.getSection(sectionPos);
        return holder != null
                && holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING)
                && this.columns.containsKey(SectionPosKey.chunkKey(sectionPos));
    }

    public boolean isColumnActive(long chunkKey) {
        return this.activeByChunk.containsKey(chunkKey);
    }

    public boolean isBlockTicking(long sectionPos) {
        SectionHolder holder = this.sectionMap.getSection(sectionPos);
        return holder != null
                && holder.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING)
                && this.columns.containsKey(SectionPosKey.chunkKey(sectionPos));
    }

    public boolean isColumnBlockTicking(long chunkKey) {
        return this.columns.containsKey(chunkKey) && this.blockTickingByChunk.containsKey(chunkKey);
    }

    public Set<Long> getActiveSections() {
        Set<Long> active = new HashSet<>();
        for (Set<Long> column : this.activeByChunk.values()) {
            active.addAll(column);
        }

        return Set.copyOf(active);
    }

    public int getActiveSectionCount() {
        return this.activeCounts.size();
    }

    public boolean hasTicket(long sectionPos, SectionTicketType<?> type) {
        return this.distanceManager.hasTicket(sectionPos, type);
    }

    public int getTicketCount(long sectionPos) {
        return this.distanceManager.getTicketCount(sectionPos);
    }

    public LevelChunkSection[] getSectionsForRandomTick(LevelChunk chunk) {
        this.randomTickSectionYs.set(new int[0]);
        this.randomTickCalls++;
        Set<Long> blockTicking = this.blockTickingByChunk.get(chunk.getPos().toLong());
        if (blockTicking == null || blockTicking.isEmpty()) {
            return new LevelChunkSection[0];
        }

        List<Long> positions = new ArrayList<>(blockTicking);
        positions.sort((first, second) -> Integer.compare(SectionPosKey.y(first), SectionPosKey.y(second)));
        LevelChunkSection[] chunkSections = sectionsOf(chunk);
        LevelChunkSection[] result = new LevelChunkSection[positions.size()];
        int[] sectionYs = new int[positions.size()];
        int count = 0;
        for (long pos : positions) {
            int sectionY = SectionPosKey.y(pos);
            int index = sectionIndex(chunk, sectionY);
            if (index < 0) {
                continue;
            }

            LevelChunkSection section = chunkSections[index];
            if (section == null) {
                continue;
            }

            result[count] = section;
            sectionYs[count] = sectionY;
            count++;
        }

        if (count == 0) {
            return new LevelChunkSection[0];
        }

        if (count < result.length) {
            result = Arrays.copyOf(result, count);
            sectionYs = Arrays.copyOf(sectionYs, count);
        }

        this.randomTickSectionYs.set(sectionYs);
        this.randomTickSections += count;
        return result;
    }

    public int getRandomTickSectionY(int index) {
        int[] sectionYs = this.randomTickSectionYs.get();
        if (index < 0 || index >= sectionYs.length) {
            return Integer.MIN_VALUE;
        }

        return sectionYs[index];
    }

    public List<String> verify() {
        List<String> problems = new ArrayList<>();
        Set<Long> active = this.getActiveSections();
        Set<Long> cachedActive = new HashSet<>();
        for (Set<Long> column : this.activeByChunk.values()) {
            cachedActive.addAll(column);
        }

        Set<Long> blockTicking = new HashSet<>();
        for (SectionHolder holder : this.sectionMap.getAllSections()) {
            long pos = holder.getPos();
            if (holder.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING)
                    && this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
                blockTicking.add(pos);
            }
        }

        Set<Long> cachedBlockTicking = new HashSet<>();
        for (Set<Long> column : this.blockTickingByChunk.values()) {
            cachedBlockTicking.addAll(column);
        }

        for (long pos : active) {
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder == null || !holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING)) {
                problems.add("Active section is out of sync with holders at " + formatPos(pos));
            }
            if (!cachedActive.contains(pos)) {
                problems.add("Active section is missing from the entity-tick cache at " + formatPos(pos));
            }
            if (this.distanceManager.getTicketLevelAt(pos) > SectionLevel.ENTITY_TICKING_LEVEL) {
                problems.add("Active section has no entity-ticking ticket at " + formatPos(pos));
            }
        }

        for (long pos : cachedActive) {
            if (!this.isActive(pos)) {
                problems.add("Entity-tick cache contains an inactive section at " + formatPos(pos));
            }
        }

        for (long pos : blockTicking) {
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder == null || !holder.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING)) {
                problems.add("Block-ticking section is out of sync with holders at " + formatPos(pos));
            }
            if (!cachedBlockTicking.contains(pos)) {
                problems.add("Block-ticking section is missing from the random-tick cache at " + formatPos(pos));
            }
        }

        for (long pos : cachedBlockTicking) {
            if (!this.isBlockTicking(pos)) {
                problems.add("Random-tick cache contains a non-block-ticking section at " + formatPos(pos));
            }
        }

        this.store.forEach((pos, data) -> {
            long chunkKey = SectionPosKey.chunkKey(pos);
            ColumnStore column = this.columns.get(chunkKey);
            if (column == null) {
                problems.add("Store entry has no loaded column at " + formatPos(pos));
                return;
            }

            if (data.getAccess() instanceof VanillaSectionAccess vanillaAccess) {
                LevelChunkSection chunkSection = column.getSection(SectionPosKey.y(pos));
                SectionHolder holder = this.sectionMap.getSection(pos);
                boolean dataLevel = holder != null && holder.isDataLevel();
                if (chunkSection == null) {
                    problems.add("Store entry is outside its column at " + formatPos(pos));
                } else if (dataLevel) {
                    if (chunkSection != vanillaAccess.getSection()) {
                        problems.add("Data-level store access is not materialized at " + formatPos(pos));
                    }
                } else if (chunkSection == vanillaAccess.getSection()
                        && !this.chunksNeedingReextraction.contains(chunkKey)) {
                    problems.add("Unloaded store access is still materialized at " + formatPos(pos));
                }
            }
        });

        for (SectionHolder holder : this.sectionMap.getAllSections()) {
            long pos = holder.getPos();
            boolean sourced = this.getTicketCount(pos) > 0;
            if (holder.getTicketLevel() > SectionLevel.MAX_LEVEL
                    && !this.sectionMap.isPendingUnload(pos)
                    && holder.getReferenceCount() == 0
                    && !holder.hasGenerationFuture()) {
                problems.add("Out-of-graph holder is not pending unload at " + formatPos(pos));
            }

            if (!sourced && holder.isDataLevel()) {
                problems.add("Holder without a source ticket is data-level at " + formatPos(pos));
            }

            ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
            if (column != null
                    && holder.getTicketLevel() > SectionLevel.FULL_SECTION_LEVEL
                    && this.isSectionMaterialized(pos, column)) {
                problems.add("Holder above FULL is still materialized at " + formatPos(pos));
            }
        }

        return List.copyOf(problems);
    }

    public void close() {
        for (Long pos : List.copyOf(this.distanceManager.getSourceLevels().keySet())) {
            this.distanceManager.removeAllTickets(pos);
        }

        for (Long pos : List.copyOf(this.getActiveSections())) {
            SectionEntityBridge.updateVisibility(this.level, pos, Visibility.HIDDEN);
        }

        for (ColumnStore column : List.copyOf(this.columns.values())) {
            this.saveSectionsForChunk(column.getChunk());
        }
        this.store.saveDirty();
        this.store.flush();

        this.views.clear();
        this.simulationViews.clear();
        this.blockSimulationViews.clear();
        this.viewLevels.clear();
        this.forcedViewIds.clear();
        this.playerViewsBySection.clear();
        this.simulationViewsBySection.clear();
        this.blockSimulationViewsBySection.clear();
        this.forcedViewsBySection.clear();
        this.lightLifecycle.clear();
        this.activeCounts.clear();
        this.activeByChunk.clear();
        this.blockTickingByChunk.clear();
        this.chunksNeedingReextraction.clear();
        this.chunksNeedingEntityExtraction.clear();
        this.pendingSkyLightChunks.clear();
        this.skyLightRetryAtTick.clear();
        this.pendingVisibilityChanges.clear();
        this.pendingEntityActivations.clear();
        this.pendingNetworkSections.clear();
        this.pendingNetworkFullChunks.clear();
        this.accessTouchedThisTick.clear();
        this.columns.clear();
        this.columnSections.clear();
        this.blockEntitiesBySection.clear();
        this.generationColumns.clear();
        this.structureColumns.clear();
        this.columnMetadata.clear();
        this.deferredWriteBus.clear();
        this.generationDriver.cancelAll();
        this.generationColumnPins.clear();
        synchronized (this.generatedAccessLock) {
            this.pendingGeneratedAccess.clear();
            this.completedGeneratedAccess.clear();
        }
        this.generatedSections.clear();
        this.generatedSectionLifecycle.clear();
        this.clearGeneratedFeatureSections();
        this.pendingRebuildsByChunk.clear();
        this.store.clear();
        this.sectionMap = new SectionMap();
        this.distanceManager = new SectionDistanceManager(this.sectionMap);
        this.randomTickSectionYs.set(new int[0]);
        this.tickCount = 0L;
        this.sectionTickOrder = 0L;
        this.lastTickNanos = 0L;
        this.randomTickCalls = 0L;
        this.randomTickSections = 0L;
        synchronized (this.generatedAccessLock) {
            this.generationAccessRequests = 0L;
            this.generationActiveViewRequests = 0L;
            this.generationDeduplicatedRequests = 0L;
        }
    }

    private void attachAccess(SectionHolder holder) {
        long pos = holder.getPos();
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column == null) {
            this.store.getOrCreate(pos, SectionStatus.EMPTY);
            return;
        }

        if (this.isActive(pos)) {
            this.materializeSection(pos);
        }

        LevelChunkSection generated = isBlockMaterializationEnabled()
                ? this.generatedSectionAtFeatures(pos)
                : null;
        if (generated != null) {
            this.markGeneratedFeatureSection(pos);
            this.materializeSection(pos);
            SectionData generatedData = this.store.get(pos);
            if (!this.generatedSectionLifecycle.isFull(pos)
                    || generatedData == null
                    || !(generatedData.getAccess() instanceof VanillaSectionAccess generatedAccess)
                    || generatedAccess.getSection() != generated) {
                return;
            }

            if (holder.getSectionIfPresent() != generatedAccess) {
                holder.setFuture(
                        SectionStatus.FULL,
                        CompletableFuture.completedFuture(SectionResult.of(generatedAccess)));
            }
            holder.setPersistedStatus(SectionStatus.FULL);
            return;
        }

        LevelChunkSection section = column.getSection(SectionPosKey.y(pos));
        if (section == null) {
            this.store.getOrCreate(pos, SectionStatus.EMPTY);
            return;
        }

        SectionData data = this.store.get(pos);
        if (data == null) {
            data = this.store.load(pos);
        }

        SectionAccess access;
        if (data != null) {
            data.setStatus(SectionStatus.FULL);
        }

        if (data != null && data.getAccess() instanceof VanillaSectionAccess existing) {
            access = existing;
        } else if (data != null && data.getSection() != null) {
            access = new VanillaSectionAccess(pos, data.getSection());
        } else {
            access = new VanillaSectionAccess(pos, section);
            if (data == null) {
                data = new SectionData(pos, SectionStatus.FULL, access);
                this.store.put(data);
            }
        }

        if (holder.getSectionIfPresent() != access) {
            holder.setFuture(SectionStatus.FULL, CompletableFuture.completedFuture(SectionResult.of(access)));
        }
        holder.setPersistedStatus(SectionStatus.FULL);
        this.applyPendingLateWrites(pos);
    }

    private void onSectionUnloaded(SectionHolder holder) {
        long pos = holder.getPos();
        this.deactivateSection(pos);
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column == null) {
            this.store.remove(pos);
            return;
        }

        if (this.isSectionMaterialized(pos, column)) {
            this.dematerializeSection(pos);
        }
    }

    private void deactivateSection(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        if (this.activeCounts.remove(pos) != null) {
            this.removeChunkEntry(this.activeByChunk, chunkKey, pos);
            this.queueVisibility(pos, Visibility.HIDDEN);
        }
        this.removeChunkEntry(this.blockTickingByChunk, chunkKey, pos);
    }

    private void reextractPendingChunks(long startNanos, long budgetNanos) {
        if (this.chunksNeedingReextraction.isEmpty()) {
            return;
        }

        Iterator<Long> iterator = this.chunksNeedingReextraction.iterator();
        do {
            if (!iterator.hasNext()) {
                break;
            }

            long chunkKey = iterator.next();
            iterator.remove();
            ColumnStore column = this.columns.get(chunkKey);
            if (column != null) {
                this.extractInactiveSections(column.getChunk());
            }
        } while (iterator.hasNext() && System.nanoTime() - startNanos < budgetNanos);
    }

    private void extractPendingChunkEntities(long startNanos, long budgetNanos) {
        if (this.chunksNeedingEntityExtraction.isEmpty()) {
            return;
        }

        int examined = 0;
        Iterator<Long> iterator = this.chunksNeedingEntityExtraction.iterator();
        while (iterator.hasNext() && examined < MAX_ENTITY_EXTRACTION_CHUNKS_PER_TICK) {
            if (System.nanoTime() - startNanos >= budgetNanos) {
                break;
            }

            long chunkKey = iterator.next();
            examined++;
            if (!this.columns.containsKey(chunkKey)) {
                iterator.remove();
                continue;
            }

            if (!SectionEntityBridge.areEntitiesLoaded(this.level, chunkKey)) {
                SectionEntityBridge.queueChunkEntityLoad(this.level, chunkKey);
                continue;
            }

            iterator.remove();
            SectionEntityBridge.extractInactiveEntities(this.level, chunkKey, this::isActive, this.store);
        }
    }

    /**
     * Production stage runner for the section scheduler. It only uses a column that is already
     * loaded, runs the vanilla section pipeline to the requested status, and publishes the result
     * into the generated window at CARVERS/FEATURES. The scheduler remains the owner of pins,
     * retries, and cancellation.
     */
    public CompletableFuture<SectionGenerationExecutor.SectionGenerationResult>
            runScheduledGenerationStage(SectionGenerationRun run) {
        return this.completeScheduledGenerationStage(run, null, null, null);
    }

    /**
     * Same production runner with an explicit generator/random state/final-state source. This is
     * used by integration tests because the GameTest level uses a flat generator while the
     * pipeline fixtures construct an overworld noise generator.
     */
    public CompletableFuture<SectionGenerationExecutor.SectionGenerationResult>
            runScheduledGenerationStage(
                    SectionGenerationRun run,
                    NoiseBasedChunkGenerator generator,
                    RandomState randomState,
                    VanillaSectionFinalStateSource finalStateSource) {
        return this.completeScheduledGenerationStage(
                run,
                Objects.requireNonNull(generator, "generator"),
                Objects.requireNonNull(randomState, "randomState"),
                Objects.requireNonNull(finalStateSource, "finalStateSource"));
    }

    private CompletableFuture<SectionGenerationExecutor.SectionGenerationResult>
            completeScheduledGenerationStage(
                    SectionGenerationRun run,
                    @Nullable NoiseBasedChunkGenerator generator,
                    @Nullable RandomState randomState,
                    @Nullable VanillaSectionFinalStateSource finalStateSource) {
        try {
            return CompletableFuture.completedFuture(this.executeScheduledGenerationStage(
                    run,
                    generator,
                    randomState,
                    finalStateSource));
        } catch (RuntimeException exception) {
            return CompletableFuture.failedFuture(exception);
        }
    }

    private SectionGenerationExecutor.SectionGenerationResult executeScheduledGenerationStage(
            SectionGenerationRun run,
            @Nullable NoiseBasedChunkGenerator generator,
            @Nullable RandomState randomState,
            @Nullable VanillaSectionFinalStateSource finalStateSource) {
        long sectionPos = run.sectionPos();
        int sectionY = SectionPosKey.y(sectionPos);
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(sectionPos));

        SectionStatus targetStatus = run.targetStatus();
        if (targetStatus.isOrAfter(SectionStatus.FULL)) {
            throw new IllegalArgumentException(
                    "The production section runner supports at most FEATURES, got " + targetStatus);
        }

        VanillaSectionGenerationSession session;
        if (column == null) {
            if (generator != null || finalStateSource != null) {
                return deferredScheduledGeneration(
                        run,
                        run.fromStatus(),
                        "column is not loaded for section " + formatPos(sectionPos),
                        1);
            }
            session = VanillaSectionGenerationSession.createFresh(
                    this.level,
                    new ChunkPos(SectionPosKey.x(sectionPos), SectionPosKey.z(sectionPos)),
                    sectionY);
        } else {
            LevelChunk chunk = column.getChunk();
            if (sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
                return outOfColumnSectionResult(run);
            }

            if (generator == null && finalStateSource == null) {
                session = VanillaSectionGenerationSession.create(this.level, chunk, sectionY);
            } else {
                session = VanillaSectionGenerationSession.create(
                        this.level,
                        chunk,
                        sectionY,
                        Objects.requireNonNull(generator, "generator"),
                        Objects.requireNonNull(randomState, "randomState"),
                        Objects.requireNonNull(finalStateSource, "finalStateSource"));
            }
        }

        SectionStatus fromStatus = run.fromStatus();
        SectionStatus effectiveFrom = fromStatus;
        if (fromStatus.isOrAfter(SectionStatus.NOISE)) {
            LevelChunkSection seed = this.generatedSections.getSection(
                    SectionPos.of(sectionPos),
                    fromStatus);
            if (seed == null) {
                effectiveFrom = SectionStatus.EMPTY;
            } else {
                session.replaceTargetSection(seed);
                session.resumeFrom(fromStatus);
            }
        } else if (fromStatus.isAfter(SectionStatus.EMPTY)) {
            session.resumeFrom(fromStatus);
        }

        VanillaSectionGenerationPipeline.VanillaSectionGenerationResult generated =
                new VanillaSectionGenerationPipeline().generate(session, effectiveFrom, targetStatus);
        SectionGenerationExecutor.SectionGenerationResult result =
                mapScheduledDeferral(session, generated.execution());
        if (session.featuresDeferred()) {
            this.ensureFeatureDependencySections(session, sectionPos);
        }
        SectionStatus achieved = lastCompletedStatus(result, effectiveFrom);
        if (achieved.isOrAfter(SectionStatus.CARVERS) && achieved.isBefore(SectionStatus.FULL)) {
            if (!this.generatedSections.publish(
                    SectionPos.of(sectionPos),
                    session.targetSection(),
                    achieved)) {
                throw new IllegalStateException("Generated-section window rejected publication for "
                        + formatPos(sectionPos));
            }
            if (achieved.isOrAfter(SectionStatus.FEATURES)) {
                this.applyPendingLateWrites(sectionPos);
            }
        }

        return result;
    }

    /**
     * A FEATURES read can need final state from another section of the same column or from a
     * neighbouring column. Request exactly those missing sections as explicit generated access;
     * the deferred task then retries against real stored/generated data instead of spinning
     * forever. The target section itself is never requested again.
     */
    private void ensureFeatureDependencySections(
            VanillaSectionGenerationSession session,
            long targetSectionPos) {
        for (SectionPos dependency : session.featureMissingSections()) {
            long pos = dependency.asLong();
            if (pos == targetSectionPos
                    || this.hasGeneratedFeaturesSection(pos)
                    || this.store.get(pos) != null) {
                continue;
            }
            this.requestGeneratedAccess(pos, GenerationTrigger.ACCESS);
        }

        for (ChunkPos column : session.featureMissingColumns()) {
            long pos = SectionPos.asLong(
                    column.x,
                    SectionPos.y(targetSectionPos),
                    column.z);
            if (pos == targetSectionPos
                    || this.hasGeneratedFeaturesSection(pos)
                    || this.store.get(pos) != null) {
                continue;
            }
            this.requestGeneratedAccess(pos, GenerationTrigger.ACCESS);
        }
    }

    private static SectionGenerationExecutor.SectionGenerationResult outOfColumnSectionResult(
            SectionGenerationRun run) {
        return new SectionGenerationExecutor.SectionGenerationResult(
                run.sectionPos(),
                run.fromStatus(),
                run.targetStatus(),
                List.of(run.targetStatus()),
                run.access(),
                List.of(),
                null,
                null,
                0);
    }

    private static SectionGenerationExecutor.SectionGenerationResult deferredScheduledGeneration(
            SectionGenerationRun run,
            SectionStatus fromStatus,
            String reason,
            int missingDependencies) {
        return new SectionGenerationExecutor.SectionGenerationResult(
                run.sectionPos(),
                fromStatus,
                run.targetStatus(),
                List.of(),
                run.access(),
                List.of(),
                run.targetStatus(),
                reason,
                missingDependencies);
    }

    private static SectionGenerationExecutor.SectionGenerationResult mapScheduledDeferral(
            VanillaSectionGenerationSession session,
            SectionGenerationExecutor.SectionGenerationResult execution) {
        SectionStatus deferredStatus = null;
        String reason = null;
        int missingDependencies = 0;
        if (session.structureDeferred()) {
            deferredStatus = SectionStatus.STRUCTURE_REFERENCES;
            reason = session.structureDeferralReason();
            missingDependencies = session.structureMissingDependencyCount();
        } else if (session.featuresDeferred()) {
            deferredStatus = SectionStatus.FEATURES;
            reason = session.featureDeferralReason();
            missingDependencies = session.featureMissingDependencyCount();
        }

        if (deferredStatus == null) {
            return execution;
        }

        List<SectionStatus> completed = new ArrayList<>();
        for (SectionStatus status : execution.completedStatuses()) {
            if (status.isBefore(deferredStatus)) {
                completed.add(status);
            }
        }
        return new SectionGenerationExecutor.SectionGenerationResult(
                execution.centerSection(),
                execution.fromStatus(),
                execution.targetStatus(),
                List.copyOf(completed),
                execution.access(),
                execution.dependencyPositions(),
                deferredStatus,
                reason == null ? "section dependency unavailable" : reason,
                missingDependencies);
    }

    private static SectionStatus lastCompletedStatus(
            SectionGenerationExecutor.SectionGenerationResult result,
            SectionStatus fallback) {
        List<SectionStatus> completed = result.completedStatuses();
        return completed.isEmpty() ? fallback : completed.get(completed.size() - 1);
    }

    private final class RuntimeGenerationPins implements SectionGenerationPinListener {
        @Override
        public void pinColumn(long chunkKey) {
            SectionRuntime.this.generationColumnPins.put(
                    chunkKey,
                    SectionRuntime.this.generationColumnPins.get(chunkKey) + 1);
        }

        @Override
        public void releaseColumn(long chunkKey) {
            int remaining = SectionRuntime.this.generationColumnPins.get(chunkKey) - 1;
            if (remaining > 0) {
                SectionRuntime.this.generationColumnPins.put(chunkKey, remaining);
            } else {
                SectionRuntime.this.generationColumnPins.remove(chunkKey);
            }
        }

        @Override
        public void pinSection(long sectionPos) {
            SectionRuntime.this.generatedSections.retain(SectionPos.of(sectionPos));
        }

        @Override
        public void releaseSection(long sectionPos) {
            SectionRuntime.this.generatedSections.release(SectionPos.of(sectionPos));
        }

        @Override
        public void discardSection(long sectionPos) {
            SectionRuntime.this.discardCancelledGeneratedSection(sectionPos);
        }
    }

    private static boolean isBlockMaterializationEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get();
    }

    private static boolean isEntityMaterializationEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get();
    }

    private static boolean needsPostLoadProcessing(LevelChunk chunk) {
        if (!chunk.getUpgradeData().isEmpty() || !chunk.getBlockEntitiesPos().isEmpty()) {
            return true;
        }

        for (ShortList positions : chunk.getPostProcessing()) {
            if (positions != null && !positions.isEmpty()) {
                return true;
            }
        }

        return false;
    }

    public void indexBlockEntity(BlockPos pos) {
        long sectionPos = SectionPos.asLong(pos);
        this.blockEntitiesBySection
                .computeIfAbsent(sectionPos, ignored -> new LongOpenHashSet())
                .add(pos.asLong());
    }

    public void unindexBlockEntity(BlockPos pos) {
        long sectionPos = SectionPos.asLong(pos);
        LongOpenHashSet positions = this.blockEntitiesBySection.get(sectionPos);
        if (positions == null) {
            return;
        }

        positions.remove(pos.asLong());
        if (positions.isEmpty()) {
            this.blockEntitiesBySection.remove(sectionPos);
        }
    }

    private void clearBlockEntityIndex(long chunkKey) {
        LongIterator iterator = this.blockEntitiesBySection.keySet().iterator();
        while (iterator.hasNext()) {
            long sectionPos = iterator.nextLong();
            if (SectionPosKey.chunkKey(sectionPos) == chunkKey) {
                iterator.remove();
            }
        }
    }

    public Map<BlockPos, BlockEntity> blockEntitiesInLoadedSections(LevelChunk chunk) {
        ColumnSectionIndex index = this.columnSections.get(chunk.getPos().toLong());
        if (index == null) {
            return Map.of();
        }

        Map<BlockPos, BlockEntity> blockEntities = new HashMap<>();
        index.materializedSections().forEach(sectionPos -> {
            LongOpenHashSet positions = this.blockEntitiesBySection.get(sectionPos);
            if (positions == null) {
                return;
            }

            for (long packedPos : positions) {
                BlockPos blockPos = BlockPos.of(packedPos);
                BlockEntity blockEntity = ((ChunkAccessAccessor) chunk)
                        .maxy$getBlockEntitiesMap()
                        .get(blockPos);
                if (blockEntity != null && !blockEntity.isRemoved()) {
                    blockEntities.put(blockPos, blockEntity);
                }
            }
        });
        return blockEntities;
    }

    private Map<Long, Map<BlockPos, CompoundTag>> captureBlockEntitiesColumn(
            LevelChunk chunk,
            LongSet sectionPositions) {
        Map<Long, Map<BlockPos, CompoundTag>> buckets = new HashMap<>();
        for (long sectionPos : sectionPositions) {
            buckets.put(sectionPos, new HashMap<>());
        }

        List<BlockPos> extracted = new ArrayList<>();
        for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
            BlockPos blockPos = entry.getKey();
            long sectionPos = SectionPos.asLong(blockPos);
            if (!sectionPositions.contains(sectionPos)) {
                continue;
            }

            BlockEntity blockEntity = entry.getValue();
            if (blockEntity == null || blockEntity.isRemoved()) {
                continue;
            }

            buckets.get(sectionPos)
                    .put(blockPos.immutable(), blockEntity.saveWithFullMetadata(this.level.registryAccess()));
            extracted.add(blockPos.immutable());
        }

        for (BlockPos blockPos : extracted) {
            chunk.removeBlockEntity(blockPos);
            this.unindexBlockEntity(blockPos);
        }

        Iterator<Map.Entry<BlockPos, CompoundTag>> iterator =
                ((ChunkAccessAccessor) chunk).maxy$getPendingBlockEntities().entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlockPos, CompoundTag> entry = iterator.next();
            BlockPos blockPos = entry.getKey();
            long sectionPos = SectionPos.asLong(blockPos);
            if (!sectionPositions.contains(sectionPos)) {
                continue;
            }

            Map<BlockPos, CompoundTag> bucket = buckets.get(sectionPos);
            if (bucket != null && !bucket.containsKey(blockPos)) {
                bucket.put(blockPos.immutable(), entry.getValue().copy());
            }
            this.unindexBlockEntity(blockPos);
            iterator.remove();
        }

        return buckets;
    }

    private void applyCapturedBlockEntities(
            SectionData data,
            Map<BlockPos, CompoundTag> capturedBlockEntities) {
        for (Map.Entry<BlockPos, CompoundTag> entry : capturedBlockEntities.entrySet()) {
            data.putBlockEntity(entry.getKey(), entry.getValue());
        }
    }

    private void extractBlockEntities(LevelChunk chunk, long sectionPos, SectionData data) {
        List<BlockPos> extracted = new ArrayList<>();
        LongOpenHashSet indexed = this.blockEntitiesBySection.get(sectionPos);
        if (indexed != null) {
            for (long packedPos : indexed) {
                BlockPos blockPos = BlockPos.of(packedPos);
                BlockEntity blockEntity = ((ChunkAccessAccessor) chunk)
                        .maxy$getBlockEntitiesMap()
                        .get(blockPos);
                if (blockEntity == null || blockEntity.isRemoved()) {
                    continue;
                }

                data.putBlockEntity(
                        blockPos.immutable(),
                        blockEntity.saveWithFullMetadata(this.level.registryAccess()));
                extracted.add(blockPos.immutable());
            }
        }

        for (BlockPos blockPos : extracted) {
            chunk.removeBlockEntity(blockPos);
            this.unindexBlockEntity(blockPos);
        }

        Iterator<Map.Entry<BlockPos, CompoundTag>> iterator =
                ((ChunkAccessAccessor) chunk).maxy$getPendingBlockEntities().entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlockPos, CompoundTag> entry = iterator.next();
            BlockPos blockPos = entry.getKey();
            if (SectionPos.asLong(blockPos) != sectionPos) {
                continue;
            }

            if (!data.getBlockEntities().containsKey(blockPos)) {
                data.putBlockEntity(blockPos.immutable(), entry.getValue());
            }
            this.unindexBlockEntity(blockPos);
            iterator.remove();
        }
    }

    private void discardPendingBlockEntities(LevelChunk chunk, long sectionPos) {
        Iterator<Map.Entry<BlockPos, CompoundTag>> iterator =
                ((ChunkAccessAccessor) chunk).maxy$getPendingBlockEntities().entrySet().iterator();
        while (iterator.hasNext()) {
            BlockPos blockPos = iterator.next().getKey();
            if (SectionPos.asLong(blockPos) == sectionPos) {
                iterator.remove();
            }
        }
    }

    private void restoreBlockEntities(
            LevelChunk chunk,
            long sectionPos,
            LevelChunkSection section,
            SectionData data,
            boolean removeRestored) {
        if (!data.hasBlockEntities()) {
            return;
        }

        List<BlockPos> restored = new ArrayList<>();
        List<BlockPos> discarded = new ArrayList<>();
        for (Map.Entry<BlockPos, CompoundTag> entry : data.getBlockEntities().entrySet()) {
            BlockPos blockPos = entry.getKey();
            if (SectionPos.asLong(blockPos) != sectionPos) {
                continue;
            }

            BlockState state = section.getBlockState(
                    SectionPos.sectionRelative(blockPos.getX()),
                    SectionPos.sectionRelative(blockPos.getY()),
                    SectionPos.sectionRelative(blockPos.getZ()));
            if (!state.hasBlockEntity()) {
                discarded.add(blockPos);
                continue;
            }

            if (((ChunkAccessAccessor) chunk).maxy$getBlockEntitiesMap().containsKey(blockPos)) {
                restored.add(blockPos);
                continue;
            }

            BlockEntity blockEntity = createBlockEntity(blockPos, state, entry.getValue());
            if (blockEntity == null) {
                MaxYMod.LOGGER.debug(
                        "Discarding unrestorable block entity NBT at {} in section {}",
                        blockPos,
                        formatPos(sectionPos));
                discarded.add(blockPos);
                continue;
            }

            chunk.addAndRegisterBlockEntity(blockEntity);
            if (((ChunkAccessAccessor) chunk).maxy$getBlockEntitiesMap().containsKey(blockPos)) {
                restored.add(blockPos);
            } else {
                discarded.add(blockPos);
            }
        }

        for (BlockPos blockPos : discarded) {
            data.getBlockEntities().remove(blockPos);
        }

        if (removeRestored) {
            for (BlockPos blockPos : restored) {
                data.getBlockEntities().remove(blockPos);
            }
        }
    }

    private BlockEntity createBlockEntity(BlockPos blockPos, BlockState state, CompoundTag tag) {
        if ("DUMMY".equals(tag.getString("id"))) {
            return state.getBlock() instanceof EntityBlock entityBlock
                    ? entityBlock.newBlockEntity(blockPos, state)
                    : null;
        }

        return BlockEntity.loadStatic(blockPos, state, tag, this.level.registryAccess());
    }

    private static void mergeSections(LevelChunkSection target, LevelChunkSection source) {
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    BlockState state = source.getBlockState(x, y, z);
                    if (!state.isAir()) {
                        target.setBlockState(x, y, z, state);
                    }
                }
            }
        }
    }

    private LevelChunkSection createEmptySection() {
        return new LevelChunkSection(this.level.registryAccess().registryOrThrow(Registries.BIOME));
    }

    private void installSkyLightSources(LevelChunk chunk) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        SectionSkyLightSources sources = new SectionSkyLightSources(this.level, chunk);
        ((ChunkAccessAccessor) chunk).maxy$setSkyLightSources(sources);
        sources.fillFrom(chunk);
        this.queueSkyLightFlush(chunk);
    }

    private void onSkySectionLoaded(LevelChunk chunk, long pos) {
        if (((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources sources) {
            sources.onSectionLoaded(pos);
        }
    }

    private void onSkySectionUnloaded(LevelChunk chunk, long pos) {
        if (((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources sources) {
            sources.onSectionUnloaded(pos);
        }
    }

    private void queueSkyLightFlush(LevelChunk chunk) {
        this.pendingSkyLightChunks.add(chunk.getPos().toLong());
    }

    private void flushPendingSkyLight() {
        if (this.pendingSkyLightChunks.isEmpty()) {
            return;
        }

        LongOpenHashSet pending = new LongOpenHashSet(this.pendingSkyLightChunks);
        this.pendingSkyLightChunks.clear();
        for (LongIterator iterator = pending.longIterator(); iterator.hasNext();) {
            this.flushSkyLightChunk(iterator.nextLong());
        }
    }

    private void flushSkyLightChunk(long chunkKey) {
        ColumnStore column = this.columns.get(chunkKey);
        if (column == null) {
            return;
        }

        LevelChunk chunk = column.getChunk();
        if (!(((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources sources)) {
            return;
        }

        int minBuildHeight = this.level.getMinBuildHeight();
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        sources.drainDirtyColumns(index -> {
            int localX = index & 15;
            int localZ = index >> 4;
            int sourceY = sources.getLowestSourceY(localX, localZ);
            int checkY = Math.max(minBuildHeight, sourceY - 1);
            this.level.getChunkSource().getLightEngine().checkBlock(
                    new BlockPos(baseX + localX, checkY, baseZ + localZ));
        });
        if (sources.consumeFullPropagationRequest()) {
            this.level.getChunkSource().getLightEngine().propagateLightSources(chunk.getPos());
        }

        if (!this.hasMissingSkyLightData(chunk)) {
            this.skyLightRetryAtTick.remove(chunkKey);
            return;
        }

        this.enableMissingSkyLightSections(chunk);
        if (!this.hasMissingSkyLightData(chunk)) {
            this.skyLightRetryAtTick.remove(chunkKey);
            return;
        }

        int retryAt = this.skyLightRetryAtTick.getOrDefault(chunkKey, 0);
        if (this.tickCount < retryAt) {
            this.pendingSkyLightChunks.add(chunkKey);
            return;
        }

        int nextRetryAt = (int) Math.min(Integer.MAX_VALUE, this.tickCount + 20L);
        this.skyLightRetryAtTick.put(chunkKey, nextRetryAt);
        this.pendingSkyLightChunks.add(chunkKey);
    }

    private void enableMissingSkyLightSections(LevelChunk chunk) {
        LayerLightEventListener skyLight = this.level.getLightEngine().getLayerListener(LightLayer.SKY);
        if (skyLight == null) {
            return;
        }

        ColumnSectionIndex columnIndex = this.columnSections.get(chunk.getPos().toLong());
        if (columnIndex == null) {
            return;
        }

        columnIndex.materializedSections().forEach(pos -> {
            int sectionY = SectionPos.y(pos);
            int index = chunk.getSectionIndexFromSectionY(sectionY);
            if (index < 0) {
                return;
            }
            LevelChunkSection section = chunk.getSection(index);
            if (section == null || section.hasOnlyAir()) {
                return;
            }

            SectionPos sectionPos = SectionPos.of(pos);
            if (skyLight.getDataLayerData(sectionPos) == null) {
                this.lightLifecycle.onSectionLoaded(pos, chunk, section);
            }
        });
    }

    private boolean hasMissingSkyLightData(LevelChunk chunk) {
        if (!this.level.dimensionType().hasSkyLight()) {
            return false;
        }

        LayerLightEventListener skyLight = this.level.getLightEngine().getLayerListener(LightLayer.SKY);
        if (skyLight == null) {
            return false;
        }

        BitSet loadedSections = this.snapshotLoadedSections(chunk);
        for (int index = loadedSections.nextSetBit(0);
                index >= 0;
                index = loadedSections.nextSetBit(index + 1)) {
            LevelChunkSection section = chunk.getSection(index);
            if (section == null || section.hasOnlyAir()) {
                continue;
            }

            int sectionY = chunk.getSectionYFromSectionIndex(index);
            if (skyLight.getDataLayerData(SectionPos.of(chunk.getPos(), sectionY)) == null) {
                return true;
            }
        }

        return false;
    }

    private static LevelChunkSection[] sectionsOf(ChunkAccess chunk) {
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }

    private static int sectionIndex(ChunkAccess chunk, int sectionY) {
        if (sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
            return -1;
        }

        int index = chunk.getSectionIndexFromSectionY(sectionY);
        return index >= 0 && index < chunk.getSectionsCount() ? index : -1;
    }

    private static String formatPos(long pos) {
        return "(" + SectionPosKey.x(pos) + ", " + SectionPosKey.y(pos) + ", " + SectionPosKey.z(pos) + ")";
    }

    public record LoadProof(
            int sectionsCount,
            int maxActiveSectionsPerColumn,
            int columnsAtCapacity,
            int activeColumns) {
    }

    public record SectionStats(
            int columns,
            int activeSections,
            int holders,
            int visibleHolders,
            int pendingUnloads,
            int storeSections,
            int storeChunks,
            int players,
            int forcedViews,
            int tickets,
            long tickCount,
            long lastTickNanos,
            long randomTickCalls,
            long randomTickSections) {
    }
}
