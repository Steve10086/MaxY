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
import com.maxy.section.generation.WriteProvenance;
import com.maxy.section.generation.GenerationDeadlockReport;
import com.maxy.section.generation.GenerationTimings;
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
import com.maxy.section.store.CarverSnapshotStorage;
import com.maxy.section.store.ColumnStore;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionStore;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.Util;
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
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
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
    /**
     * Only freshly generated sections are batched per column. Every packet is a full
     * {@code ClientboundLevelChunkWithLightPacket} carrying the whole column's light and the client
     * re-meshes the column plus neighbours for each one, so a column that is still generating sends
     * once it collected {@code max(1, viewDistance / 2)} generated sections ("tickets"), once it
     * has no generation request left, or after {@link #NETWORK_MAX_DELAY_TICKS}. Every other change
     * (stored sections loading, unloading, block changes) is sent on the next flush.
     */
    private static final int NETWORK_MAX_DELAY_TICKS = 20;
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
    // Neighbour columns with an outstanding STRUCTURE_REFERENCES request (server thread only).
    private final LongOpenHashSet structureColumnRequests = new LongOpenHashSet();
    @Nullable
    private volatile String noiseRangeViolation;
    @Nullable
    private static volatile String pendingCrash;
    // World writes (vanilla setBlock: portals, the End podium, commands) into sections that are not
    // generated yet, replayed once the section is loaded so generation does not swallow them.
    private final Long2ObjectOpenHashMap<java.util.LinkedHashMap<BlockPos, BlockState>> pendingWorldWrites =
            new Long2ObjectOpenHashMap<>();
    private static final net.minecraft.server.level.TicketType<ChunkPos> STRUCTURE_COLUMN_TICKET =
            net.minecraft.server.level.TicketType.create(
                    "maxy_structure_column", java.util.Comparator.comparingLong(ChunkPos::toLong));
    private final ColumnMetadataStore columnMetadata;
    /** Null when section persistence is disabled: CARVERS snapshots are then not persisted either. */
    @Nullable
    private final CarverSnapshotStorage carverSnapshots;
    /** Columns whose CARVERS record this session has written or restored (so it may need deleting). */
    private final LongOpenHashSet carverRecordColumns = new LongOpenHashSet();
    private final VanillaSectionDeferredWriteBus deferredWriteBus;
    private final VanillaSectionGeneratedWindow generatedSections;
    // Diagnostics only (/maxy gen dump): what each section's last deferral was blocked on.
    private final Long2ObjectOpenHashMap<GenerationDeadlockReport.Deferral> generationDeferrals =
            new Long2ObjectOpenHashMap<>();
    // Block entity NBT produced by FEATURES, installed when the generated section materializes.
    private final Long2ObjectOpenHashMap<Map<BlockPos, CompoundTag>> generatedBlockEntities =
            new Long2ObjectOpenHashMap<>();
    // ponytail: kept in memory until the column unloads; a routed write arriving after a reload
    // is applied without the priority check (rare: the source neighbour generated much later).
    private final Long2ObjectOpenHashMap<WriteProvenance> writeProvenance = new Long2ObjectOpenHashMap<>();
    // FEATURES results pinned in the window from request completion until the section is FULL in
    // its chunk. The request's reservation ends when its future completes, but materialization
    // runs later; without this pin a full window evicted finished sections before they were
    // installed, throwing the work away and regenerating them.
    private final LongOpenHashSet awaitingMaterialization = new LongOpenHashSet();
    // Columns whose metadata was (re)created off the server thread; their cached generation
    // context is dropped at the next tick.
    // Diagnostics: when each column's vanilla NOISE step started (COLUMN_LATENCY).
    private final java.util.concurrent.ConcurrentHashMap<Long, Long> columnNoiseStart =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentLinkedQueue<Long> staleGenerationColumns =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    // Server-thread halves of worker-run stages (FEATURES + publication). Drained inside the
    // generation budget in tickGeneration, unlike server tasks, which run unbounded between ticks.
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> generationFinishes =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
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
    private final Long2LongOpenHashMap pendingNetworkFirstTick = new Long2LongOpenHashMap();
    private final Long2IntOpenHashMap pendingNetworkTickets = new Long2IntOpenHashMap();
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
        this.carverSnapshots = this.store.getStorage() == null || !carverPersistenceEnabled()
                ? null
                : createCarverSnapshotStorage(level);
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
        this.generatedSections = new VanillaSectionGeneratedWindow(Config.SECTION_GENERATION_WINDOW_CAPACITY.get());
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
    private static CarverSnapshotStorage createCarverSnapshotStorage(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (server == null || level.registryAccess() == null) {
            return null;
        }
        try {
            return new CarverSnapshotStorage(
                    server.getWorldPath(LevelResource.ROOT),
                    level.dimension(),
                    level.registryAccess().registryOrThrow(Registries.BIOME));
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn(
                    "Failed to attach MaxY carver snapshot storage for dimension {}; snapshots are not persisted",
                    level.dimension().location(),
                    exception);
            return null;
        }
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
        SectionRuntime runtime = RUNTIMES.computeIfAbsent(level, key -> new SectionRuntime(level));
        if (SectionWorldgenEntry.isManaged(level)) {
            raisePlayerTicketThrottle(level, Config.MANAGED_COLUMN_LOAD_CONCURRENCY.get());
            // All dimensions load at server start, so an over-limit dimension must not crash here
            // (the world could never be opened again): the crash comes when a player enters it or
            // generation is requested there, before anything is generated.
            runtime.noiseRangeViolation = noiseRangeViolation(level);
            if (runtime.noiseRangeViolation != null) {
                MaxYMod.LOGGER.error(runtime.noiseRangeViolation);
            }
        }
    }

    /**
     * Managed dimensions evaluate the generator's noise over its whole noise range per column
     * (heightmaps and the NOISE profile). Above {@link com.maxy.api.MaxYApi#MAX_FULL_EVALUATION_NOISE_HEIGHT}
     * blocks that is refused unless the generator declares a {@link com.maxy.api.ColumnNoiseWindow}
     * (whose size is checked per column).
     */
    @Nullable
    private static String noiseRangeViolation(ServerLevel level) {
        if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator generator)
                || com.maxy.api.MaxYApi.columnNoiseWindow(generator) != null) {
            return null;
        }
        int height = generator.generatorSettings().value().noiseSettings().clampToHeightAccessor(level).height();
        if (height <= com.maxy.api.MaxYApi.MAX_FULL_EVALUATION_NOISE_HEIGHT) {
            return null;
        }
        return "MaxY: dimension " + level.dimension().location() + " has a noise range of " + height
                + " blocks; MaxY evaluates at most " + com.maxy.api.MaxYApi.MAX_FULL_EVALUATION_NOISE_HEIGHT
                + " per column without a ColumnNoiseWindow for its noise settings"
                + " (com.maxy.api.MaxYApi.registerColumnNoiseWindow). Generation there is refused.";
    }

    /** The noise-range violation of this dimension, or null when it may generate. */
    @Nullable
    public String noiseRangeViolation() {
        return this.noiseRangeViolation;
    }

    /**
     * Crashes the server on its next tick with {@code message}. Thrown from a server tick handler
     * so it reaches MinecraftServer's crash handling (a command or task would swallow it), whose
     * shutdown then saves players where they are.
     */
    public static void requestCrash(String message) {
        if (pendingCrash == null) {
            pendingCrash = message;
        }
    }

    /** Removes and returns a requested crash; GameTests that provoke one on purpose. */
    @Nullable
    public static String takeRequestedCrash() {
        String message = pendingCrash;
        pendingCrash = null;
        return message;
    }

    public static void crashIfRequested() {
        String message = pendingCrash;
        if (message != null) {
            pendingCrash = null;
            throw new net.minecraft.ReportedException(net.minecraft.CrashReport.forThrowable(
                    new IllegalStateException(message), "MaxY generator noise range limit"));
        }
    }

    /**
     * Vanilla's {@code DistanceManager} lets only 4 player chunk loads be pending at once, each
     * slot released when its chunk becomes entity-ticking. For a managed dimension that throttle,
     * not section generation, paced column loading (~16 columns/s, generation idle). Only the
     * limit changes; vanilla's queue, ordering and release logic are untouched, and other
     * dimensions keep 4.
     */
    private static void raisePlayerTicketThrottle(ServerLevel level, int maxTasks) {
        net.minecraft.server.level.DistanceManager distanceManager =
                ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        net.minecraft.server.level.ChunkTaskPriorityQueueSorter throttler =
                ((com.maxy.mixin.TicketThrottlerAccessor) distanceManager).maxy$ticketThrottler();
        for (net.minecraft.server.level.ChunkTaskPriorityQueue<?> queue :
                ((com.maxy.mixin.ChunkTaskPriorityQueueSorterAccessor) throttler).maxy$queues().values()) {
            ((com.maxy.mixin.ChunkTaskPriorityQueueAccessor) queue).maxy$setMaxTasks(maxTasks);
        }
        MaxYMod.LOGGER.info("MaxY: player chunk-load throttle for {} raised to {}", level.dimension().location(), maxTasks);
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

        this.requestStructureColumn(pos);
        // The caller keeps the section deferred; it is retried when the request completes.
        return null;
    }

    /**
     * Brings a neighbour column to STRUCTURE_REFERENCES without blocking the server thread.
     * A blocking getChunk here waited for the column's whole structure-start neighbourhood (17x17
     * columns) behind the worldgen backlog and froze the server for tens of seconds. Like vanilla's
     * async chunk consumers, a ticket holds the column while its future completes (getChunkFuture's
     * own UNKNOWN ticket expires after one tick).
     */
    private void requestStructureColumn(ChunkPos pos) {
        long chunkKey = pos.toLong();
        if (!this.level.getServer().isSameThread() || !this.structureColumnRequests.add(chunkKey)) {
            return;
        }
        int ticketLevel = net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_REFERENCES);
        net.minecraft.server.level.DistanceManager distanceManager =
                ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) this.level.getChunkSource()).maxy$distanceManager();
        distanceManager.addTicket(STRUCTURE_COLUMN_TICKET, pos, ticketLevel, pos);
        this.level.getChunkSource()
                .getChunkFuture(pos.x, pos.z, ChunkStatus.STRUCTURE_REFERENCES, true)
                .whenCompleteAsync((result, error) -> {
                    distanceManager.removeTicket(STRUCTURE_COLUMN_TICKET, pos, ticketLevel, pos);
                    this.structureColumnRequests.remove(chunkKey);
                    ChunkAccess chunk = error == null && result != null && result.isSuccess() ? result.orElse(null) : null;
                    if (chunk == null) {
                        // Retried by the deferred section's next attempt.
                        MaxYMod.LOGGER.debug("Structure column {} unavailable", pos, error);
                        return;
                    }
                    this.structureColumns.put(chunkKey, VanillaSectionStructureIndex.ColumnStructureData.from(chunk));
                    this.generationDriver.notifyColumnAvailable(chunkKey);
                // Server thread, in MaxY's own finish queue: a blocking read's pump (generateNow)
                // drains it too, but not the server's task queue.
                }, this.generationFinishes::add);
    }

    @Nullable
    public ColumnMetadata peekColumnMetadata(long chunkKey) {
        return this.columnMetadata.get(chunkKey);
    }

    /**
     * The column's metadata from memory, or read from its saved record (kept in memory until the
     * column unloads); null when the column has none. Never generates metadata.
     */
    @Nullable
    public ColumnMetadata loadColumnMetadata(long chunkKey) {
        try {
            return this.columnMetadata.load(chunkKey);
        } catch (RuntimeException failure) {
            MaxYMod.LOGGER.warn("MaxY: could not read the column metadata of {}", new ChunkPos(chunkKey), failure);
            return null;
        }
    }

    /**
     * Creates the 2D column metadata at the column-generation boundary and persists it. This is
     * the only place allowed to produce a missing metadata snapshot; section stages only read it.
     */
    public ColumnMetadata initializeColumnMetadata(long chunkKey) {
        if (this.noiseRangeViolation != null) {
            requestCrash(this.noiseRangeViolation);
            throw new ColumnMetadataUnavailableException(chunkKey, this.noiseRangeViolation);
        }
        ColumnMetadata existing = this.columnMetadata.get(chunkKey);
        if (existing != null && !this.needsNoiseProfile(existing)) {
            return existing;
        }

        if (existing == null) {
            ColumnMetadata loaded = this.columnMetadata.load(chunkKey);
            if (loaded != null && !this.needsNoiseProfile(loaded)) {
                return loaded;
            }
        }

        // Either a fresh column or a record written before the NOISE-stage profile existed. This
        // is still the column-initialization boundary (section stages never get here), so it is
        // the one place allowed to (re)create the snapshot.
        ChunkPos columnPos = new ChunkPos(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey));
        ColumnMetadata generated = ColumnMetadata.generate(this.level, columnPos);
        if (!this.columnMetadata.save(generated)) {
            throw new ColumnMetadataUnavailableException(
                    chunkKey, "failed to persist column metadata during column initialization");
        }
        // A generation context built from the stale record would keep serving it.
        this.generationColumns.remove(chunkKey);
        return generated;
    }

    private boolean needsNoiseProfile(ColumnMetadata metadata) {
        return metadata.noiseProfile() == null
                && this.level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator;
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

    /**
     * Vanilla NOISE chunk step for a managed level: prepares the column metadata like vanilla's
     * {@code fillFromNoise} prepares a chunk, on {@code Util.backgroundExecutor} with a
     * region-scoped structure manager, and completes the step when it is stored. Sampling inline
     * here ran ~43 ms per column on the step's thread and capped column loading at ~18 columns/s.
     */
    public static CompletableFuture<Void> prepareColumnMetadataForGeneration(
            ServerLevel level,
            ChunkPos columnPos,
            net.minecraft.world.level.StructureManager regionStructures) {
        SectionRuntime runtime = RUNTIMES.get(level);
        if (runtime == null) {
            throw new ColumnMetadataUnavailableException(
                    columnPos.toLong(), "no MaxY runtime is registered for the level");
        }
        long chunkKey = columnPos.toLong();
        if (runtime.noiseRangeViolation != null) {
            requestCrash(runtime.noiseRangeViolation);
            return CompletableFuture.failedFuture(
                    new ColumnMetadataUnavailableException(chunkKey, runtime.noiseRangeViolation));
        }
        runtime.columnNoiseStart.putIfAbsent(chunkKey, System.nanoTime());
        ColumnMetadata existing = runtime.columnMetadata.get(chunkKey);
        if (existing == null) {
            existing = runtime.columnMetadata.load(chunkKey);
        }
        if (existing != null && !runtime.needsNoiseProfile(existing)) {
            return CompletableFuture.completedFuture(null);
        }
        net.minecraft.world.level.chunk.ChunkGenerator generator = level.getChunkSource().getGenerator();
        RandomState randomState = level.getChunkSource().randomState();
        return CompletableFuture.supplyAsync(
                        Util.wrapThreadWithTaskName("maxy_column_metadata", () ->
                                ColumnMetadata.generate(level, columnPos, generator, randomState, regionStructures)),
                        Util.backgroundExecutor())
                .thenAccept(generated -> {
                    runtime.columnMetadata.saveAsync(generated);
                    // generationColumns is server-thread state; drop a stale context there.
                    runtime.staleGenerationColumns.add(chunkKey);
                });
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

    /**
     * Diagnostics: classifies every deferred generation task (cycle / orphan / waiting / satisfied)
     * against the FEATURES final-state source. Also prunes deferral records of retired tasks.
     */
    /** One-line generation progress, sampled over time to measure how long a view takes to fill. */
    public String generationProgress() {
        long generated = 0;
        for (LongOpenHashSet sections : this.generatedFeatureSectionsByChunk.values()) {
            generated += sections.size();
        }
        int pending;
        synchronized (this.generatedAccessLock) {
            pending = this.pendingGeneratedAccess.size();
        }
        return "Progress: tick=" + this.tickCount + " columns=" + this.columns.size()
                + " generatedSections=" + generated + " pendingRequests=" + pending
                + " admissionPending=" + this.generationDriver.scheduler().pendingAdmissionCount()
                + " inFlight=" + this.generationDriver.scheduler().inFlightCount();
    }

    public List<String> generationDiagnostics() {
        List<SectionGenerationScheduler.TaskSnapshot> tasks = this.generationDriver.scheduler().snapshot();
        LongOpenHashSet deferredPositions = new LongOpenHashSet();
        for (SectionGenerationScheduler.TaskSnapshot task : tasks) {
            if ("DEFERRED".equals(task.state())) {
                deferredPositions.add(task.pos());
            }
        }
        this.generationDeferrals.keySet().removeIf(pos -> !deferredPositions.contains(pos));

        VanillaSectionFinalStateSource source = VanillaSectionFinalStateSource.loadedColumns(this.level);
        SectionGenerationScheduler scheduler = this.generationDriver.scheduler();
        List<String> lines = new ArrayList<>(GenerationDeadlockReport.build(
                tasks,
                this.generationDeferrals,
                this.generatedSections.metrics(),
                new GenerationDeadlockReport.Availability() {
                    @Override
                    public boolean hasFinalSection(long sectionPos) {
                        return source.hasFinalSection(SectionPos.of(sectionPos));
                    }

                    @Override
                    public boolean hasFinalColumn(long chunkKey) {
                        return source.hasFinalColumn(new ChunkPos(chunkKey));
                    }
                }));
        lines.addAll(1, this.windowCensus(tasks));
        long requests;
        synchronized (this.generatedAccessLock) {
            requests = this.generationAccessRequests + this.generationActiveViewRequests;
        }
        lines.add(1, "Columns loaded=" + this.columns.size() + " section holders=" + this.sectionMap.size()
                + " generation requests issued=" + requests);
        lines.add(1, "Server-thread finishes queued=" + this.generationFinishes.size()
                + " in-flight worker stages=" + scheduler.inFlightCount());
        lines.add(1, "Admission: pending=" + scheduler.pendingAdmissionCount()
                + " blockedAttempts=" + scheduler.blockedAdmissionCount()
                + "; window protected=" + this.generatedSections.protectedSlotCount()
                + " reservedPositions=" + this.generatedSections.reservedPositionCount()
                + " reservedAbsent=" + this.generatedSections.reservedAbsentCount());
        return lines;
    }

    /**
     * Who holds each window slot: entries by status/protection, and for every reserved position the
     * state of the scheduler task that will publish it. A reservation whose position has no live
     * task, or only a completed one, is held by nothing that can still make progress.
     */
    private List<String> windowCensus(List<SectionGenerationScheduler.TaskSnapshot> tasks) {
        LongOpenHashSet reserved = new LongOpenHashSet();
        Map<String, Integer> entries = this.generatedSections.census(reserved);
        Long2ObjectOpenHashMap<String> furthestState = new Long2ObjectOpenHashMap<>();
        for (SectionGenerationScheduler.TaskSnapshot task : tasks) {
            if (!"COMPLETED".equals(task.state()) || !furthestState.containsKey(task.pos())) {
                furthestState.put(task.pos(), task.state() + ":" + task.targetStatus());
            }
        }
        Map<String, Integer> reservedBy = new java.util.TreeMap<>();
        int noTask = 0;
        List<String> noTaskExamples = new ArrayList<>();
        for (long pos : reserved) {
            String state = furthestState.get(pos);
            if (state == null) {
                noTask++;
                if (noTaskExamples.size() < 5) {
                    noTaskExamples.add(formatPos(pos) + (this.generatedSections.status(SectionPos.of(pos)) == null
                            ? "[absent]" : "[" + this.generatedSections.status(SectionPos.of(pos)) + "]"));
                }
            } else {
                reservedBy.merge(state, 1, Integer::sum);
            }
        }
        int awaiting;
        synchronized (this.generatedAccessLock) {
            awaiting = this.awaitingMaterialization.size();
        }
        List<String> lines = new ArrayList<>();
        lines.add("Window entries by status/protection (R reserved, P pinned, D discard pending): " + entries);
        lines.add("Reserved positions by owning task (state:target): " + reservedBy
                + "; with no live task=" + noTask + " " + noTaskExamples);
        lines.add("Pinned awaiting materialization=" + awaiting
                + "; evictions of still-demanded entries=" + this.generatedSections.evictedDemandedCount());
        return lines;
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
        long chunkKey = chunkPos.toLong();
        LongOpenHashSet inColumn = new LongOpenHashSet();
        synchronized (this.generatedAccessLock) {
            for (long pos : this.awaitingMaterialization) {
                if (SectionPosKey.chunkKey(pos) == chunkKey) {
                    inColumn.add(pos);
                }
            }
        }
        inColumn.forEach(this::releaseAwaitingMaterialization);
        return this.generatedSections.discardColumn(chunkPos);
    }

    private void discardGeneratedSection(long sectionPos) {
        this.releaseAwaitingMaterialization(sectionPos);
        this.generatedBlockEntities.remove(sectionPos);
        this.writeProvenance.remove(sectionPos);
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
        this.deferredWriteBus.discardColumn(chunkPos, this.level.getMinSection(), this.level.getMaxSection());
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
        return this.ensureSectionAccess(pos, status, false);
    }

    /** {@code outsideViews}: a blocking read (generateNow) may reach sections no view covers. */
    private SectionAccessResult ensureSectionAccess(long pos, FullSectionStatus status, boolean outsideViews) {
        Objects.requireNonNull(status, "status");
        if (status == FullSectionStatus.INACCESSIBLE) {
            throw new IllegalArgumentException("ensureSection only supports loadable statuses");
        }

        SectionHolder existing = this.sectionMap.getSection(pos);
        if (!this.level.players().isEmpty() && !this.isWithinAnyView(pos) && !this.isForcedChunk(pos)
                && !outsideViews) {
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

    // Generate-on-read scope (server thread only), see generatingReads.
    private static int generateOnReadDepth;
    private static int generateOnReadMinY = Integer.MIN_VALUE;
    private static int generateOnReadMaxY = Integer.MAX_VALUE;
    private static boolean generateOnReadGaveUp;
    private static final long GENERATE_NOW_TIMEOUT_NANOS = 30_000_000_000L;

    /**
     * Runs a vanilla search that needs real blocks (initial spawn, player spawn, portal exit) the
     * way vanilla runs it on whole chunks: inside this scope a read of a section that is awaiting
     * generation, or saved but not loaded, generates/loads and installs it first, as vanilla's
     * blocking {@code getChunk} does for a chunk. Only sections whose blocks lie in
     * {@code [minY, maxY]} are generated; reads outside stay as before (air).
     */
    public static <T> T generatingReads(int minY, int maxY, java.util.function.Supplier<T> search) {
        int outerMin = generateOnReadMinY;
        int outerMax = generateOnReadMaxY;
        boolean outerGaveUp = generateOnReadGaveUp;
        generateOnReadDepth++;
        generateOnReadGaveUp = false;
        generateOnReadMinY = minY;
        generateOnReadMaxY = maxY;
        try {
            return search.get();
        } finally {
            generateOnReadDepth--;
            generateOnReadMinY = outerMin;
            generateOnReadMaxY = outerMax;
            generateOnReadGaveUp = outerGaveUp;
        }
    }

    /** Whether a read at block {@code y} generates its section first (see {@link #generatingReads}). */
    public static boolean generatesOnRead(int y) {
        return generateOnReadDepth > 0 && !generateOnReadGaveUp && y >= generateOnReadMinY && y <= generateOnReadMaxY;
    }

    /** The active generate-on-read band, or null outside a scope. */
    @Nullable
    public static int[] generateOnReadBand() {
        return generateOnReadDepth > 0 ? new int[] {generateOnReadMinY, generateOnReadMaxY} : null;
    }

    /** Vertical view radius in blocks: what a player's view generates above and below them. */
    public int verticalViewRadiusBlocks() {
        int viewDistance = this.level.getServer().getPlayerList().getViewDistance();
        return 16 * verticalRadius(viewDistance, this.level.getSectionsCount());
    }

    /**
     * Generates (or loads) and installs {@code pos} now, pumping generation and the server's task
     * queue like vanilla's blocking chunk load. False after a timeout, logged: the caller then
     * reads the placeholder as before.
     */
    public boolean generateNow(long pos) {
        if (this.isSectionLoaded(pos)) {
            return true;
        }
        if (!this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
            // The column itself is not loaded: load it as vanilla's blocking getChunk would.
            this.level.getChunk(SectionPosKey.x(pos), SectionPosKey.z(pos));
        }
        long deadline = System.nanoTime() + GENERATE_NOW_TIMEOUT_NANOS;
        boolean[] timedOut = {false};
        // The pump and the server tasks it runs are not the search: their reads must not
        // generate (a materialization reading a neighbour would recurse).
        int depth = generateOnReadDepth;
        generateOnReadDepth = 0;
        try {
            this.pumpUntilLoaded(pos, deadline, timedOut);
        } finally {
            generateOnReadDepth = depth;
        }
        if (timedOut[0]) {
            // One timeout per search: the rest of it reads placeholders instead of waiting again.
            generateOnReadGaveUp = true;
            return false;
        }
        return true;
    }

    private void pumpUntilLoaded(long pos, long deadline, boolean[] timedOut) {
        net.minecraft.server.level.ServerChunkCache chunks = this.level.getChunkSource();
        while (true) {
            // LIGHT_PENDING: the generated blocks are installed in the chunk; only light is still
            // in progress, which reads do not need.
            SectionAccessResult access = this.ensureSectionAccess(pos, FullSectionStatus.FULL, true);
            if (access.isReady() || access.status() == SectionAccessStatus.LIGHT_PENDING || this.isSectionLoaded(pos)) {
                return;
            }
            this.distanceManager.runAllUpdates();
            this.tickGeneration();
            this.flushCompletedGeneratedAccess();
            if (System.nanoTime() > deadline) {
                timedOut[0] = true;
                MaxYMod.LOGGER.warn("MaxY: blocking read of {} gave up: access {}, {}",
                        formatPos(pos), access.status(), this.generationProgress(), new Throwable("blocking read"));
                return;
            }
            // Neighbour columns the section depends on load through the chunk source's executor,
            // as in vanilla's blocking getChunk. MinecraftServer.pollTask skips it while the server
            // has no tick time left (always, during world creation).
            if (!chunks.pollTask()) {
                java.util.concurrent.locks.LockSupport.parkNanos(100_000L);
            }
        }
    }

    /**
     * A managed section that has not been generated and has no saved data. Vanilla reads of it see
     * the empty placeholder (air) without requesting generation: the active view already queues it
     * nearest-first, and urgent per-read requests (mob spawning, ticks, collisions) scrambled that
     * order.
     */
    public boolean isAwaitingGeneration(long pos) {
        return SectionWorldgenEntry.isManaged(this.level)
                && this.requiresGeneratedAccess(pos, this.columns.get(SectionPosKey.chunkKey(pos)));
    }

    private boolean requiresGeneratedAccess(long pos, @Nullable ColumnStore column) {
        if (this.hasGeneratedFeaturesSection(pos) || this.isGeneratedFeatureSection(pos)) {
            return false;
        }

        if (SectionWorldgenEntry.isManaged(this.level)) {
            // A managed column gets blocks only from section generation: the LevelChunk's section
            // object is an empty placeholder, not content. Treating it as usable materialized an
            // empty section that accepted writes (the End podium) and was then replaced by the
            // generated one. Without generated or saved data the section must be generated first;
            // writes meanwhile become pending world writes.
            // Data without blocks (entities that entered the section before it was generated) does
            // not count: the section still has to be generated, keeping those entities.
            SectionData data = this.store.load(pos);
            return data == null || (data.getSection() == null && data.getAccess() == null);
        }
        return !this.hasUsableChunkSection(pos, column);
    }

    private boolean hasUsableChunkSection(long pos, @Nullable ColumnStore column) {
        if (column == null) {
            return false;
        }

        LevelChunk chunk = column.getChunk();
        int index = sectionIndex(chunk, SectionPosKey.y(pos));
        // A lazy (unallocated) slot of a windowed chunk is allocated on access, so it counts as usable.
        return index >= 0 && (ColumnWindow.isWindowed(chunk) || sectionsOf(chunk)[index] != null);
    }

    /**
     * Bench (maxy gen sbench): requests FEATURES for {@code pos} like an access and returns the
     * request's future, or null when nothing is requested (already generated, saved, out of range).
     */
    @Nullable
    public CompletableFuture<?> benchGenerate(long pos) {
        if (!this.requestGeneratedAccess(pos, GenerationTrigger.ACCESS)) {
            return null;
        }
        synchronized (this.generatedAccessLock) {
            return this.pendingGeneratedAccess.get(pos);
        }
    }

    private boolean requestGeneratedAccess(long pos, GenerationTrigger trigger) {
        Objects.requireNonNull(trigger, "trigger");
        if (trigger == GenerationTrigger.ACTIVE_VIEW && !this.admittingViewGeneration && !this.level.players().isEmpty()) {
            // Admitted in visibility order (admitViewGeneration), not all at once in FIFO order.
            synchronized (this.generatedAccessLock) {
                if (this.pendingGeneratedAccess.containsKey(pos)) {
                    this.generationDeduplicatedRequests++;
                    return true;
                }
            }
            this.viewGenerationWishes.add(pos);
            return true;
        }
        if (!this.isSectionYInRange(pos) || this.isGeneratedFeatureSection(pos)) {
            return false;
        }
        if (SectionWorldgenEntry.isManaged(this.level) && !this.isAwaitingGeneration(pos)) {
            // Saved data (from an earlier session, or an edited section): load it, never generate
            // over it. The in-memory generated record is empty after a restart, so without this the
            // view regenerated every saved section and the fresh copy replaced the saved one,
            // losing world edits (the End podium) and re-running entity-spawning features.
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
                future = this.generationDriver.request(
                        pos, SectionStatus.FEATURES, trigger == GenerationTrigger.ACCESS);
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
        this.generationCompletions.incrementAndGet();
        boolean success = error == null
                && result != null
                && result.achievedStatus() != null
                && result.achievedStatus().isOrAfter(SectionStatus.FEATURES);
        synchronized (this.generatedAccessLock) {
            this.pendingGeneratedAccess.remove(pos);
            if (success) {
                this.completedGeneratedAccess.addLast(pos);
                if (!this.awaitingMaterialization.contains(pos)
                        && this.generatedSections.retain(SectionPos.of(pos))) {
                    this.awaitingMaterialization.add(pos);
                }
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
                this.releaseAwaitingMaterialization(pos);
                continue;
            }

            this.applyPendingLateWrites(pos);
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder == null || !holder.isDataLevel()) {
                // Nobody needs it installed now; let the window evict it normally.
                this.releaseAwaitingMaterialization(pos);
                continue;
            }

            long materializeStart = System.nanoTime();
            this.materializeSection(pos);
            this.attachAccess(holder);
            GenerationTimings.record(
                    GenerationTimings.Path.SECTION, GenerationTimings.Stage.SERVER_MATERIALIZE, materializeStart);
            GeneratedSectionLifecycle.Stage stage = this.generatedSectionLifecycle.stage(pos);
            if (stage == null || stage == GeneratedSectionLifecycle.Stage.FULL) {
                this.releaseAwaitingMaterialization(pos);
            }
            // Otherwise markGeneratedSectionFull releases it once light/spawn finish.
        }
    }

    private void releaseAwaitingMaterialization(long pos) {
        boolean pinned;
        synchronized (this.generatedAccessLock) {
            pinned = this.awaitingMaterialization.remove(pos);
        }
        if (pinned) {
            this.generatedSections.release(SectionPos.of(pos));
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
        // The three rings come from the player's own settings (the client sends them: ViewRingsPayload).
        // Without them the inner ring is the requested view distance and the outer and far rings the defaults.
        int[] clientRings = this.clientViewRings.get(player.getUUID());
        ViewRings rings = ViewRings.of(
                clientRings != null ? clientRings[0] : viewRadius,
                clientRings != null ? clientRings[1] : ViewRings.DEFAULT_OUTER,
                clientRings != null ? clientRings[2] : ViewRings.DEFAULT_FAR,
                simulationRadius);
        // The client's fog sees as far as the largest ring (ViewRings keeps far >= outer >= inner), so the
        // vertical radius it is sent is the far ring's: the far sections reach that high.
        int verticalRadius = verticalRadius(rings.far(), this.level.getSectionsCount());
        this.viewRingStates.put(player.getUUID(), new ViewRingState(centerSectionPos, rings));
        // The view box is the inner ring. The outer ring holds the sections a player can see
        // (refreshVisibility) and the far ring the sections its surface reaches (refreshVisibility).
        this.updateView(
                player.getUUID(),
                centerSectionPos,
                rings.inner(),
                verticalRadius(rings.inner(), this.level.getSectionsCount()),
                rings.simulation());
        Integer sent = this.sentVerticalRadius.get(player.getUUID());
        // Recorded only once sent: before the client's channels are known nothing goes out.
        if ((sent == null || sent != verticalRadius) && com.maxy.network.VerticalViewPayload.send(player, verticalRadius)) {
            this.sentVerticalRadius.put(player.getUUID(), verticalRadius);
        }
    }

    /** Each player's three ring radii as its client sent them (inner, outer, far), by view id. */
    private final java.util.Map<UUID, int[]> clientViewRings = new java.util.HashMap<>();

    /** A player's client sent its ring radii (chunks); clamped to the supported range. */
    public void setClientViewRings(UUID viewId, int inner, int outer, int far) {
        this.clientViewRings.put(viewId, new int[] {clampRing(inner), clampRing(outer), clampRing(far)});
    }

    private static int clampRing(int chunks) {
        return Math.max(2, Math.min(32, chunks));
    }

    /** The vertical view radius last sent to each player of this level (VerticalViewPayload). */
    private final java.util.Map<UUID, Integer> sentVerticalRadius = new java.util.concurrent.ConcurrentHashMap<>();

    public void updateView(UUID viewId, long centerSectionPos) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        // A view like a player's: the server's view distance, the configured vertical distance.
        int viewDistance = this.level.getServer().getPlayerList().getViewDistance();
        this.updateView(viewId, centerSectionPos, viewDistance, verticalRadius(viewDistance, this.level.getSectionsCount()), viewDistance);
    }

    public void updateView(UUID viewId, long centerSectionPos, int horizontalRadius) {
        int radius = Math.max(0, horizontalRadius);
        this.updateView(viewId, centerSectionPos, radius, radius);
    }

    /** An explicit radius, the same vertically (at most what the level's height allows). */
    public void updateView(UUID viewId, long centerSectionPos, int viewRadius, int simulationRadius) {
        this.updateView(viewId, centerSectionPos, viewRadius,
                SectionVerticalWindow.radiusY(this.level.getSectionsCount(), viewRadius), simulationRadius);
    }

    private void updateView(UUID viewId, long centerSectionPos, int viewRadius, int verticalRadius, int simulationRadius) {
        int viewRadiusXZ = Math.max(0, viewRadius);
        int viewRadiusY = Math.max(0, verticalRadius);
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

    /**
     * A ring's vertical radius in sections: the same as its horizontal radius (the rings are cubes),
     * at most what the level's height allows.
     */
    public static int verticalRadius(int horizontalRadius, int sectionsCount) {
        return SectionVerticalWindow.radiusY(sectionsCount, horizontalRadius);
    }

    private void updateView(UUID viewId, SectionTrackingView newView) {
        SectionTrackingView oldView = this.views.get(viewId);
        if (newView.equals(oldView)) {
            return;
        }

        newView.difference(
                oldView,
                pos -> this.addPlayerView(pos, viewId),
                pos -> this.leaveInnerBox(pos, viewId));
        this.views.put(viewId, newView);
    }

    /**
     * A view's holders by ring, for checks and reports (MaxYViewTest): inner sections in range and
     * loaded; outer holders, how many are loaded, the outer sections the visibility search reaches
     * (visibleOuter should equal outerHolders) and the outer ring's cell count; far holders, how
     * many are loaded, and far columns whose surface is not known yet.
     */
    /**
     * How shared holders are kept (MaxYViewTest with several players): positions held by more than one
     * view, ring-set membership that disagrees with the position map, and column reference counts that
     * disagree with the ring holders. Every count should be zero for the mismatches.
     */
    public record SharingReport(
            int holderPositions, int sharedPositions, int membershipMismatches, int columnsHeld,
            int columnRefMismatches) {
    }

    public SharingReport sharingReport() {
        int shared = 0;
        int membershipMismatches = 0;
        for (Map.Entry<Long, Set<UUID>> entry : this.playerViewsBySection.entrySet()) {
            long pos = entry.getKey();
            Set<UUID> viewIds = entry.getValue();
            if (viewIds.size() > 1) {
                shared++;
            }
            for (UUID viewId : viewIds) {
                if (!this.claimsSection(viewId, pos)) {
                    membershipMismatches++;
                }
            }
        }
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap expectedRefs = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        for (Map.Entry<UUID, RingHoldings> entry : this.ringHoldings.entrySet()) {
            membershipMismatches += this.countUnrecorded(entry.getKey(), entry.getValue().outer(), expectedRefs);
            membershipMismatches += this.countUnrecorded(entry.getKey(), entry.getValue().far(), expectedRefs);
        }
        int refMismatches = 0;
        for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry ref : expectedRefs.long2IntEntrySet()) {
            if (this.viewColumnRefs.get(ref.getLongKey()) != ref.getIntValue()) {
                refMismatches++;
            }
        }
        for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry ref : this.viewColumnRefs.long2IntEntrySet()) {
            if (!expectedRefs.containsKey(ref.getLongKey())) {
                refMismatches++;
            }
        }
        return new SharingReport(this.playerViewsBySection.size(), shared, membershipMismatches,
                this.viewColumnRefs.size(), refMismatches);
    }

    /** Whether a view's sets (inner box, outer and far holders) include the position. */
    private boolean claimsSection(UUID viewId, long pos) {
        SectionTrackingView view = this.views.get(viewId);
        if (view != null && view.contains(pos)) {
            return true;
        }
        return this.ringClaims(viewId, pos);
    }

    /** Whether a ring holder (outer or far) of the view claims the position. */
    private boolean ringClaims(UUID viewId, long pos) {
        RingHoldings holdings = this.ringHoldings.get(viewId);
        return holdings != null && (holdings.outer().contains(pos) || holdings.far().contains(pos));
    }

    /** Ring holders of a view that the position map does not record for it; also counts their columns. */
    private int countUnrecorded(UUID viewId, LongOpenHashSet positions, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap refs) {
        int unrecorded = 0;
        for (long pos : positions) {
            Set<UUID> viewIds = this.playerViewsBySection.get(pos);
            if (viewIds == null || !viewIds.contains(viewId)) {
                unrecorded++;
            }
            refs.addTo(SectionPosKey.chunkKey(pos), 1);
        }
        return unrecorded;
    }

    public record ViewReport(
            int innerTotal, int innerLoaded, int outerHolders, int outerLoaded, int visibleOuter,
            int outerRingCells, int farHolders, int farLoaded, int pendingFarColumns) {
    }

    @Nullable
    public ViewReport viewReport(UUID viewId) {
        ViewRingState state = this.viewRingStates.get(viewId);
        if (state == null) {
            return null;
        }
        ViewRings rings = state.rings();
        long center = state.center();
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        int innerTotal = 0;
        int innerLoaded = 0;
        int outerRingCells = 0;
        int inner = rings.inner();
        int outer = rings.outer();
        for (int dz = -outer; dz <= outer; dz++) {
            for (int dx = -outer; dx <= outer; dx++) {
                for (int dy = -outer; dy <= outer; dy++) {
                    int distance = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
                    long pos = SectionPosKey.asLong(centerX + dx, centerY + dy, centerZ + dz);
                    if (!this.isSectionYInRange(pos)) {
                        continue;
                    }
                    if (distance <= inner) {
                        innerTotal++;
                        if (this.isSectionLoaded(pos)) {
                            innerLoaded++;
                        }
                    } else if (distance <= outer) {
                        outerRingCells++;
                    }
                }
            }
        }
        RingHoldings holdings = this.ringHoldings.get(viewId);
        LongOpenHashSet outerPositions = holdings == null ? new LongOpenHashSet() : holdings.outer();
        int outerLoaded = 0;
        for (long pos : outerPositions) {
            if (this.isSectionLoaded(pos)) {
                outerLoaded++;
            }
        }
        int visibleOuter = 0;
        for (long pos : this.visibleDepths.keySet()) {
            if (rings.ringOf(sectionDistance(pos, center)) == ViewRings.Ring.OUTER) {
                visibleOuter++;
            }
        }
        LongOpenHashSet farPositions = holdings == null ? new LongOpenHashSet() : holdings.far();
        int farHolders = farPositions.size();
        int farLoaded = 0;
        for (long pos : farPositions) {
            if (this.isSectionLoaded(pos)) {
                farLoaded++;
            }
        }
        return new ViewReport(innerTotal, innerLoaded, outerPositions.size(), outerLoaded, visibleOuter,
                outerRingCells, farHolders, farLoaded, holdings == null ? 0 : holdings.pendingColumns());
    }

    /**
     * A column's lowest and highest surface block height for the far ring, initialising the column's
     * metadata when it has none (a few per tick); null while unknown.
     */
    @Nullable
    private int[] farSurfaceRange(int columnX, int columnZ) {
        long chunkKey = ChunkPos.asLong(columnX, columnZ);
        ColumnMetadata metadata = this.peekColumnMetadata(chunkKey);
        if (metadata == null) {
            if (!this.ensureFreshColumnMetadata(chunkKey)) {
                return null;
            }
            metadata = this.peekColumnMetadata(chunkKey);
            if (metadata == null) {
                return null;
            }
        }
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        try {
            for (int localZ = 0; localZ < 16; localZ++) {
                for (int localX = 0; localX < 16; localX++) {
                    int height = metadata.height(Heightmap.Types.WORLD_SURFACE_WG, localX, localZ);
                    lowest = Math.min(lowest, height);
                    highest = Math.max(highest, height);
                }
            }
        } catch (ColumnMetadataUnavailableException ignored) {
            return null;
        }
        return new int[] {lowest, highest};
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
        this.sentVerticalRadius.remove(viewId);
        this.viewRingStates.remove(viewId);
        this.clientViewRings.remove(viewId);
        // Before the view's level is forgotten: its ring holders are removed at their level.
        RingHoldings holdings = this.ringHoldings.remove(viewId);
        if (holdings != null) {
            // Once per position: a position in both sets holds its column once (refreshVisibility).
            for (long pos : union(holdings.outer(), holdings.far())) {
                this.dropRingHolder(pos, viewId);
            }
        }
        if (this.ringHoldings.isEmpty() && !this.viewColumnRefs.isEmpty()) {
            // Nothing holds a ring any more: a column still retained is a leak, and its START ticket
            // would keep the server from stopping (it waits for every ticket to go).
            MaxYMod.LOGGER.warn("MaxY: {} view columns were still retained with no ring holders; releasing them",
                    this.viewColumnRefs.size());
            for (long chunkKey : this.viewColumnRefs.keySet().toLongArray()) {
                this.level.getChunkSource().removeRegionTicket(
                        net.minecraft.server.level.TicketType.START, new ChunkPos(chunkKey), 0,
                        net.minecraft.util.Unit.INSTANCE);
            }
            this.viewColumnRefs.clear();
        }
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

    /**
     * Columns held by player-view holders: a holder's column stays loaded (a START ticket at radius 0,
     * which loads the chunk at full status without ticking it) while any holder of it exists. Vanilla's
     * view distance does not reach the far ring, so without this its columns never load.
     */
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap viewColumnRefs =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    private void retainViewColumn(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        if (this.viewColumnRefs.addTo(chunkKey, 1) == 0) {
            this.level.getChunkSource().addRegionTicket(
                    net.minecraft.server.level.TicketType.START, new ChunkPos(chunkKey), 0,
                    net.minecraft.util.Unit.INSTANCE);
        }
    }

    private void releaseViewColumn(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        int refs = this.viewColumnRefs.get(chunkKey) - 1;
        if (refs > 0) {
            this.viewColumnRefs.put(chunkKey, refs);
            return;
        }
        this.viewColumnRefs.remove(chunkKey);
        this.level.getChunkSource().removeRegionTicket(
                net.minecraft.server.level.TicketType.START, new ChunkPos(chunkKey), 0,
                net.minecraft.util.Unit.INSTANCE);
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

    /**
     * A ring holder (outer or far): a player view whose column is kept loaded while the holder exists.
     * Each ring claim retains its column once, whether or not the inner box also claims the position.
     */
    private void addRingHolder(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }
        this.retainViewColumn(pos);
        this.addPlayerView(pos, viewId);
    }

    /**
     * A visibility period drops a ring holder. The period has not stored its new holders yet when this
     * runs, so the ring set cannot decide: the inner box is the only other claim, and it decides.
     */
    private void removeRingHolder(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }
        this.releaseViewColumn(pos);
        SectionTrackingView view = this.views.get(viewId);
        if (view == null || !view.contains(pos)) {
            this.removePlayerView(pos, viewId);
        }
    }

    /** The view ends: its ring claim goes, whatever else claims the position. */
    private void dropRingHolder(long pos, UUID viewId) {
        if (this.isSectionYInRange(pos)) {
            this.releaseViewColumn(pos);
        }
        this.removePlayerView(pos, viewId);
    }

    /** The inner box gives up a position: the view stops holding it unless a ring still claims it. */
    private void removeBoxHolder(long pos, UUID viewId) {
        if (!this.ringClaims(viewId, pos)) {
            this.removePlayerView(pos, viewId);
        }
    }

    /**
     * The player's inner box gives up a section (it moved). An outer section the box leaves stays held
     * as an outer holder: the next visibility period decides whether it stays visible, and until then
     * nothing unloads it. Generation and unloading happen at the period, not at the box's edge.
     */
    private void leaveInnerBox(long pos, UUID viewId) {
        ViewRingState state = this.viewRingStates.get(viewId);
        RingHoldings holdings = this.ringHoldings.get(viewId);
        if (state != null && holdings != null && this.isSectionYInRange(pos)
                && state.rings().ringOf(sectionDistance(pos, state.center())) == ViewRings.Ring.OUTER) {
            // One column retain per position in outer or far: the far set may already hold it.
            boolean held = holdings.far().contains(pos);
            if (holdings.outer().add(pos) && !held) {
                this.retainViewColumn(pos);
            }
        }
        this.removeBoxHolder(pos, viewId);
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
        boolean wasEmpty = target.section().hasOnlyAir();
        List<BlockPos> changed = new ArrayList<>();
        try {
            WriteProvenance provenance = this.writeProvenance.get(pos);
            for (VanillaSectionDeferredWriteBus.DeferredWrite write : drained) {
                if (provenance != null
                        && !provenance.accept(write.pos(), WriteProvenance.sourceCode(write.source(), pos))) {
                    applied++;
                    continue;
                }
                target.section().setBlockState(
                        SectionPos.sectionRelative(write.pos().getX()),
                        SectionPos.sectionRelative(write.pos().getY()),
                        SectionPos.sectionRelative(write.pos().getZ()),
                        write.state());
                ColumnStore lateColumn = this.columns.get(SectionPosKey.chunkKey(pos));
                if (lateColumn != null) {
                    raiseHeightmaps(lateColumn.getChunk(), write.pos(), write.state());
                }
                changed.add(write.pos());
                this.applyLateWriteBlockEntity(pos, target, write);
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

        if (target.exposed() && target.chunk() != null && !changed.isEmpty()) {
            if (wasEmpty != target.section().hasOnlyAir()) {
                // The section changed between empty and non-empty: full section light setup.
                this.onSkySectionLoaded(target.chunk(), pos);
                this.queueSkyLightFlush(target.chunk());
                this.lightLifecycle.onSectionLoaded(pos, target.chunk(), target.section());
            } else {
                // Like a vanilla block change: only the written blocks need a light check. The
                // full-section path re-checked every non-air block on each routed write.
                net.minecraft.world.level.lighting.LevelLightEngine lightEngine =
                        this.level.getChunkSource().getLightEngine();
                for (BlockPos changedPos : changed) {
                    lightEngine.checkBlock(changedPos);
                }
            }
            this.queueSectionNetwork(target.chunk(), pos, false);
        }

        return applied;
    }

    /**
     * Installs the block entity a feature configured for a routed write: into the live chunk when
     * the section is exposed, otherwise next to the section's pending state (the generated-window
     * record or the stored NBT) so it is installed when the section materializes.
     */
    private void applyLateWriteBlockEntity(
            long pos,
            LateWriteTarget target,
            VanillaSectionDeferredWriteBus.DeferredWrite write) {
        CompoundTag tag = write.blockEntity();
        if (tag == null || !write.state().hasBlockEntity()) {
            return;
        }
        BlockPos blockPos = write.pos();
        if (target.exposed() && target.chunk() != null) {
            BlockEntity blockEntity = this.createBlockEntity(blockPos, write.state(), tag);
            if (blockEntity != null) {
                target.chunk().addAndRegisterBlockEntity(blockEntity);
            }
        } else if (this.generatedSections.getSection(SectionPos.of(pos), SectionStatus.FEATURES) == target.section()) {
            this.generatedBlockEntities.computeIfAbsent(pos, ignored -> new HashMap<>()).put(blockPos, tag);
        } else if (target.data() != null) {
            target.data().putBlockEntity(blockPos, tag);
        }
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
        this.tickGeneration();
        this.flushCompletedGeneratedAccess();
        this.materializeFromDisk();
        this.replayPendingWorldWrites();
        this.reextractPendingChunks(startNanos, budgetNanos);
        this.extractPendingChunkEntities(System.nanoTime(), budgetNanos);

        Set<Long> changed = this.sectionMap.drainChanged();
        if (!changed.isEmpty()) {
            // Nearest first: applyChangedLevel issues the generation requests, and the scheduler
            // is FIFO, so hash/insertion order made the sections next to the player wait behind
            // the far edge of the view.
            for (long pos : this.nearestPlayerFirst(changed)) {
                this.applyChangedLevel(pos);
            }
            this.scheduleUnloads(changed);
        }
        this.refreshVisibility();
        this.admitViewGeneration();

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
        this.flushSectionNetwork(true);
        this.flushLightChanges();
        this.lastTickNanos = System.nanoTime() - startNanos;
        if (DIAG && this.tickCount % 10 == 0) {
            this.logDiagnostics();
        }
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

    /**
     * Runs the generation scheduler for at least one fixed batch and keeps going while it reports
     * a full batch and the per-tick generation budget allows. A single fixed 16-unit batch is a few
     * section stages per tick (plan, run and completion each cost a unit, and FEATURES pulls a
     * 3x3x3 CARVERS neighbourhood), which caps throughput regardless of how cheap the stages are.
     */
    private void tickGeneration() {
        for (Long stale = this.staleGenerationColumns.poll(); stale != null; stale = this.staleGenerationColumns.poll()) {
            VanillaColumnGenerationContext context = this.generationColumns.get(stale.longValue());
            if (context != null && context.metadata() != null && !this.needsNoiseProfile(context.metadata())) {
                continue;
            }
            this.generationColumns.remove(stale.longValue());
        }
        int maxInFlight = Config.SECTION_GENERATION_MAX_IN_FLIGHT.get();
        this.generationDriver.scheduler().setMaxInFlight(
                // Dispatch only happens inside tickGeneration, so throughput is about
                // cap x 20 TPS; the cap must cover a whole tick's worth of worker stages.
                maxInFlight > 0 ? maxInFlight : 8 * Runtime.getRuntime().availableProcessors());
        long budgetNanos = Math.max(0, Config.SECTION_GENERATION_BUDGET_MS.get()) * 1_000_000L;
        long start = System.nanoTime();
        long deadline = start + budgetNanos;
        int work;
        do {
            this.runGenerationFinishes(deadline);
            work = this.generationDriver.tick(GENERATION_SCHEDULER_WORK_PER_TICK);
        } while (work >= GENERATION_SCHEDULER_WORK_PER_TICK
                && System.nanoTime() - start < budgetNanos);
        this.runGenerationFinishes(deadline);
        GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.SERVER_TICK, start);
    }

    /** Runs queued server-thread finishes; at least one per call so they always progress. */
    private void runGenerationFinishes(long deadline) {
        Runnable finish = this.generationFinishes.poll();
        while (finish != null) {
            finish.run();
            if (System.nanoTime() >= deadline) {
                return;
            }
            finish = this.generationFinishes.poll();
        }
    }

    public int pendingGenerationFinishCount() {
        return this.generationFinishes.size();
    }

    /**
     * View sections waiting to be requested from the generation scheduler. The scheduler admits in
     * FIFO order and a request, once admitted, keeps its place; so view requests wait here and are
     * admitted a few at a time in visibility order (VisibilityOrder: what the players can see first,
     * the 3x3x3 around them always first), re-ordered as players move.
     */
    /** A player's view rings and centre section. */
    private record ViewRingState(long center, ViewRings rings) {
    }

    private final java.util.Map<UUID, ViewRingState> viewRingStates = new java.util.HashMap<>();
    /** Each player's visibility search (VisibilityOrder) out to its outer ring, merged: min depth per section. */
    private it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap visibleDepths = noVisibility();

    /**
     * A player's ring holders: the outer-ring sections its visibility search reaches (kept for a grace
     * period after they were last visible: lastVisible), the far-ring sections its surface reaches, and
     * the far columns whose surface is not known yet.
     */
    private record RingHoldings(
            LongOpenHashSet outer, LongOpenHashSet far,
            it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap lastVisible, int pendingColumns) {
    }

    private final java.util.Map<UUID, RingHoldings> ringHoldings = new java.util.HashMap<>();
    /**
     * View-only sections (not block-ticking for anyone) waiting for their saved data, read off the
     * server thread (SectionStore#prefetch); installed by {@link #materializeFromDisk} as it arrives.
     */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet awaitingDiskLoad =
            new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    private final it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue diskReady = new it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue();
    /** Disk loads installed at least this many per tick, past the time budget. */
    private static final int DISK_INSTALL_MIN_PER_TICK = 16;
    /** Time per tick for installing view sections whose data is ready. */
    private static final long DISK_INSTALL_BUDGET_NANOS = 20_000_000L;
    /** Saved data arrived since the last visibility search: search again next tick, not in five. */
    private boolean visibilityDirty;
    /** {@code -Dmaxy.diag=true}: section state in the log every 10 ticks and at each visibility search ([MaxYDiag]). */
    private static final boolean DIAG = Boolean.getBoolean("maxy.diag");
    /** The far ring is recomputed every {@link #VIEW_GENERATION_REORDER_TICKS}, not with every search. */
    private long farRefreshTick = Long.MIN_VALUE / 2;
    /** An outer section stays a holder this long after a player last could see it (ticks). */
    private static final long OUTER_GRACE_TICKS = 200L;
    private long visibilityRefreshTick = Long.MIN_VALUE / 2;

    private static it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap noVisibility() {
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap depths = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        depths.defaultReturnValue(Integer.MAX_VALUE);
        return depths;
    }

    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet viewGenerationWishes =
            new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    /** Open-face masks of generated sections (VisibilityOrder.World#openFaces), dropped when they change. */
    private final it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap sectionFaceMasks =
            new it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap();
    private boolean admittingViewGeneration;
    private long[] viewGenerationOrder = new long[0];
    private long viewGenerationOrderTick = Long.MIN_VALUE / 2;
    private long viewGenerationOrderKey;
    private final java.util.Map<UUID, net.minecraft.world.phys.Vec3> lastPlayerPositions = new java.util.HashMap<>();
    /** View requests admitted from the wishes and not yet complete or cancelled. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet viewAdmitted = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private final java.util.concurrent.atomic.AtomicLong generationCompletions = new java.util.concurrent.atomic.AtomicLong();
    private long completionsAtRateTick;
    private long rateTick = Long.MIN_VALUE / 2;
    /**
     * In-flight generation requests the wishes may fill: about {@link #VIEW_GENERATION_BACKLOG_SECONDS}
     * of the measured completion rate, so the workers stay busy while the order can still change.
     */
    private int viewGenerationInFlight = VIEW_GENERATION_MIN_IN_FLIGHT;
    private static final int VIEW_GENERATION_MIN_IN_FLIGHT = 256;
    private static final int VIEW_GENERATION_MAX_IN_FLIGHT = 4096;
    private static final int VIEW_GENERATION_BACKLOG_SECONDS = 2;
    private static final int VIEW_GENERATION_REORDER_TICKS = 5;
    /** How far ahead along the players' movement the order looks. */
    private static final int VIEW_GENERATION_LOOKAHEAD_TICKS = 40;

    private void admitViewGeneration() {
        if (this.viewGenerationWishes.isEmpty()) {
            return;
        }
        List<ServerPlayer> players = this.level.players();
        if (players.isEmpty()) {
            // Nobody to see: request everything, as before.
            long[] all = this.viewGenerationWishes.toLongArray();
            this.viewGenerationWishes.clear();
            this.admit(all, Integer.MAX_VALUE);
            return;
        }
        if (this.tickCount - this.rateTick >= 20) {
            long completions = this.generationCompletions.get();
            long perSecond = (completions - this.completionsAtRateTick) * 20L / Math.max(1L, this.tickCount - this.rateTick);
            this.viewGenerationInFlight = (int) Mth.clamp(perSecond * VIEW_GENERATION_BACKLOG_SECONDS,
                    VIEW_GENERATION_MIN_IN_FLIGHT, VIEW_GENERATION_MAX_IN_FLIGHT);
            this.completionsAtRateTick = completions;
            this.rateTick = this.tickCount;
        }
        int inFlight;
        synchronized (this.generatedAccessLock) {
            inFlight = this.pendingGeneratedAccess.size();
            this.viewAdmitted.removeIf(pos -> !this.pendingGeneratedAccess.containsKey(pos));
        }
        int capacity = this.viewGenerationInFlight - inFlight;
        if (capacity <= 0) {
            return;
        }

        long key = 0L;
        for (ServerPlayer player : players) {
            key = key * 31 + SectionPos.asLong(player.blockPosition());
        }
        boolean stale = this.viewGenerationOrder.length == 0
                || key != this.viewGenerationOrderKey
                || this.tickCount - this.viewGenerationOrderTick >= VIEW_GENERATION_REORDER_TICKS;
        if (stale) {
            this.viewGenerationOrder = this.orderViewGeneration(players);
            this.viewGenerationOrderKey = key;
            this.viewGenerationOrderTick = this.tickCount;
        }
        int admitted = this.admit(this.viewGenerationOrder, capacity);
        if (admitted == 0 && !stale) {
            // The order is used up while wishes remain (added since): order again next tick.
            this.viewGenerationOrder = new long[0];
        }
    }

    /** Chebyshev distance in sections: the rings are cubes, so vertical and horizontal extents match. */
    private static int sectionDistance(long pos, long center) {
        return Math.max(
                Math.abs(SectionPosKey.x(pos) - SectionPosKey.x(center)),
                Math.max(
                        Math.abs(SectionPosKey.y(pos) - SectionPosKey.y(center)),
                        Math.abs(SectionPosKey.z(pos) - SectionPosKey.z(center))));
    }

    /** Requests the wishes among {@code order} that are still in view, up to {@code capacity}. */
    private int admit(long[] order, int capacity) {
        int admitted = 0;
        boolean ordered = capacity != Integer.MAX_VALUE;
        this.admittingViewGeneration = true;
        try {
            for (long pos : order) {
                if (admitted >= capacity) {
                    break;
                }
                if (ordered && !this.viewGenerationWishes.contains(pos)) {
                    continue;
                }
                SectionHolder holder = this.sectionMap.getSection(pos);
                if (holder == null || holder.getTicketLevel() > SectionLevel.FULL_SECTION_LEVEL) {
                    this.viewGenerationWishes.remove(pos);
                    continue;
                }
                this.viewGenerationWishes.remove(pos);
                if (this.requestGeneratedAccess(pos, GenerationTrigger.ACTIVE_VIEW)) {
                    admitted++;
                    // Ordered admissions only (players online): those are cancelled when they leave the view.
                    if (capacity != Integer.MAX_VALUE && this.isGenerationPending(pos)) {
                        this.viewAdmitted.add(pos);
                    }
                }
            }
        } finally {
            this.admittingViewGeneration = false;
        }
        return admitted;
    }

    /**
     * The wishes in admission order: each player's 3x3x3 first, then what the players can see
     * (VisibilityOrder), then the rest; within each, nearest to where the players will be
     * {@link #VIEW_GENERATION_LOOKAHEAD_TICKS} ahead at their current speed, so a flying player's
     * way ahead comes before what lies behind.
     */
    /**
     * Visibility, and the outer-ring holders it implies, every {@link #VIEW_GENERATION_REORDER_TICKS}.
     * A player's search (VisibilityOrder) reaches out to its outer ring only through loaded sections:
     * an unloaded section ends it but is itself visible. The outer-ring sections the search reaches
     * get holders, so generation spreads as far as it is visible and no further.
     */
    private static LongOpenHashSet union(LongOpenHashSet first, LongOpenHashSet second) {
        LongOpenHashSet union = new LongOpenHashSet(first);
        union.addAll(second);
        return union;
    }

    private void refreshVisibility() {
        // Every few ticks, and the tick after sections were installed: a search reaches only through
        // installed sections, so each search after a batch of loads reaches one layer further.
        boolean due = this.tickCount - this.visibilityRefreshTick >= VIEW_GENERATION_REORDER_TICKS
                || this.visibilityDirty && this.tickCount > this.visibilityRefreshTick;
        if (this.viewRingStates.isEmpty() || !due) {
            return;
        }
        this.visibilityRefreshTick = this.tickCount;
        this.visibilityDirty = false;
        int sectionsCount = this.level.getSectionsCount();
        VisibilityOrder.World world = new VisibilityOrder.World() {
            @Override
            public boolean unknown(long pos) {
                return !SectionRuntime.this.isSectionLoaded(pos) && !SectionRuntime.this.hasKnownFaces(pos);
            }

            @Override
            public int openFaces(long pos) {
                return SectionRuntime.this.openFaces(pos);
            }
        };
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap merged = noVisibility();
        boolean farDue = this.tickCount - this.farRefreshTick >= VIEW_GENERATION_REORDER_TICKS;
        if (farDue) {
            this.farRefreshTick = this.tickCount;
        }
        for (Map.Entry<UUID, ViewRingState> entry : this.viewRingStates.entrySet()) {
            UUID viewId = entry.getKey();
            ViewRingState state = entry.getValue();
            ViewRings rings = state.rings();
            it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap depths = VisibilityOrder.depths(
                    state.center(), rings.outer(), verticalRadius(rings.outer(), sectionsCount), world);
            LongOpenHashSet visibleOuter = new LongOpenHashSet();
            for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry depth : depths.long2IntEntrySet()) {
                long pos = depth.getLongKey();
                if (depth.getIntValue() < merged.get(pos)) {
                    merged.put(pos, depth.getIntValue());
                }
                if (this.isSectionYInRange(pos)
                        && rings.ringOf(sectionDistance(pos, state.center())) == ViewRings.Ring.OUTER) {
                    visibleOuter.add(pos);
                }
            }
            RingHoldings previous = this.ringHoldings.get(viewId);
            long now = this.tickCount;
            it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap lastVisible = previous == null
                    ? new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap()
                    : new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap(previous.lastVisible());
            for (long pos : visibleOuter) {
                lastVisible.put(pos, now);
            }
            LongOpenHashSet outer = new LongOpenHashSet(visibleOuter);
            it.unimi.dsi.fastutil.objects.ObjectIterator<it.unimi.dsi.fastutil.longs.Long2LongMap.Entry> seen =
                    lastVisible.long2LongEntrySet().iterator();
            while (seen.hasNext()) {
                it.unimi.dsi.fastutil.longs.Long2LongMap.Entry seenEntry = seen.next();
                long pos = seenEntry.getLongKey();
                boolean keep = now - seenEntry.getLongValue() <= OUTER_GRACE_TICKS
                        && this.isSectionYInRange(pos)
                        && rings.ringOf(sectionDistance(pos, state.center())) == ViewRings.Ring.OUTER;
                if (keep) {
                    outer.add(pos);
                } else {
                    seen.remove();
                }
            }
            // The far ring does not depend on what is visible: searches between its recomputations
            // (after saved data arrived) keep it as it is.
            FarRingSections.Result far = farDue || previous == null
                    ? FarRingSections.compute(state.center(), rings,
                            this.level.getMinSection(), this.level.getMaxSection(), this::farSurfaceRange,
                            previous == null ? null : previous.far(), com.maxy.Config.FAR_RING_SHELL.get())
                    : new FarRingSections.Result(previous.far(), previous.pendingColumns());
            LongOpenHashSet previousHeld = previous == null
                    ? new LongOpenHashSet() : union(previous.outer(), previous.far());
            LongOpenHashSet heldNow = union(outer, far.positions());
            int removed = 0;
            int added = 0;
            for (long pos : previousHeld) {
                if (!heldNow.contains(pos)) {
                    this.removeRingHolder(pos, viewId);
                    removed++;
                }
            }
            for (long pos : heldNow) {
                if (!previousHeld.contains(pos)) {
                    this.addRingHolder(pos, viewId);
                    added++;
                }
            }
            if (DIAG) {
                int frontier = 0;
                for (long pos : depths.keySet()) {
                    if (world.unknown(pos)) {
                        frontier++;
                    }
                }
                MaxYMod.LOGGER.info("[MaxYDiag] search tick={} farDue={} visible={} frontier={} visibleOuter={} "
                                + "added={} removed={} held={}",
                        this.tickCount, farDue, depths.size(), frontier, visibleOuter.size(), added, removed, heldNow.size());
            }
            this.ringHoldings.put(viewId,
                    new RingHoldings(outer, far.positions(), lastVisible, far.pendingColumns()));
        }
        this.visibleDepths = merged;
    }

    private long[] orderViewGeneration(List<ServerPlayer> players) {
        int sectionsCount = this.level.getSectionsCount();
        // What the players can see, out to their outer rings: refreshVisibility computes it.
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap depths = this.visibleDepths;
        double[][] predicted = new double[players.size()][];
        for (int index = 0; index < players.size(); index++) {
            ServerPlayer player = players.get(index);
            // Where the player will be, from its movement since the last order.
            net.minecraft.world.phys.Vec3 position = player.position();
            net.minecraft.world.phys.Vec3 last = this.lastPlayerPositions.put(player.getUUID(), position);
            long elapsed = Math.max(1L, this.tickCount - this.viewGenerationOrderTick);
            net.minecraft.world.phys.Vec3 ahead = last == null || elapsed > 40 ? position
                    : position.add(position.subtract(last).scale((double) VIEW_GENERATION_LOOKAHEAD_TICKS / elapsed));
            predicted[index] = new double[] {ahead.x / 16.0, ahead.y / 16.0, ahead.z / 16.0};
        }

        long[] order = this.viewGenerationWishes.toLongArray();
        long[] keys = new long[order.length];
        for (int index = 0; index < order.length; index++) {
            long pos = order[index];
            double best = Double.MAX_VALUE;
            for (double[] ahead : predicted) {
                double dx = SectionPos.x(pos) + 0.5 - ahead[0];
                double dy = SectionPos.y(pos) + 0.5 - ahead[1];
                double dz = SectionPos.z(pos) + 0.5 - ahead[2];
                best = Math.min(best, dx * dx + dy * dy + dz * dz);
            }
            int depth = depths.get(pos);
            long rank = depth == 0 ? 0L : depth == Integer.MAX_VALUE ? 2L : 1L;
            keys[index] = rank << 32 | Math.min((long) (best * 16.0), 0xFFFFFFFFL);
        }
        Integer[] indices = new Integer[order.length];
        for (int index = 0; index < indices.length; index++) {
            indices[index] = index;
        }
        java.util.Arrays.sort(indices, (first, second) -> Long.compare(keys[first], keys[second]));
        long[] sorted = new long[order.length];
        for (int index = 0; index < indices.length; index++) {
            sorted[index] = order[indices[index]];
        }
        return sorted;
    }

    private boolean isGenerationPending(long pos) {
        synchronized (this.generatedAccessLock) {
            return this.pendingGeneratedAccess.containsKey(pos);
        }
    }

    /** The faces of a generated section through which sight passes: any block on the face that does not occlude. */
    private int openFaces(long pos) {
        if (this.sectionFaceMasks.containsKey(pos)) {
            return this.sectionFaceMasks.get(pos);
        }
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        int faces = VisibilityOrder.ALL_FACES;
        if (column != null) {
            LevelChunk chunk = column.getChunk();
            int index = sectionIndex(chunk, SectionPos.y(pos));
            LevelChunkSection section = index < 0 ? null : sectionsOf(chunk)[index];
            if (section != null && !section.hasOnlyAir()) {
                faces = SectionFaces.of(section);
            }
        }
        this.sectionFaceMasks.put(pos, (byte) faces);
        return faces;
    }

    /**
     * Orders section positions by squared section distance to the nearest player. Without players
     * (GameTest, dedicated server with nobody online) the original order is kept.
     */
    private long[] nearestPlayerFirst(Set<Long> positions) {
        long[] ordered = new long[positions.size()];
        int count = 0;
        for (long pos : positions) {
            ordered[count++] = pos;
        }

        List<ServerPlayer> players = this.level.players();
        if (players.isEmpty() || ordered.length < 2) {
            return ordered;
        }

        int playerCount = players.size();
        int[] playerX = new int[playerCount];
        int[] playerY = new int[playerCount];
        int[] playerZ = new int[playerCount];
        for (int index = 0; index < playerCount; index++) {
            BlockPos position = players.get(index).blockPosition();
            playerX[index] = SectionPos.blockToSectionCoord(position.getX());
            playerY[index] = SectionPos.blockToSectionCoord(position.getY());
            playerZ[index] = SectionPos.blockToSectionCoord(position.getZ());
        }

        long[] distances = new long[ordered.length];
        for (int index = 0; index < ordered.length; index++) {
            long pos = ordered[index];
            int x = SectionPos.x(pos);
            int y = SectionPos.y(pos);
            int z = SectionPos.z(pos);
            long best = Long.MAX_VALUE;
            for (int player = 0; player < playerCount; player++) {
                long dx = x - playerX[player];
                long dy = y - playerY[player];
                long dz = z - playerZ[player];
                best = Math.min(best, dx * dx + dy * dy + dz * dz);
            }
            distances[index] = best;
        }

        it.unimi.dsi.fastutil.Arrays.quickSort(
                0,
                ordered.length,
                (left, right) -> Long.compare(distances[left], distances[right]),
                (left, right) -> {
                    long pos = ordered[left];
                    ordered[left] = ordered[right];
                    ordered[right] = pos;
                    long distance = distances[left];
                    distances[left] = distances[right];
                    distances[right] = distance;
                });
        return ordered;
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
            this.awaitingDiskLoad.remove(pos);
            this.viewGenerationWishes.remove(pos);
            // The face mask stays: an unloaded section does not change, and the visibility search
            // passes through it at once when the player comes back (a change drops it:
            // queueSectionNetwork). ponytail: one byte per section visited, never trimmed; an LRU if it grows.
            if (this.viewAdmitted.remove(pos) && this.isGenerationPending(pos)) {
                // Admitted for the view it just left: its slot goes to what the players see now.
                this.cancelGeneratedSection(pos);
            }
            if (column != null && this.isSectionMaterialized(pos, column)) {
                this.dematerializeSection(pos);
            }
            holder.setFuture(SectionStatus.FULL, null);
        } else if (column != null) {
            if (level > SectionLevel.BLOCK_TICKING_LEVEL) {
                // View only: its saved data is read off the server thread, and the section installed
                // within a time budget when it is there (materializeFromDisk). Installed here, thousands
                // of ring sections held the server for seconds. Ticking sections still load at once:
                // they must be there.
                if (this.awaitingDiskLoad.add(pos) && !this.store.prefetch(pos)) {
                    this.diskReady.enqueue(pos);
                }
            } else {
                this.awaitingDiskLoad.remove(pos);
                this.installViewSection(pos);
            }
        }

        this.updateActiveCaches(pos, holder, column);
        boolean active = column != null && level <= SectionLevel.ENTITY_TICKING_LEVEL;
        if (wasActive && !active) {
            this.scheduleEntityExtraction(pos);
        }
    }

    /**
     * Installs a section of the view and requests its generation. A section inside the view distance
     * is loaded and sent to the client, so it needs generated content even when it is outside the
     * simulation distance. Previously only the ENTITY_TICKING transition (simulation distance)
     * requested generation, leaving the VD > SD ring as air until something accessed it.
     * requestGeneratedAccess de-duplicates pending requests and skips sections that already reached
     * FEATURES.
     */
    private void installViewSection(long pos) {
        this.materializeSection(pos);
        if (SectionWorldgenEntry.isManaged(this.level)) {
            this.requestGeneratedAccess(pos, GenerationTrigger.ACTIVE_VIEW);
        }
    }

    /**
     * Installs the view sections whose saved data has arrived (applyChangedLevel), oldest request
     * first (they were requested nearest first), within {@code budgetNanos} and at least
     * {@link #DISK_INSTALL_MIN_PER_TICK}; the rest wait for the next tick.
     */
    private void materializeFromDisk() {
        int arrived = this.diskReady.size();
        this.store.drainPrefetched(this.awaitingDiskLoad::contains, this.diskReady::enqueue);
        if (this.diskReady.size() > arrived) {
            // The search passes through sections whose data is in memory (hasKnownFaces): it can
            // reach further now, without waiting for them to be installed.
            this.visibilityDirty = true;
        }
        long start = System.nanoTime();
        int installed = 0;
        while (!this.diskReady.isEmpty()
                && (installed < DISK_INSTALL_MIN_PER_TICK || System.nanoTime() - start < DISK_INSTALL_BUDGET_NANOS)) {
            long pos = this.diskReady.dequeueLong();
            if (!this.awaitingDiskLoad.remove(pos)) {
                continue;
            }
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder == null || !holder.isDataLevel()) {
                continue;
            }
            this.installViewSection(pos);
            installed++;
        }
    }

    /**
     * Diagnostics ({@link #DIAG}): holders, materialized sections, the unload and disk queues, and per
     * player the held and materialized sections more than two sections past its far ring (which
     * nothing should keep).
     */
    private void logDiagnostics() {
        int materialized = 0;
        for (ColumnSectionIndex index : this.columnSections.values()) {
            materialized += index.materializedSize();
        }
        StringBuilder players = new StringBuilder();
        for (Map.Entry<UUID, ViewRingState> entry : this.viewRingStates.entrySet()) {
            long center = entry.getValue().center();
            int limit = entry.getValue().rings().far() + 2;
            int[] beyond = new int[2];
            this.sectionMap.forEachHolder(holder -> {
                if (holder.getTicketLevel() <= SectionLevel.FULL_SECTION_LEVEL
                        && sectionDistance(holder.getPos(), center) > limit) {
                    beyond[0]++;
                }
            });
            for (ColumnSectionIndex index : this.columnSections.values()) {
                index.materializedSections().forEach(pos -> {
                    if (sectionDistance(pos, center) > limit) {
                        beyond[1]++;
                    }
                });
            }
            RingHoldings holdings = this.ringHoldings.get(entry.getKey());
            // Columns vanilla would send (ticking: the column and its neighbours loaded) within the far ring.
            int far = entry.getValue().rings().far();
            int columns = 0;
            int ticking = 0;
            for (int dz = -far; dz <= far; dz++) {
                for (int dx = -far; dx <= far; dx++) {
                    long chunkKey = ChunkPos.asLong(SectionPosKey.x(center) + dx, SectionPosKey.z(center) + dz);
                    if (this.columns.containsKey(chunkKey)) {
                        columns++;
                    }
                    if (this.level.getChunkSource().isPositionTicking(chunkKey)) {
                        ticking++;
                    }
                }
            }
            players.append(" view[columns=").append(columns).append(" ticking=").append(ticking)
                    .append(" center=").append(SectionPosKey.x(center)).append(',').append(SectionPosKey.y(center))
                    .append(',').append(SectionPosKey.z(center))
                    .append(" outer=").append(holdings == null ? -1 : holdings.outer().size())
                    .append(" far=").append(holdings == null ? -1 : holdings.far().size())
                    .append(" heldBeyondFar=").append(beyond[0])
                    .append(" materializedBeyondFar=").append(beyond[1]).append(']');
        }
        MaxYMod.LOGGER.info("[MaxYDiag] tick={} tickMs={} holders={} materialized={} pendingUnloads={} awaitingDisk={} "
                        + "diskReady={} networkPending={} skyFlushes={} skyChecks={}{}",
                this.tickCount, this.lastTickNanos / 1_000_000, this.sectionMap.size(), materialized,
                this.sectionMap.pendingUnloadCount(), this.awaitingDiskLoad.size(), this.diskReady.size(),
                this.pendingSectionNetworkCount(), this.diagSkyFlushes, this.diagSkyChecks, players);
        this.diagSkyFlushes = 0;
        this.diagSkyChecks = 0;
    }

    /**
     * Whether the visibility search knows the faces of a section that is not installed: kept from
     * when it was (sectionFaceMasks), or from its saved data in memory (read for a holder, not
     * installed yet). Such a section is not a frontier: the search passes through its open faces.
     */
    private boolean hasKnownFaces(long pos) {
        if (this.sectionFaceMasks.containsKey(pos)) {
            return true;
        }
        LevelChunkSection section = storedSection(this.store.get(pos));
        if (section == null) {
            return false;
        }
        this.sectionFaceMasks.put(pos, (byte) SectionFaces.of(section));
        return true;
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
        this.queueSectionNetwork(chunk, pos, fullChunk, false);
    }

    private void queueSectionNetwork(LevelChunk chunk, long pos, boolean fullChunk, boolean generated) {
        long chunkKey = chunk.getPos().toLong();
        this.sectionFaceMasks.remove(pos);
        if (fullChunk) {
            this.pendingNetworkFullChunks.add(chunkKey);
            return;
        }

        this.pendingNetworkSections
                .computeIfAbsent(chunkKey, ignored -> new LongOpenHashSet())
                .add(pos);
        if (!generated) {
            // A non-generation change makes the column due on the next flush.
            this.pendingNetworkTickets.put(chunkKey, Integer.MAX_VALUE);
            return;
        }
        if (!this.pendingNetworkFirstTick.containsKey(chunkKey)) {
            this.pendingNetworkFirstTick.put(chunkKey, this.tickCount);
        }
        int tickets = this.pendingNetworkTickets.get(chunkKey);
        if (tickets != Integer.MAX_VALUE) {
            this.pendingNetworkTickets.put(chunkKey, tickets + 1);
        }
    }

    private boolean isNetworkDue(long chunkKey, LongSet generatingColumns, int ticketThreshold) {
        if (!this.pendingNetworkFirstTick.containsKey(chunkKey)) {
            return true;
        }
        return this.pendingNetworkTickets.get(chunkKey) >= ticketThreshold
                || !generatingColumns.contains(chunkKey)
                || this.tickCount - this.pendingNetworkFirstTick.get(chunkKey) >= NETWORK_MAX_DELAY_TICKS;
    }

    /** Columns that still have a generation request in flight. */
    private LongSet generatingColumns() {
        LongOpenHashSet columns = new LongOpenHashSet();
        synchronized (this.generatedAccessLock) {
            for (long pos : this.pendingGeneratedAccess.keySet()) {
                columns.add(SectionPosKey.chunkKey(pos));
            }
        }
        return columns;
    }

    private int networkTicketThreshold() {
        return Math.max(1, this.level.getServer().getPlayerList().getViewDistance() / 2);
    }

    private void clearNetworkTiming(long chunkKey) {
        this.pendingNetworkFirstTick.remove(chunkKey);
        this.pendingNetworkTickets.remove(chunkKey);
    }

    /** Sends every pending section update now, without per-column coalescing. */
    public void flushSectionNetwork() {
        this.flushSectionNetwork(false);
    }

    private void flushSectionNetwork(boolean coalesce) {
        if (this.pendingNetworkSections.isEmpty() && this.pendingNetworkFullChunks.isEmpty()) {
            return;
        }

        LongSet generatingColumns = coalesce ? this.generatingColumns() : LongSet.of();
        LongOpenHashSet loadingColumns = new LongOpenHashSet();
        if (coalesce) {
            for (long pos : this.awaitingDiskLoad) {
                loadingColumns.add(SectionPosKey.chunkKey(pos));
            }
        }
        int ticketThreshold = this.networkTicketThreshold();
        Long2ObjectOpenHashMap<LongOpenHashSet> pendingSections = new Long2ObjectOpenHashMap<>(this.pendingNetworkSections);
        LongOpenHashSet pendingFull = new LongOpenHashSet(this.pendingNetworkFullChunks);
        Long2ObjectOpenHashMap<LongOpenHashSet> retrySections = new Long2ObjectOpenHashMap<>();
        LongOpenHashSet retryFull = new LongOpenHashSet();
        this.pendingNetworkSections.clear();
        this.pendingNetworkFullChunks.clear();

        for (Long2ObjectMap.Entry<LongOpenHashSet> entry : pendingSections.long2ObjectEntrySet()) {
            ColumnStore column = this.columns.get(entry.getLongKey());
            if (column == null) {
                this.clearNetworkTiming(entry.getLongKey());
                continue;
            }

            // A column still reading saved sections waits for them (up to the delay limit): one
            // packet for the column instead of one per tick as its sections arrive.
            if (coalesce && loadingColumns.contains(entry.getLongKey())) {
                if (!this.pendingNetworkFirstTick.containsKey(entry.getLongKey())) {
                    this.pendingNetworkFirstTick.put(entry.getLongKey(), this.tickCount);
                }
                if (this.tickCount - this.pendingNetworkFirstTick.get(entry.getLongKey()) < NETWORK_MAX_DELAY_TICKS) {
                    retrySections.put(entry.getLongKey(), new LongOpenHashSet(entry.getValue()));
                    if (pendingFull.contains(entry.getLongKey())) {
                        retryFull.add(entry.getLongKey());
                    }
                    continue;
                }
            }
            if (coalesce && !this.isNetworkDue(entry.getLongKey(), generatingColumns, ticketThreshold)) {
                retrySections.put(entry.getLongKey(), new LongOpenHashSet(entry.getValue()));
                if (pendingFull.contains(entry.getLongKey())) {
                    retryFull.add(entry.getLongKey());
                }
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
            this.clearNetworkTiming(entry.getLongKey());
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
        com.maxy.network.SectionBatchPayload.flush();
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
        int verticalRadius = verticalRadius(
                this.level.getServer().getPlayerList().getViewDistance(), this.level.getSectionsCount());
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

    /**
     * Managed columns skip vanilla's NOISE..FEATURES, so their heightmaps are never primed and
     * spawning, portals, the End podium and mob spawning would see the bottom of the world.
     * Unprimed heightmaps start from the column metadata (the NOISE-stage surface) and are refined
     * section by section as generated content is installed.
     */
    private static void initializeHeightmaps(LevelChunk chunk, ColumnMetadata metadata) {
        int minY = chunk.getMinBuildHeight();
        for (Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
            Heightmap heightmap = entry.getValue();
            boolean unprimed = true;
            for (int i = 0; i < 256 && unprimed; i++) {
                unprimed = heightmap.getFirstAvailable(i & 15, i >> 4) == minY;
            }
            if (!unprimed) {
                continue;
            }
            try {
                for (int i = 0; i < 256; i++) {
                    ((com.maxy.mixin.HeightmapAccessor) heightmap).maxy$setHeight(
                            i & 15, i >> 4, metadata.height(entry.getKey(), i & 15, i >> 4));
                }
            } catch (ColumnMetadataUnavailableException ignored) {
                // Metadata without this heightmap type: it stays unprimed, as before.
            }
        }
    }

    /**
     * Section-local heightmap refinement when generated content is first installed: raises a
     * column to the section's topmost matching block, and lowers it when the current surface lies
     * in this section but the section has nothing that high (a cave or overhang the NOISE estimate
     * did not know). Never scans other sections. Holes ({@link #isHole}) are left as they are.
     */
    private static void updateHeightmapsForSection(
            LevelChunk chunk, int sectionY, LevelChunkSection section, @Nullable ColumnMetadata metadata) {
        int minY = SectionPos.sectionToBlockCoord(sectionY);
        int maxY = minY + 16;
        int levelMinY = chunk.getMinBuildHeight();
        boolean empty = section.hasOnlyAir();
        for (Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
            java.util.function.Predicate<BlockState> matches = entry.getKey().isOpaque();
            Heightmap heightmap = entry.getValue();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (isHole(metadata, entry.getKey(), x, z, levelMinY)) {
                        continue;
                    }
                    int top = -1;
                    for (int y = 15; y >= 0 && !empty; y--) {
                        if (matches.test(section.getBlockState(x, y, z))) {
                            top = minY + y + 1;
                            break;
                        }
                    }
                    int current = heightmap.getFirstAvailable(x, z);
                    if (top > current) {
                        ((com.maxy.mixin.HeightmapAccessor) heightmap).maxy$setHeight(x, z, top);
                    } else if (current > minY && current <= maxY && top < current) {
                        ((com.maxy.mixin.HeightmapAccessor) heightmap).maxy$setHeight(x, z, top < 0 ? minY : top);
                    }
                }
            }
        }
    }

    /**
     * A hole: a column whose NOISE window holds no opaque block for this heightmap, so its metadata
     * value is the level's minimum build height (see {@link com.maxy.api.ColumnNoiseWindow}). It is
     * not surface, so generated content never raises or lowers it; a block the player places there
     * still raises it, as vanilla does. Columns without that metadata are not holes.
     */
    private static boolean isHole(@Nullable ColumnMetadata metadata, Heightmap.Types type, int x, int z, int levelMinY) {
        if (metadata == null) {
            return false;
        }
        try {
            return metadata.height(type, x, z) == levelMinY;
        } catch (ColumnMetadataUnavailableException ignored) {
            return false;
        }
    }

    private static void raiseHeightmaps(LevelChunk chunk, BlockPos pos, BlockState state) {
        int x = pos.getX() & 15;
        int z = pos.getZ() & 15;
        for (Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
            if (entry.getKey().isOpaque().test(state) && pos.getY() + 1 > entry.getValue().getFirstAvailable(x, z)) {
                ((com.maxy.mixin.HeightmapAccessor) entry.getValue()).maxy$setHeight(x, z, pos.getY() + 1);
            }
        }
    }

    /** Server thread: a vanilla write into a section that is not generated yet (see the mixin). */
    public void recordPendingWorldWrite(BlockPos pos, BlockState state) {
        java.util.LinkedHashMap<BlockPos, BlockState> writes = this.pendingWorldWrites
                .computeIfAbsent(SectionPos.asLong(pos), ignored -> new java.util.LinkedHashMap<>());
        // Replay follows the order of the latest writes: a rewritten position moves to the end.
        // In first-write order a portal filled into a frame was placed before the rest of its
        // frame and broke.
        BlockPos key = pos.immutable();
        writes.remove(key);
        writes.put(key, state);
    }

    private void replayPendingWorldWrites() {
        if (this.pendingWorldWrites.isEmpty()) {
            return;
        }
        it.unimi.dsi.fastutil.longs.LongArrayList ready = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (long pos : this.pendingWorldWrites.keySet()) {
            if (this.isSectionLoaded(pos)) {
                ready.add(pos);
            }
        }
        for (int i = 0; i < ready.size(); i++) {
            java.util.LinkedHashMap<BlockPos, BlockState> writes = this.pendingWorldWrites.remove(ready.getLong(i));
            // World edits win over generated content, like a player edit after generation.
            writes.forEach((pos, state) -> this.level.setBlock(pos, state, net.minecraft.world.level.block.Block.UPDATE_ALL));
        }
    }

    public void onChunkLoad(LevelChunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        com.maxy.section.generation.ChunkStatusTimeline.mark(this.level, chunk.getPos(),
                com.maxy.section.generation.ChunkStatusTimeline.LOADED);
        Long noiseStart = this.columnNoiseStart.remove(chunkKey);
        if (noiseStart != null) {
            GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.COLUMN_LATENCY, noiseStart);
        }
        ColumnMetadata metadata = this.columnMetadata.load(chunkKey);
        if (metadata == null && SectionWorldgenEntry.isManaged(this.level)) {
            // Lost async write or an older storage format: metadata is a pure function of the
            // seed and column, so regenerate it (as ColumnMetadataStore.saveAsync documents).
            MaxYMod.LOGGER.warn("MaxY: regenerating missing column metadata for {}", chunk.getPos());
            metadata = this.initializeColumnMetadata(chunkKey);
        }
        if (metadata != null && SectionWorldgenEntry.isManaged(this.level)) {
            initializeHeightmaps(chunk, metadata);
            this.restoreCarverSnapshots(chunk.getPos());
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
        com.maxy.section.generation.ChunkStatusTimeline.mark(this.level, chunk.getPos(),
                com.maxy.section.generation.ChunkStatusTimeline.LOAD_DONE);
    }

    public void onChunkUnload(LevelChunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        this.generationDriver.cancelColumn(chunkKey);
        this.clearGeneratedAccessForColumn(chunkKey);
        this.generationColumnPins.remove(chunkKey);
        this.captureMaterializedSectionsForUnload(chunk);
        // Queued on the section IO worker; a reload before the write lands reads the pending copy.
        SectionSaveResult saveResult = this.saveSectionsForChunkDetailed(chunk, true);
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
        this.clearNetworkTiming(chunkKey);
        this.releaseColumnLifecycle(chunk);
        this.deactivateColumn(chunkKey);
        this.columns.remove(chunkKey);
        this.columnSections.remove(chunkKey);
        this.clearBlockEntityIndex(chunkKey);
        this.generationColumns.remove(chunkKey);
        this.structureColumns.remove(chunkKey);
        this.columnMetadata.remove(chunkKey);
        this.deferredWriteBus.discardColumn(chunk.getPos(), this.level.getMinSection(), this.level.getMaxSection());
        this.persistCarverSnapshots(chunk.getPos());
        this.discardGeneratedSections(chunk.getPos());
        // By Y, not by walking every generated section of the level.
        for (int y = this.level.getMinSection() - 1; y <= this.level.getMaxSection(); y++) {
            long sectionKey = SectionPos.asLong(chunk.getPos().x, y, chunk.getPos().z);
            this.generatedBlockEntities.remove(sectionKey);
            this.writeProvenance.remove(sectionKey);
            this.pendingWorldWrites.remove(sectionKey);
        }
        this.generatedSectionLifecycle.discardColumn(chunkKey);
        this.discardGeneratedFeatureSections(chunk);
    }

    /**
     * Dev switch for A/B comparisons ({@code -Dmaxy.carverPersistence=false}): without it, unloaded
     * columns regenerate their CARVERS snapshots instead of restoring them.
     */
    private static boolean carverPersistenceEnabled() {
        return Boolean.parseBoolean(System.getProperty("maxy.carverPersistence", "true"));
    }

    public boolean carverSnapshotsPersisted() {
        return this.carverSnapshots != null;
    }

    /** Waits until queued CARVERS records are on disk (a reload then reads the file, not memory). */
    public void flushCarverSnapshots() {
        if (this.carverSnapshots != null) {
            this.carverSnapshots.flush();
        }
    }

    /**
     * A column's CARVERS snapshots are written when it unloads, before the window drops them. The
     * record is rewritten whole, so it matches the window; a column without snapshots deletes it.
     */
    private void persistCarverSnapshots(ChunkPos chunkPos) {
        if (this.carverSnapshots == null) {
            return;
        }
        long chunkKey = chunkPos.toLong();
        Map<Integer, LevelChunkSection> snapshots = this.generatedSections.carverSnapshotsInColumn(chunkPos);
        if (snapshots.isEmpty()) {
            // Only a column whose record this session wrote or restored can have one to delete.
            if (this.carverRecordColumns.remove(chunkKey)) {
                this.carverSnapshots.save(chunkPos, null);
            }
            return;
        }
        this.carverRecordColumns.add(chunkKey);
        this.carverSnapshots.save(chunkPos, CarverSnapshotStorage.encode(snapshots));
    }

    /**
     * A reloaded column's CARVERS snapshots go back into the window, so FEATURES does not rebuild
     * them. Sections already installed (in memory or on disk) are skipped: their FULL data is the
     * result, and a snapshot must not make FEATURES run again.
     */
    private void restoreCarverSnapshots(ChunkPos chunkPos) {
        if (this.carverSnapshots == null) {
            return;
        }
        Map<Integer, LevelChunkSection> snapshots = this.carverSnapshots.load(chunkPos);
        if (!snapshots.isEmpty()) {
            this.carverRecordColumns.add(chunkPos.toLong());
        }
        for (Map.Entry<Integer, LevelChunkSection> entry : snapshots.entrySet()) {
            SectionPos pos = SectionPos.of(chunkPos.x, entry.getKey(), chunkPos.z);
            if (this.generatedSections.containsAtLeast(pos, SectionStatus.CARVERS)
                    || this.store.get(pos.asLong()) != null
                    || this.store.getStorage().isOnDisk(pos.asLong())) {
                continue;
            }
            this.generatedSections.publish(pos, entry.getValue(), SectionStatus.CARVERS);
        }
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
        ColumnWindow.cover(chunk, sectionY);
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

        if (materializeBlocks && generated == null && this.isAwaitingGeneration(pos)) {
            // No placeholder for a managed section that is still being generated: generation
            // installs the real section, and a placeholder would accept writes it then replaces.
            return;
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
                if (storedSection(data) == null && section.hasOnlyAir()) {
                    // An air section's only content is its biomes, and dematerializing drops it
                    // with them: the placeholder's default plains became FULL here (plains spots
                    // in the abyss air). Noise biomes are exactly what generation gives it.
                    this.fillGeneratorBiomes(section, pos);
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
            updateHeightmapsForSection(chunk, SectionPosKey.y(pos), generated,
                    this.peekColumnMetadata(SectionPosKey.chunkKey(pos)));
            Map<BlockPos, CompoundTag> generatedTags = this.generatedBlockEntities.remove(pos);
            if (generatedTags != null) {
                generatedTags.forEach(data::putBlockEntity);
            }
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
        this.releaseAwaitingMaterialization(pos);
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
            this.queueSectionNetwork(chunk, pos, false, true);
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
            data = this.store.getOrCreate(pos, SectionStatus.FULL);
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
        // Air sections too: the client's placeholder for an unsent section has default (plains)
        // biomes, so its biome-dependent lighting, fog and sky were wrong there (the air under an
        // End island). An air section costs a few bytes.
        if (section != null) {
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
        // Release the region files of this level (flushes them first).
        if (this.store.getStorage() != null) {
            this.store.getStorage().close();
        }
        if (this.columnMetadata.storage() != null) {
            this.columnMetadata.storage().close();
        }
        if (this.carverSnapshots != null) {
            this.carverSnapshots.close();
        }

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
        this.pendingNetworkFirstTick.clear();
        this.pendingNetworkTickets.clear();
        this.accessTouchedThisTick.clear();
        this.columns.clear();
        this.columnSections.clear();
        this.blockEntitiesBySection.clear();
        this.generationColumns.clear();
        this.structureColumns.clear();
        this.columnMetadata.clear();
        this.deferredWriteBus.clear();
        this.generationDriver.cancelAll();
        this.generationFinishes.clear();
        this.generationColumnPins.clear();
        synchronized (this.generatedAccessLock) {
            this.pendingGeneratedAccess.clear();
            this.completedGeneratedAccess.clear();
            this.awaitingMaterialization.clear();
        }
        this.generatedSections.clear();
        this.generationDeferrals.clear();
        this.generatedBlockEntities.clear();
        this.writeProvenance.clear();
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
            if (!SectionWorldgenEntry.isManaged(this.level)) {
                this.store.getOrCreate(pos, SectionStatus.EMPTY);
            }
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

        if (this.isAwaitingGeneration(pos)) {
            // Managed and not generated yet: attaching the chunk's empty placeholder made it a
            // loaded section that accepted writes (the End podium) until generation replaced it.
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
        long start = System.nanoTime();
        try {
            return this.executeScheduledGenerationStage(
                    run,
                    generator,
                    randomState,
                    finalStateSource);
        } catch (RuntimeException exception) {
            return CompletableFuture.failedFuture(exception);
        } finally {
            GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.SERVER_PREP, start);
        }
    }

    // ponytail: sync metadata on the server thread, capped per tick; an async path would need a
    // vanilla NOISE ticket for the column (its step prepares metadata off-thread).
    private static final int FRESH_METADATA_PER_TICK = 2;
    private long freshMetadataTick = Long.MIN_VALUE;
    private int freshMetadataThisTick;

    /** Whether the unloaded column {@code chunkKey} has metadata, creating it within the per-tick cap. */
    private boolean ensureFreshColumnMetadata(long chunkKey) {
        if (this.level.getServer() instanceof net.minecraft.gametest.framework.GameTestServer
                || !SectionWorldgenEntry.isManaged(this.level)
                || this.getGenerationColumn(chunkKey) != null) {
            return true;
        }
        long tick = this.level.getGameTime();
        if (tick != this.freshMetadataTick) {
            this.freshMetadataTick = tick;
            this.freshMetadataThisTick = 0;
        }
        if (this.freshMetadataThisTick >= FRESH_METADATA_PER_TICK) {
            return false;
        }
        this.freshMetadataThisTick++;
        this.initializeColumnMetadata(chunkKey);
        return true;
    }

    private CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> executeScheduledGenerationStage(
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

        // Outside the level's build height there is nothing to generate, whether or not the column
        // is loaded. The fresh-column path used to generate and publish such sections (for example
        // the CARVERS neighbour below the bottom section), which admission never reserves.
        if (!this.isSectionYInRange(sectionPos)) {
            return CompletableFuture.completedFuture(outOfColumnSectionResult(run));
        }

        // A CARVERS dependency whose snapshot is already in the window is not regenerated: CARVERS
        // is deterministic, and every FEATURES request used to rebuild all 26 neighbours from EMPTY.
        if (targetStatus == SectionStatus.CARVERS
                && run.fromStatus().isBefore(SectionStatus.CARVERS)
                && this.generatedSections.getCarversSection(SectionPos.of(sectionPos)) != null) {
            return CompletableFuture.completedFuture(reusedCarversResult(run));
        }

        VanillaSectionGenerationSession session;
        if (column == null) {
            if (generator != null || finalStateSource != null) {
                this.generationDeferrals.put(sectionPos, new GenerationDeadlockReport.Deferral(
                        List.of(), List.of(SectionPosKey.chunkKey(sectionPos))));
                return CompletableFuture.completedFuture(deferredScheduledGeneration(
                        run,
                        run.fromStatus(),
                        "column is not loaded for section " + formatPos(sectionPos),
                        1));
            }
            // An unloaded neighbour column vanilla has not taken to its NOISE step has no metadata
            // yet; without it the session's column context is empty and SURFACE failed on it.
            // Create it here, as a request does for its own column, a few per tick.
            if (!this.ensureFreshColumnMetadata(SectionPosKey.chunkKey(sectionPos))) {
                return CompletableFuture.completedFuture(deferredScheduledGeneration(
                        run,
                        run.fromStatus(),
                        "column metadata is not ready for section " + formatPos(sectionPos),
                        1));
            }
            session = VanillaSectionGenerationSession.createFresh(
                    this.level,
                    new ChunkPos(SectionPosKey.x(sectionPos), SectionPosKey.z(sectionPos)),
                    sectionY);
        } else {
            LevelChunk chunk = column.getChunk();
            if (sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
                return CompletableFuture.completedFuture(outOfColumnSectionResult(run));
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
        // A FEATURES run for a section whose CARVERS snapshot is already in the window (built as
        // a neighbour's dependency) starts from that snapshot instead of regenerating its own
        // NOISE..CARVERS; the skipped stages are reported as completed.
        List<SectionStatus> reusedStatuses = List.of();
        if (fromStatus.isBefore(SectionStatus.CARVERS)
                && targetStatus.isAfter(SectionStatus.CARVERS)
                && this.generatedSections.getCarversSection(SectionPos.of(sectionPos)) != null) {
            reusedStatuses = reusedCarversResult(run).completedStatuses();
            fromStatus = SectionStatus.CARVERS;
        }
        SectionStatus effectiveFrom = fromStatus;
        if (fromStatus.isOrAfter(SectionStatus.NOISE)) {
            LevelChunkSection seed = fromStatus == SectionStatus.CARVERS
                    ? this.generatedSections.getCarversSection(SectionPos.of(sectionPos))
                    : this.generatedSections.getSection(SectionPos.of(sectionPos), fromStatus);
            if (seed == null) {
                effectiveFrom = SectionStatus.EMPTY;
            } else {
                // Work on a copy: the window's object stays the CARVERS snapshot that
                // neighbouring FEATURES read, so their result does not depend on whether this
                // section ran FEATURES first.
                session.replaceTargetSection(copySection(seed), fromStatus.isOrAfter(SectionStatus.NOISE));
                session.resumeFrom(fromStatus);
            }
        } else if (fromStatus.isAfter(SectionStatus.EMPTY)) {
            session.resumeFrom(fromStatus);
        }

        VanillaSectionGenerationPipeline pipeline = new VanillaSectionGenerationPipeline();
        SectionStatus from = effectiveFrom;
        boolean useWorkers = generator == null
                && finalStateSource == null
                && Config.SECTION_GENERATION_WORKERS.get()
                && SectionWorldgenEntry.isManaged(this.level)
                && targetStatus.isAfter(SectionStatus.BIOMES)
                && from.isBefore(targetStatus);
        if (!useWorkers) {
            SectionGenerationExecutor.SectionGenerationResult generated =
                    pipeline.generate(session, from, targetStatus).execution();
            return CompletableFuture.completedFuture(this.finishScheduledGenerationStage(
                    sectionPos, session, from, prependReused(sectionPos, run, reusedStatuses, generated)));
        }

        // Like vanilla's chunk steps: everything that touches the structure manager or live level
        // state runs here on the server thread; NOISE/SURFACE/CARVERS and FEATURES placement run
        // on the background worldgen executor; committing FEATURES' routed writes, applying writes
        // routed in from neighbours and publication come back to the server thread.
        SectionGenerationExecutor.SectionGenerationResult head = null;
        SectionStatus workerFrom = from;
        if (from.isBefore(SectionStatus.STRUCTURE_REFERENCES)) {
            head = pipeline.generate(session, from, SectionStatus.STRUCTURE_REFERENCES).execution();
            if (head.deferred() || !head.completedStatuses().contains(SectionStatus.STRUCTURE_REFERENCES)) {
                return CompletableFuture.completedFuture(
                        this.finishScheduledGenerationStage(sectionPos, session, from, head));
            }
            workerFrom = SectionStatus.STRUCTURE_REFERENCES;
        }
        session.prepareWorkerStages();
        boolean featuresOnWorker = targetStatus == SectionStatus.FEATURES && session.prepareFeatureWorker();

        SectionStatus workerStart = workerFrom;
        SectionStatus workerTarget = featuresOnWorker
                ? SectionStatus.FEATURES
                : targetStatus.isAfter(SectionStatus.CARVERS) ? SectionStatus.CARVERS : targetStatus;
        if (!workerStart.isBefore(workerTarget)) {
            // Nothing left for a worker (e.g. FEATURES from a snapshot whose structures are not
            // resolved yet): run the rest here, as before.
            SectionGenerationExecutor.SectionGenerationResult generated = mergeStageResults(
                    head, pipeline.generate(session, workerStart, targetStatus).execution());
            session.commitFeatures();
            return CompletableFuture.completedFuture(this.finishScheduledGenerationStage(
                    sectionPos, session, from, prependReused(sectionPos, run, reusedStatuses, generated)));
        }
        SectionGenerationExecutor.SectionGenerationResult mainHead = head;
        List<SectionStatus> reused = reusedStatuses;
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> workerPart = CompletableFuture.supplyAsync(
                Util.wrapThreadWithTaskName("maxy_section_gen", () ->
                        pipeline.generate(session, workerStart, workerTarget).execution()),
                Util.backgroundExecutor());
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> whole = workerPart
                .thenApplyAsync(body -> {
                    long finishStart = System.nanoTime();
                    try {
                    SectionGenerationExecutor.SectionGenerationResult merged = mergeStageResults(mainHead, body);
                    if (!merged.deferred()
                            && targetStatus.isAfter(workerTarget)
                            && merged.completedStatuses().contains(workerTarget)) {
                        merged = mergeStageResults(
                                merged, pipeline.generate(session, workerTarget, targetStatus).execution());
                    }
                    // Routed writes are published, routed-in writes applied and the section marked
                    // complete here, in server-thread order with every other section's commit.
                    session.commitFeatures();
                    return this.finishScheduledGenerationStage(
                            sectionPos, session, from, prependReused(sectionPos, run, reused, merged));
                    } finally {
                        GenerationTimings.record(
                                GenerationTimings.Path.SECTION, GenerationTimings.Stage.SERVER_FINISH, finishStart);
                    }
                }, this.generationFinishes::add);
        // The worker slot is free once the worker part is done; the server-thread finish only
        // waits for the next tick and must not hold an in-flight slot meanwhile.
        SectionGenerationScheduler scheduler = this.generationDriver.scheduler();
        workerPart.whenComplete((ignored, error) -> scheduler.releaseInFlightEarly(whole));
        return whole;
    }

    /**
     * Independent copy of a section's blocks. Vanilla {@code PalettedContainer.copy()} must not be
     * used for a copy that is written to: the copied palette keeps the original container as its
     * resize handler, so a write that grows the palette resizes the original and stores an index of
     * the original's palette in the copy (wrong blocks, or an out-of-range exception). Rebuilding
     * the container gives the copy its own palette and resize handler.
     */
    public static LevelChunkSection copySection(LevelChunkSection source) {
        PalettedContainer<BlockState> states = new PalettedContainer<>(
                Block.BLOCK_STATE_REGISTRY,
                Blocks.AIR.defaultBlockState(),
                PalettedContainer.Strategy.SECTION_STATES);
        // Bulk copy through vanilla's packet encoding: read() builds the palette with the new
        // container as its resize handler (PalettedContainer.copy() keeps the source's, so a
        // resize of the copy would write into the source). 4096 getAndSet calls cost ~10x more.
        PalettedContainer<BlockState> sourceStates = source.getStates();
        net.minecraft.network.FriendlyByteBuf buffer = new net.minecraft.network.FriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(sourceStates.getSerializedSize()));
        sourceStates.write(buffer);
        states.read(buffer);
        // Biomes are never written after NOISE, sharing the container is safe.
        return new LevelChunkSection(states, source.getBiomes());
    }

    /** Reports the stages skipped by reusing a CARVERS snapshot as completed. */
    private static SectionGenerationExecutor.SectionGenerationResult prependReused(
            long sectionPos,
            SectionGenerationRun run,
            List<SectionStatus> reusedStatuses,
            SectionGenerationExecutor.SectionGenerationResult generated) {
        if (reusedStatuses.isEmpty()) {
            return generated;
        }
        return mergeStageResults(new SectionGenerationExecutor.SectionGenerationResult(
                sectionPos, run.fromStatus(), SectionStatus.CARVERS, reusedStatuses,
                generated.access(), List.of(), null, null, 0), generated);
    }

    private static SectionGenerationExecutor.SectionGenerationResult mergeStageResults(
            @Nullable SectionGenerationExecutor.SectionGenerationResult head,
            SectionGenerationExecutor.SectionGenerationResult tail) {
        if (head == null) {
            return tail;
        }
        List<SectionStatus> completed = new ArrayList<>(head.completedStatuses());
        completed.addAll(tail.completedStatuses());
        return new SectionGenerationExecutor.SectionGenerationResult(
                tail.centerSection(),
                head.fromStatus(),
                tail.targetStatus(),
                List.copyOf(completed),
                tail.access(),
                tail.dependencyPositions(),
                tail.deferredStatus(),
                tail.deferralReason(),
                tail.deferredDependencyCount());
    }

    /** Server thread: maps deferrals, records block entities and publishes into the window. */
    private SectionGenerationExecutor.SectionGenerationResult finishScheduledGenerationStage(
            long sectionPos,
            VanillaSectionGenerationSession session,
            SectionStatus effectiveFrom,
            SectionGenerationExecutor.SectionGenerationResult execution) {
        SectionGenerationExecutor.SectionGenerationResult result = mapScheduledDeferral(session, execution);
        if (result.deferred()) {
            this.generationDeferrals.put(sectionPos, new GenerationDeadlockReport.Deferral(
                    session.deferralMissingSections(), session.deferralMissingColumns()));
        } else {
            this.generationDeferrals.remove(sectionPos);
        }
        SectionStatus achieved = lastCompletedStatus(result, effectiveFrom);
        if (result.completedStatuses().contains(SectionStatus.FEATURES)) {
            // Only a run that executed FEATURES owns the block entities; a run resumed at
            // FEATURES has an empty facade and must not wipe what was recorded earlier.
            this.recordGeneratedBlockEntities(sectionPos, session);
            WriteProvenance provenance = session.featureProvenance();
            if (provenance != null) {
                this.writeProvenance.put(sectionPos, provenance);
            }
        }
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

    private void recordGeneratedBlockEntities(long sectionPos, VanillaSectionGenerationSession session) {
        Map<BlockPos, CompoundTag> tags = new HashMap<>();
        for (BlockEntity blockEntity : session.targetChunk().generatedBlockEntities()) {
            tags.put(blockEntity.getBlockPos().immutable(),
                    blockEntity.saveWithFullMetadata(this.level.registryAccess()));
        }
        if (tags.isEmpty()) {
            this.generatedBlockEntities.remove(sectionPos);
        } else {
            this.generatedBlockEntities.put(sectionPos, tags);
        }
    }

    private static SectionGenerationExecutor.SectionGenerationResult reusedCarversResult(SectionGenerationRun run) {
        List<SectionStatus> completed = new ArrayList<>();
        for (SectionStatus status : VanillaSectionGenerationPipeline.stageOrder()) {
            if (status.isAfter(run.fromStatus()) && !status.isAfter(SectionStatus.CARVERS)) {
                completed.add(status);
            }
        }
        return new SectionGenerationExecutor.SectionGenerationResult(
                run.sectionPos(),
                run.fromStatus(),
                run.targetStatus(),
                List.copyOf(completed),
                run.access(),
                List.of(),
                null,
                null,
                0);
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

        @Override
        public boolean occupiesWindowSlot(long sectionPos, SectionStatus status) {
            // executeScheduledGenerationStage publishes CARVERS..FEATURES for in-range sections.
            return status.isOrAfter(SectionStatus.CARVERS)
                    && status.isBefore(SectionStatus.FULL)
                    && SectionRuntime.this.isSectionYInRange(sectionPos);
        }

        @Override
        public boolean tryReserveSections(long[] positions) {
            return SectionRuntime.this.generatedSections.tryReserve(positions);
        }

        @Override
        public void releaseReservedSections(long[] positions) {
            SectionRuntime.this.generatedSections.unreserve(positions);
        }

        @Override
        public void demandSections(long[] positions, int delta) {
            SectionRuntime.this.generatedSections.addDemand(positions, delta);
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

    private void fillGeneratorBiomes(LevelChunkSection section, long pos) {
        if (!SectionWorldgenEntry.isManaged(this.level)) {
            return;
        }
        net.minecraft.server.level.ServerChunkCache source = this.level.getChunkSource();
        section.fillBiomesFromNoise(source.getGenerator().getBiomeSource(), source.randomState().sampler(),
                SectionPosKey.x(pos) * 4, SectionPosKey.y(pos) * 4, SectionPosKey.z(pos) * 4);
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

    /** Section light changes from the light engine's thread (LightBroadcastMixin): {sectionPos, layer}. */
    private final java.util.concurrent.ConcurrentLinkedQueue<long[]> lightChanges = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public void recordLightChange(LightLayer layer, long sectionPos) {
        this.lightChanges.add(new long[] {sectionPos, layer == LightLayer.SKY ? 0L : 1L});
    }

    /**
     * Sends the light changes of loaded columns that are not ticking: vanilla broadcasts only those
     * of ticking chunks, and its chunk packets are the only other way light reaches the client.
     * The server's light is the client's: every change of a column a player tracks is sent.
     */
    private void flushLightChanges() {
        if (this.lightChanges.isEmpty()) {
            return;
        }
        int minLightSection = this.level.getLightEngine().getMinLightSection();
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<java.util.BitSet[]> byColumn = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        long[] change;
        while ((change = this.lightChanges.poll()) != null) {
            long chunkKey = SectionPosKey.chunkKey(change[0]);
            java.util.BitSet[] bits = byColumn.computeIfAbsent(chunkKey, ignored -> new java.util.BitSet[] {new java.util.BitSet(), new java.util.BitSet()});
            int index = SectionPos.y(change[0]) - minLightSection;
            if (index >= 0) {
                bits[(int) change[1]].set(index);
            }
        }
        net.minecraft.server.level.ChunkMap chunkMap = this.level.getChunkSource().chunkMap;
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<java.util.BitSet[]> entry : byColumn.long2ObjectEntrySet()) {
            long chunkKey = entry.getLongKey();
            if (!this.columns.containsKey(chunkKey)) {
                continue;
            }
            net.minecraft.server.level.ChunkHolder holder =
                    ((com.maxy.mixin.LightBroadcastMixin.Holders) chunkMap).maxy$visibleHolder(chunkKey);
            if (holder == null || holder.getTickingChunk() != null) {
                // Ticking: vanilla's broadcast sends it.
                continue;
            }
            ChunkPos chunkPos = new ChunkPos(chunkKey);
            List<ServerPlayer> players = chunkMap.getPlayers(chunkPos, false);
            if (players.isEmpty()) {
                continue;
            }
            net.minecraft.network.protocol.game.ClientboundLightUpdatePacket packet = new net.minecraft.network.protocol.game.ClientboundLightUpdatePacket(
                    chunkPos, this.level.getLightEngine(), entry.getValue()[0], entry.getValue()[1]);
            for (ServerPlayer player : players) {
                com.maxy.network.NetStats.lightSent();
                player.connection.send(packet);
            }
        }
    }

    /** Diagnostics: sky light flushes and the light engine checks they issued since the last report. */
    private int diagSkyFlushes;
    private int diagSkyChecks;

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
        this.diagSkyFlushes++;
        sources.drainDirtyColumns(index -> {
            this.diagSkyChecks++;
            int localX = index & 15;
            int localZ = index >> 4;
            int sourceY = sources.getLowestSourceY(localX, localZ);
            // Raised by the dark top: sourceY - 1 lies in an unloaded section, where the light
            // engine skips the check; the source itself is the bottom of a loaded section.
            int checkY = sources.getRawLowestSourceY(localX, localZ) < sourceY
                    ? sourceY
                    : Math.max(minBuildHeight, sourceY - 1);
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
