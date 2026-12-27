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
import com.maxy.section.generation.VanillaSectionGeneratorKind;
import com.maxy.section.generation.VanillaSectionGenerationSession;
import com.maxy.section.generation.IndexStructureManager;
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
    // Read by vanilla's worldgen threads (prepareColumnMetadataForGeneration), written by the server thread.
    // ServerLevel does not override equals/hashCode, so the map keys by identity as before.
    private static final java.util.concurrent.ConcurrentHashMap<ServerLevel, SectionRuntime> RUNTIMES =
            new java.util.concurrent.ConcurrentHashMap<>();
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
    private static final UUID SPAWN_VIEW_ID = new UUID(FORCED_VIEW_UUID_NAMESPACE - 1L, 0L);
    private static final long SPAWN_PREGEN_STALL_NANOS = 60_000_000_000L;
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
    private long spawnViewCenter = Long.MIN_VALUE;
    private int spawnViewRadius = -1;
    @Nullable
    private SectionTrackingView spawnView;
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
    /** Holds the columns of each view's far ring at STRUCTURE_REFERENCES (see FarShell). */
    private static final net.minecraft.server.level.TicketType<ChunkPos> FAR_SHELL_TICKET =
            net.minecraft.server.level.TicketType.create(
                    "maxy_far_shell", java.util.Comparator.comparingLong(ChunkPos::toLong));
    private final FarShell farShell = new FarShell(new FarShell.Tickets() {
        @Override
        public void add(long column) {
            ChunkPos pos = new ChunkPos(column);
            SectionRuntime.this.distanceManager().addTicket(FAR_SHELL_TICKET, pos, FAR_SHELL_LEVEL, pos);
        }

        @Override
        public void remove(long column) {
            ChunkPos pos = new ChunkPos(column);
            SectionRuntime.this.distanceManager().removeTicket(FAR_SHELL_TICKET, pos, FAR_SHELL_LEVEL, pos);
        }
    });
    /**
     * A far column's metadata reads its own structure references and its neighbours' starts within 8 chunks: at this
     * level vanilla's propagation holds that neighbourhood, as it does around its own view.
     */
    private static final int FAR_SHELL_LEVEL = net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_REFERENCES);
    private final ColumnMetadataStore columnMetadata;
    /** Columns as declared to the far ring and clients, with the metadata object they were read from (see readColumn). */
    private final Long2ObjectOpenHashMap<CachedColumn> cachedColumns = new Long2ObjectOpenHashMap<>();
    private static final int CACHED_COLUMN_LIMIT = 1 << 16;
    private record CachedColumn(ColumnMetadata metadata, net.minecraft.world.level.chunk.LevelChunk chunk,
            com.maxy.section.FarRingSections.Column column, BitSet air) {
    }
    /** Null when section persistence is disabled: CARVERS snapshots are then not persisted either. */
    @Nullable
    private final CarverSnapshotStorage carverSnapshots;
    /** Raw carver snapshot tags prefetched off the server thread during ChunkSerializer.read. */
    private final java.util.concurrent.ConcurrentHashMap<Long, java.util.Optional<CompoundTag>> prefetchedCarverTags =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Columns whose CARVERS record this session has written or restored (so it may need deleting). */
    private final LongOpenHashSet carverRecordColumns = new LongOpenHashSet();
    private final VanillaSectionDeferredWriteBus deferredWriteBus;
    /** The level's saved copy of the write bus (cross-section writes survive unloads and restarts). */
    private final PendingWriteData pendingWriteData;
    /** The late writes of unloaded columns, kept by the level (null without persistence: they then stay in memory). */
    @Nullable
    private final LateWriteStore lateWriteStore;
    @Nullable
    private final PendingSpillStore pendingSpillStore;
    private boolean spillAttached;
    private int lateWriteFlushCountdown;
    private static final int LATE_WRITE_FLUSH_TICKS = 40;
    private long persistedWriteVersion;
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
    /** The section keys the three per-section maps above (and generatedBlockEntities) hold or held, by column. */
    private final ColumnKeyIndex generatedKeysByColumn = new ColumnKeyIndex();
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
    /** Column metadata requests in flight, server thread only; a request waits for its structure neighbourhood. */
    private final Long2ObjectOpenHashMap<CompletableFuture<ColumnMetadata>> metadataRequests = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet metadataWaiting = new LongOpenHashSet();

    /**
     * TEMP diagnostics: the structure tickets, requests and metadata waits of columns outside every player's rings. A column
     * nobody needs any more should not keep any of them.
     */
    public String orphanState() {
        int tickets = 0;
        int ticketsOutside = 0;
        int requestsOutside = 0;
        int waitingOutside = 0;
        for (long key : this.structureColumnTickets) {
            tickets++;
            if (this.outsideEveryView(key)) {
                ticketsOutside++;
            }
        }
        for (long key : this.structureColumnRequests) {
            if (this.outsideEveryView(key)) {
                requestsOutside++;
            }
        }
        for (long key : this.metadataWaiting) {
            if (this.outsideEveryView(key)) {
                waitingOutside++;
            }
        }
        return "runtime=" + System.identityHashCode(this) + " views=" + this.viewRingStates.size() + " structureTickets=" + tickets + " ticketsOutside=" + ticketsOutside
                + " requestsOutside=" + requestsOutside + " waitingOutside=" + waitingOutside;
    }

    /**
     * TEMP diagnostics: the five oldest live generation tasks, with what they wait for (scheduled status, cancellation),
     * the holder's ticket level, and whether they are outside every player's rings.
     */
    public String liveTaskState() {
        java.util.List<java.util.Map.Entry<Object, String>> entries = new java.util.ArrayList<>(MaxYMeasure.LIVE_TASKS.entrySet());
        entries.sort(java.util.Comparator.comparingLong(e -> Long.parseLong(e.getValue().substring(0, e.getValue().indexOf('|')))));
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < Math.min(5, entries.size()); i++) {
            Object task = entries.get(i).getKey();
            ChunkPos pos = (ChunkPos) readField(task, "pos");
            net.minecraft.server.level.ChunkHolder holder = this.level.getChunkSource().chunkMap.getVisibleChunkIfPresent(pos.toLong());
            if (i == 0) {
                // The neighbours of the oldest task (radius 2): their latest status, and what waits on them here.
                // Per neighbour: latest status, ticket level, the statuses still open, the live task on it, its refs.
                java.util.Map<Long, String> liveOn = new java.util.HashMap<>();
                for (java.util.Map.Entry<Object, String> live : entries) {
                    ChunkPos livePos = (ChunkPos) readField(live.getKey(), "pos");
                    liveOn.put(livePos.toLong(), "task:" + readField(live.getKey(), "targetStatus") + "/sched:"
                            + readField(live.getKey(), "scheduledStatus"));
                }
                text.append(" neighbours:");
                for (int dz = -2; dz <= 2; dz++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        ChunkPos near = new ChunkPos(pos.x + dx, pos.z + dz);
                        long nearKey = near.toLong();
                        net.minecraft.server.level.ChunkHolder nearHolder =
                                this.level.getChunkSource().chunkMap.getVisibleChunkIfPresent(nearKey);
                        StringBuilder detail = new StringBuilder();
                        if (nearHolder == null) {
                            detail.append("none");
                        } else {
                            detail.append(String.valueOf(nearHolder.getLatestStatus()).replace("minecraft:", ""))
                                    .append(" L").append(nearHolder.getTicketLevel())
                                    .append(" refs").append(nearHolder.getGenerationRefCount());
                            StringBuilder open = new StringBuilder();
                            for (com.mojang.datafixers.util.Pair<net.minecraft.world.level.chunk.status.ChunkStatus,
                                    java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>> future
                                    : nearHolder.getAllFutures()) {
                                if (future.getSecond() != null && !future.getSecond().isDone()) {
                                    open.append(String.valueOf(future.getFirst()).replace("minecraft:", "")).append(',');
                                }
                            }
                            detail.append(" open[").append(open).append(']');
                        }
                        String live = liveOn.get(nearKey);
                        String marks = (this.metadataWaiting.contains(nearKey) ? "W" : "")
                                + (this.structureColumnRequests.contains(nearKey) ? "R" : "")
                                + (this.neighbourStartRequests.contains(nearKey) ? "S" : "");
                        text.append(" (").append(dx).append(',').append(dz).append(") ").append(detail)
                                .append(live == null ? "" : " " + live)
                                .append(marks.isEmpty() ? "" : " " + marks).append(';');
                    }
                }
                text.append(" scheduler: ").append(this.generationDriver.scheduler().deferralSummary());
                // TEMP: the stages the centre and its distance-1 and distance-2 neighbours have reached, and how long ago.
                text.append(" centreMarks: ").append(com.maxy.section.generation.ChunkStatusTimeline.marks(this.level, pos)).append(';');
                for (int dz = -2; dz <= 2; dz++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) == 0) {
                            continue;
                        }
                        ChunkPos near = new ChunkPos(pos.x + dx, pos.z + dz);
                        text.append(" (").append(dx).append(',').append(dz).append(") ")
                                .append(com.maxy.section.generation.ChunkStatusTimeline.marks(this.level, near)).append(';');
                    }
                }
                text.append(';');
            }
            text.append(" [").append(readField(task, "targetStatus")).append(" ").append(pos)
                    .append(" scheduled=").append(readField(task, "scheduledStatus"))
                    .append(" cancelled=").append(readField(task, "markedForCancellation"))
                    .append(" holder=").append(holder != null)
                    .append(" ticketLevel=").append(holder == null ? "-" : String.valueOf(holder.getTicketLevel()))
                    .append(" outsideViews=").append(this.outsideEveryView(pos.toLong())).append("]");
        }
        return text.toString();
    }

    /**
     * TEMP diagnostics: what waits in the main-thread queue. The sorter's queue for the main thread (by ticket level, the
     * chunk messages not yet handed over) and the chunk executor's pending runnables (by the class that defines them).
     */
    public String mainQueueState() {
        StringBuilder text = new StringBuilder();
        try {
            Object sorter = readField(this.level.getChunkSource().chunkMap, "queueSorter");
            java.util.Map<?, ?> queues = (java.util.Map<?, ?>) readField(sorter, "queues");
            for (java.util.Map.Entry<?, ?> entry : queues.entrySet()) {
                Object handle = entry.getKey();
                String name = String.valueOf(net.minecraft.util.thread.ProcessorHandle.class.getMethod("name").invoke(handle));
                if (!"main".equals(name)) {
                    continue;
                }
                Object queue = entry.getValue();
                java.util.List<?> levels = (java.util.List<?>) readField(queue, "taskQueue");
                int total = 0;
                StringBuilder perLevel = new StringBuilder();
                for (int level = 0; level < levels.size(); level++) {
                    java.util.Map<?, ?> byChunk = (java.util.Map<?, ?>) levels.get(level);
                    int count = 0;
                    for (Object list : byChunk.values()) {
                        count += ((java.util.List<?>) list).size();
                    }
                    total += count;
                    if (count > 0) {
                        perLevel.append(level).append(':').append(count).append(' ');
                    }
                }
                java.util.Set<?> acquired = (java.util.Set<?>) readField(queue, "acquired");
                text.append("sorterMain queued=").append(total).append(" acquired=").append(acquired.size())
                        .append(" byLevel[").append(perLevel.toString().trim()).append("] ");
            }
            Object executor = chunkMainThread(this.level);
            java.lang.reflect.Field pendingField = net.minecraft.util.thread.BlockableEventLoop.class.getDeclaredField("pendingRunnables");
            pendingField.setAccessible(true);
            java.util.Collection<?> pending = (java.util.Collection<?>) pendingField.get(executor);
            java.util.Map<String, Integer> byDefiner = new java.util.HashMap<>();
            for (Object task : pending) {
                String definer = task.getClass().getName();
                int cut = definer.indexOf("$$Lambda");
                definer = cut >= 0 ? definer.substring(0, cut) : definer;
                byDefiner.merge(definer.replaceAll("^.*\\.", ""), 1, Integer::sum);
            }
            text.append("executorPending=").append(pending.size()).append(" byDefiner=")
                    .append(byDefiner.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(8)
                            .map(e -> e.getKey() + ":" + e.getValue()).collect(java.util.stream.Collectors.joining(" ")));
        } catch (ReflectiveOperationException | RuntimeException failure) {
            text.append("unreadable ").append(failure);
        }
        return text.toString();
    }

    /** TEMP diagnostics: the live generation tasks whose neighbourhood cache holds this holder (and how many). */
    public String tasksHolding(net.minecraft.server.level.GenerationChunkHolder holder) {
        int count = 0;
        StringBuilder described = new StringBuilder();
        for (Object task : MaxYMeasure.LIVE_TASKS.keySet()) {
            if (!(readField(task, "cache") instanceof net.minecraft.util.StaticCache2D<?> raw)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            net.minecraft.util.StaticCache2D<net.minecraft.server.level.GenerationChunkHolder> cache =
                    (net.minecraft.util.StaticCache2D<net.minecraft.server.level.GenerationChunkHolder>) raw;
            boolean[] holds = {false};
            cache.forEach(neighbour -> {
                if (neighbour == holder) {
                    holds[0] = true;
                }
            });
            if (holds[0]) {
                count++;
                if (count <= 4) {
                    described.append(" [").append(readField(task, "targetStatus")).append("/sched:")
                            .append(readField(task, "scheduledStatus")).append(" centre:").append(readField(task, "pos")).append(']');
                }
            }
        }
        return count + " live tasks hold it:" + described;
    }

    private static Object readField(Object target, String name) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return "?";
        }
    }

    private boolean outsideEveryView(long chunkKey) {
        int x = ChunkPos.getX(chunkKey);
        int z = ChunkPos.getZ(chunkKey);
        for (ViewRingState state : this.viewRingStates.values()) {
            int dx = Math.abs(x - SectionPosKey.x(state.center()));
            int dz = Math.abs(z - SectionPosKey.z(state.center()));
            if (Math.max(dx, dz) <= state.rings().far() + 1) {
                return false;
            }
        }
        return true;
    }

    /** Dev: the request state, for a run that is stuck. */
    public String metadataStatus() {
        return "metadataRequests=" + this.metadataRequests.size() + " waiting=" + this.metadataWaiting.size()
                + " structureRequests=" + this.structureColumnRequests.size() + " structureTickets=" + this.structureColumnTickets.size()
                + " neighbourStartRequests=" + this.neighbourStartRequests.size() + " neighbourStarts=" + this.neighbourStarts.size()
                + " structureColumns=" + this.structureColumns.size() + " ready=" + this.structureRequestsReady
                + " missing=" + this.structureRequestsMissing + " generationFinishes=" + this.generationFinishes.size()
                + " stalls:" + this.stallReport();
    }

    /** TEMP diagnostics: why the first waiting columns wait, from the caches only (no requests are made). */
    private String stallReport() {
        StringBuilder report = new StringBuilder();
        int shown = 0;
        for (long column : this.metadataWaiting) {
            if (shown++ == 3) {
                break;
            }
            ChunkPos columnPos = new ChunkPos(column);
            VanillaSectionStructureIndex.ColumnStructureSource cacheOnly = pos -> {
                ColumnStore loaded = this.columns.get(pos.toLong());
                if (loaded != null) {
                    return VanillaSectionStructureIndex.ColumnStructureData.from(loaded.getChunk());
                }
                VanillaSectionStructureIndex.ColumnStructureData known = this.structureColumns.get(pos.toLong());
                return known != null ? known : this.neighbourStarts.get(pos.toLong());
            };
            VanillaSectionStructureIndex index = VanillaSectionStructureIndex.fromColumn(columnPos, cacheOnly);
            report.append(" [").append(columnPos)
                    .append(" waitingOn=").append(this.describeNeighbours(index.waitingColumns()))
                    .append(" missingStart=").append(this.describeNeighbours(index.missingStartColumns())).append("]");
        }
        return report.toString();
    }

    private String describeNeighbours(List<ChunkPos> neighbours) {
        StringBuilder text = new StringBuilder();
        for (ChunkPos neighbour : neighbours) {
            long key = neighbour.toLong();
            boolean requested = this.neighbourStartRequests.contains(key) || this.structureColumnRequests.contains(key);
            net.minecraft.server.level.ChunkHolder chunkHolder = this.level.getChunkSource().chunkMap.getVisibleChunkIfPresent(key);
            boolean holder = chunkHolder != null;
            StringBuilder open = new StringBuilder();
            if (chunkHolder != null) {
                open.append("latest=").append(chunkHolder.getLatestStatus()).append(" open=");
                for (com.mojang.datafixers.util.Pair<net.minecraft.world.level.chunk.status.ChunkStatus,
                        java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>> future
                        : chunkHolder.getAllFutures()) {
                    if (future.getSecond() != null && !future.getSecond().isDone()) {
                        open.append(future.getFirst()).append(' ');
                    }
                }
            }
            LongOpenHashSet waiters = this.structureWaiters.get(key);
            text.append(neighbour).append("(req=").append(requested).append(",holder=").append(holder)
                    .append(",").append(open)
                    .append(",refs=").append(this.structureColumns.containsKey(key))
                    .append(",starts=").append(this.neighbourStarts.containsKey(key))
                    .append(",loaded=").append(this.columns.containsKey(key))
                    .append(",waiters=").append(waiters == null ? 0 : waiters.size()).append(") ");
        }
        return text.toString().trim();
    }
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
    private final Long2IntOpenHashMap pendingDiskLoadsByChunk = new Long2IntOpenHashMap();
    private final Long2LongOpenHashMap restoredSkyDigestByChunk = new Long2LongOpenHashMap();
    private final Long2IntOpenHashMap skyLightDeferUntilTick = new Long2IntOpenHashMap();
    private final LongOpenHashSet dirtySkyChunks = new LongOpenHashSet();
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
        this.generationDriver.scheduler().setKnownEmpty(this.deferredWriteBus::isKnownEmpty);
        this.generationDriver.scheduler().setDependencySatisfied((depPos, requiredStatus) ->
                !this.isSectionYInRange(depPos)
                        || (requiredStatus == SectionStatus.CARVERS
                                && this.generatedSections.getCarversSection(SectionPos.of(depPos)) != null));
        this.deferredWriteBus.setLateWriteListener(this::onLateWritePublished);
        this.lateWriteStore = createLateWriteStore(level);
        this.pendingSpillStore = createPendingSpillStore(level);
        this.pendingWriteData = level.getDataStorage().computeIfAbsent(PendingWriteData.FACTORY, PendingWriteData.NAME);
        this.pendingWriteData.restoreInto(this.deferredWriteBus, this.lateWriteStore != null);
        this.pendingWriteData.bind(this.deferredWriteBus);
        this.persistedWriteVersion = this.deferredWriteBus.version();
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
    private static PendingSpillStore createPendingSpillStore(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (server == null || level.registryAccess() == null) {
            return null;
        }
        return new PendingSpillStore(server.getWorldPath(LevelResource.ROOT), level.dimension(), level.registryAccess());
    }

    @Nullable
    private static LateWriteStore createLateWriteStore(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (server == null || level.registryAccess() == null) {
            return null;
        }
        return new LateWriteStore(server.getWorldPath(LevelResource.ROOT), level.dimension(), level.registryAccess());
    }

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
        // The runtimes stay registered through vanilla's stop loop: the chunks still waiting on them are answered
        // (as failures), and the loop does not see them as work forever. They close when their level unloads.
        beginShutdown();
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

        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.neighbourMiss(chunkKey); // TEMP measurement
        }
        if (!this.structureReadOnly) {
            this.requestStructureColumn(pos);
        }
        // The caller keeps the column waiting; the request's completion wakes it.
        return null;
    }

    /**
     * A structure neighbour's data for a column that waits on it. Only the neighbour's starts are read, and they are
     * final at STRUCTURE_STARTS, so the neighbour is brought to that status alone: asking for STRUCTURE_REFERENCES
     * would also make it wait for its own 17x17 neighbourhood at STRUCTURE_STARTS.
     */
    @Nullable
    private VanillaSectionStructureIndex.ColumnStructureData getNeighbourStructureData(ChunkPos pos) {
        long chunkKey = pos.toLong();
        ColumnStore loaded = this.columns.get(chunkKey);
        if (loaded != null) {
            return VanillaSectionStructureIndex.ColumnStructureData.from(loaded.getChunk());
        }
        VanillaSectionStructureIndex.ColumnStructureData known = this.structureColumns.get(chunkKey);
        if (known == null) {
            known = this.neighbourStarts.get(chunkKey);
        }
        if (known != null) {
            return known;
        }
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.neighbourMiss(chunkKey); // TEMP measurement
        }
        if (!this.structureReadOnly) {
            this.requestNeighbourStarts(pos);
        }
        return null;
    }

    /**
     * Brings a neighbour column to STRUCTURE_REFERENCES without blocking the server thread.
     * A blocking getChunk here waited for the column's whole structure-start neighbourhood (17x17
     * columns) behind the worldgen backlog and froze the server for tens of seconds. Like vanilla's
     * async chunk consumers, a ticket holds the column while its future completes (getChunkFuture's
     * own UNKNOWN ticket expires after one tick).
     */
    /** Neighbour columns whose STRUCTURE_REFERENCES ticket is held until their structure data is read. */
    private final LongOpenHashSet structureColumnTickets = new LongOpenHashSet();
    /** Neighbour columns asked for STRUCTURE_STARTS (the only status a neighbour's data is read at), and their tickets. */
    private final LongOpenHashSet neighbourStartRequests = new LongOpenHashSet();
    private final LongOpenHashSet neighbourStartTickets = new LongOpenHashSet();
    private final Long2ObjectOpenHashMap<VanillaSectionStructureIndex.ColumnStructureData> neighbourStarts =
            new Long2ObjectOpenHashMap<>();
    /** Columns whose metadata waits, by what they wait for: the column's data arriving wakes them (no polling). */
    private final Long2ObjectOpenHashMap<LongOpenHashSet> structureWaiters = new Long2ObjectOpenHashMap<>();
    /** Delay before a structure request that came back unfinished is asked again (only while a column waits on it). */
    private static final int STRUCTURE_RETRY_MILLIS = 250;
    /** Structure requests to ask again after the next distance update (see tickGeneration). Server thread only. */
    private final ArrayDeque<Runnable> afterDistanceUpdate = new ArrayDeque<>();
    /** Delay before a request is asked again when its holder did not exist yet (the ticket creates it on a tick). */
    private static final int STRUCTURE_HOLDER_RETRY_MILLIS = 20;
    /** TEMP experiment F: set while the per-tick check runs (it reads the caches and makes no structure requests). */
    private boolean structureReadOnly;
    private int structureRequestsReady;
    private int structureRequestsMissing;

    private void requestStructureColumn(ChunkPos pos) {
        this.requestStructureStatus(pos, ChunkStatus.STRUCTURE_REFERENCES,
                this.structureColumnRequests, this.structureColumnTickets);
    }

    /**
     * HIGH-RISK (not measured): a waiting column's work is bounded by its 17x17 neighbourhood, but the work each
     * neighbour does may grow with the column's sections, so with the world height (maxy_tall has far more sections
     * than the overworld). Measure the per-column time against height before relying on this path.
     */
    private void requestNeighbourStarts(ChunkPos pos) {
        this.requestStructureStatus(pos, ChunkStatus.STRUCTURE_STARTS,
                this.neighbourStartRequests, this.neighbourStartTickets);
    }

    /**
     * TEMP measurement: the lowest level the MaxY structure tickets of this runtime give the chunk. A ticket gives its
     * level plus the chessboard distance to the chunk. Integer.MAX_VALUE when there is none. Remove after the measurement.
     */
    public int maxyLevelAt(long chunkKey) {
        int x = net.minecraft.world.level.ChunkPos.getX(chunkKey);
        int z = net.minecraft.world.level.ChunkPos.getZ(chunkKey);
        int refLevel = net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_REFERENCES);
        int startLevel = net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS);
        int best = Integer.MAX_VALUE;
        for (long key : this.structureColumnTickets.toLongArray()) {
            best = Math.min(best, refLevel + chessboard(x, z, key));
        }
        for (long key : this.neighbourStartTickets.toLongArray()) {
            best = Math.min(best, startLevel + chessboard(x, z, key));
        }
        return best;
    }

    /**
     * TEMP measurement: the chessboard distance at which the structure-reference tickets (index 0) or the starts tickets
     * (index 1) give exactly this level, or -1 when they do not. Remove after the measurement.
     */
    public int[] maxyBindingDistances(long chunkKey, int level) {
        int x = net.minecraft.world.level.ChunkPos.getX(chunkKey);
        int z = net.minecraft.world.level.ChunkPos.getZ(chunkKey);
        int refDistance = level - net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_REFERENCES);
        int startDistance = level - net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS);
        boolean refBinds = refDistance >= 0 && anyAtDistance(this.structureColumnTickets.toLongArray(), x, z, refDistance);
        boolean startBinds = startDistance >= 0 && anyAtDistance(this.neighbourStartTickets.toLongArray(), x, z, startDistance);
        return new int[] {refBinds ? refDistance : -1, startBinds ? startDistance : -1};
    }

    private static boolean anyAtDistance(long[] keys, int x, int z, int distance) {
        for (long key : keys) {
            if (chessboard(x, z, key) == distance) {
                return true;
            }
        }
        return false;
    }

    private static int chessboard(int x, int z, long key) {
        return Math.max(Math.abs(net.minecraft.world.level.ChunkPos.getX(key) - x),
                Math.abs(net.minecraft.world.level.ChunkPos.getZ(key) - z));
    }

    /**
     * TEMP measurement: whether this chunk holds a structure ticket of this runtime (0), a neighbour does (1), or
     * neither does (2). Remove after the measurement.
     */
    public int maxyTicketRelation(long chunkKey) {
        if (this.structureColumnTickets.contains(chunkKey) || this.neighbourStartTickets.contains(chunkKey)) {
            return 0;
        }
        int x = net.minecraft.world.level.ChunkPos.getX(chunkKey);
        int z = net.minecraft.world.level.ChunkPos.getZ(chunkKey);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long key = net.minecraft.world.level.ChunkPos.asLong(x + dx, z + dz);
                if (this.structureColumnTickets.contains(key) || this.neighbourStartTickets.contains(key)) {
                    return 1;
                }
            }
        }
        return 2;
    }

    /**
     * Brings a column to {@code target} for the structure data that waits on it. The completion wakes the columns that
     * wait on it, or asks again after a delay when it came back unfinished.
     */
    private void requestStructureStatus(ChunkPos pos, ChunkStatus target,
            LongOpenHashSet inFlight, LongOpenHashSet tickets) {
        long chunkKey = pos.toLong();
        if (this.closing || !this.level.getServer().isSameThread() || !inFlight.add(chunkKey)) {
            return;
        }
        int ticketLevel = net.minecraft.server.level.ChunkLevel.byStatus(target);
        net.minecraft.server.level.DistanceManager distanceManager =
                ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) this.level.getChunkSource()).maxy$distanceManager();
        // The ticket is what makes the column generate; it is released only once its data is read.
        // Releasing it on an unfinished request left the column ungenerated, so it never completed.
        boolean newTicket = tickets.add(chunkKey);
        if (newTicket) {
            if (com.maxy.section.MaxYMeasure.ENABLED) {
                // TEMP measurement: a new ticket on a holder still waiting to unload revives it.
                net.minecraft.server.level.ChunkMap countedChunkMap =
                        ((net.minecraft.server.level.ServerChunkCache) this.level.getChunkSource()).chunkMap;
                com.maxy.section.MaxYMeasure.TICKET_ADDED.incrementAndGet();
                if (((com.maxy.mixin.ChunkMapStopAccessor) (Object) countedChunkMap).maxy$pendingUnloads().containsKey(chunkKey)) {
                    com.maxy.section.MaxYMeasure.TICKET_REVIVES.incrementAndGet();
                }
                // TEMP measurement: does this ticket raise the column's level (vanilla does not hold it at this level)?
                net.minecraft.server.level.ChunkHolder before =
                        ((com.maxy.mixin.ChunkMapStopAccessor) (Object) countedChunkMap).maxy$updatingHolder(chunkKey);
                int levelBefore = before == null ? 99 : before.getTicketLevel();
                int playerDistance = Integer.MAX_VALUE;
                for (net.minecraft.server.level.ServerPlayer player : this.level.players()) {
                    ChunkPos playerChunk = player.chunkPosition();
                    playerDistance = Math.min(playerDistance,
                            Math.max(Math.abs(playerChunk.x - pos.x), Math.abs(playerChunk.z - pos.z)));
                }
                com.maxy.section.MaxYMeasure.classifyTicket(
                        this.measureMetaColumn == Long.MIN_VALUE ? -1L : this.measureMetaColumn,
                        target == ChunkStatus.STRUCTURE_REFERENCES, ticketLevel, levelBefore, playerDistance);
            }
            distanceManager.addTicket(STRUCTURE_COLUMN_TICKET, pos, ticketLevel, pos);
        }
        // ServerChunkCache.getChunkFuture blocks the server thread on the main thread, whatever its flag: the
        // holder's own scheduling does not. A missing holder is created by the ticket on a later tick.
        net.minecraft.server.level.ServerChunkCache cache = this.level.getChunkSource();
        net.minecraft.server.level.ChunkHolder holder = cache.chunkMap.getVisibleChunkIfPresent(chunkKey);
        if (holder == null) {
            // The ticket just added creates the holder on the next distance update: ask again after one tick.
            inFlight.remove(chunkKey);
            if (com.maxy.section.MaxYMeasure.ENABLED) {
                com.maxy.section.MaxYMeasure.holderMissing(); // TEMP measurement
            }
            this.scheduleStructureRetry(pos, target, STRUCTURE_HOLDER_RETRY_MILLIS);
            return;
        }
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.requestStarted(chunkKey,
                    !com.maxy.section.generation.ChunkStatusTimeline.reached(this.level, pos, 0)); // TEMP measurement
        }
        holder.scheduleChunkGenerationTask(target, cache.chunkMap)
                .whenCompleteAsync((result, error) -> {
                    inFlight.remove(chunkKey);
                    ChunkAccess chunk = error == null && result != null && result.isSuccess() ? result.orElse(null) : null;
                    if (com.maxy.section.MaxYMeasure.ENABLED) {
                        com.maxy.section.MaxYMeasure.requestDone(chunkKey, chunk != null); // TEMP measurement
                    }
                    if (chunk == null) {
                        // Not generated yet (its own dependencies are not done): asked again after a delay.
                        this.structureRequestsMissing++;
                        if (com.maxy.section.MaxYMeasure.ENABLED) {
                            com.maxy.section.MaxYMeasure.structureMissing(); // TEMP measurement
                            com.maxy.section.MaxYMeasure.recordEmpty(this.describeEmpty(target, chunkKey, holder, error, result)); // TEMP measurement
                        }
                        // "Unloaded chunk" means the holder's status is not there yet (the ticket is not applied): sooner.
                        boolean notYetAllowed = error == null && result instanceof net.minecraft.server.level.ChunkResult.Fail<ChunkAccess> fail
                                && "Unloaded chunk".equals(fail.getError());
                        if (notYetAllowed) {
                            // The holder's allowed status changes on a distance update (once per tick): ask again after it.
                            this.afterDistanceUpdate.add(() -> {
                                if (!this.closing && this.hasLiveWaiter(chunkKey)) {
                                    this.requestStructureStatus(pos, target, inFlight, tickets);
                                }
                            });
                        } else {
                            this.scheduleStructureRetry(pos, target, STRUCTURE_RETRY_MILLIS);
                        }
                        return;
                    }
                    this.structureRequestsReady++;
                    distanceManager.removeTicket(STRUCTURE_COLUMN_TICKET, pos, ticketLevel, pos);
                    tickets.remove(chunkKey);
                    if (com.maxy.section.MaxYMeasure.ENABLED) {
                        com.maxy.section.MaxYMeasure.neighbourArrived(chunkKey); // TEMP measurement
                    }
                    VanillaSectionStructureIndex.ColumnStructureData data =
                            VanillaSectionStructureIndex.ColumnStructureData.from(chunk);
                    if (target == ChunkStatus.STRUCTURE_REFERENCES) {
                        this.structureColumns.put(chunkKey, data);
                    } else {
                        this.neighbourStarts.put(chunkKey, data);
                    }
                    this.generationDriver.notifyColumnAvailable(chunkKey);
                    this.wakeStructureWaiters(chunkKey);
                }, chunkMainThread(this.level));
    }

    /** TEMP diagnostics: why an empty structure request came back (its error, and whether its holder is still the one). */
    private String describeEmpty(ChunkStatus target, long chunkKey, net.minecraft.server.level.ChunkHolder held,
            Throwable error, net.minecraft.server.level.ChunkResult<ChunkAccess> result) {
        String reason;
        if (error != null) {
            reason = "exception " + error.getClass().getSimpleName();
        } else if (result == null) {
            reason = "nullResult";
        } else if (result instanceof net.minecraft.server.level.ChunkResult.Fail<ChunkAccess> fail) {
            String text = fail.getError();
            reason = "fail " + (text.length() > 60 ? text.substring(0, 60) : text);
        } else {
            reason = "notSuccess";
        }
        net.minecraft.server.level.ChunkHolder now = this.level.getChunkSource().chunkMap.getVisibleChunkIfPresent(chunkKey);
        return target + " | " + reason + " | sameHolder=" + (now == held) + " visible=" + (now != null)
                + " ticketLevelAtRequest=" + held.getTicketLevel() + " latest=" + held.getLatestStatus()
                + " allowedAtLevel=" + net.minecraft.server.level.ChunkLevel.generationStatus(held.getTicketLevel())
                + " allowedAt35=" + net.minecraft.server.level.ChunkLevel.generationStatus(35)
                + " allowedAt34=" + net.minecraft.server.level.ChunkLevel.generationStatus(34)
                + " runtime=" + System.identityHashCode(this) + " tickets=[" + this.describeTickets(chunkKey) + "]";
    }

    /** TEMP diagnostics: the tickets on a chunk (type and level), read from the distance manager's map. */
    private String describeTickets(long chunkKey) {
        try {
            net.minecraft.server.level.DistanceManager distanceManager =
                    ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) this.level.getChunkSource()).maxy$distanceManager();
            java.lang.reflect.Field field = net.minecraft.server.level.DistanceManager.class.getDeclaredField("tickets");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>>> map =
                    (it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>>>)
                            field.get(distanceManager);
            net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>> set = map.get(chunkKey);
            StringBuilder text = new StringBuilder();
            if (set != null) {
                for (net.minecraft.server.level.Ticket<?> ticket : set) {
                    text.append(ticket.getType()).append('@').append(ticket.getTicketLevel()).append(' ');
                }
            }
            return text.toString().trim();
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return "unreadable " + failure.getClass().getSimpleName();
        }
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
     * The one path that creates column metadata: generated on a background thread from the column's
     * structure index (no chunk loads), then published on the server thread. Completed when the
     * metadata already exists. Server thread only.
     */
    public CompletableFuture<ColumnMetadata> requestColumnMetadata(long chunkKey) {
        CompletableFuture<ColumnMetadata> inFlight = this.metadataRequests.get(chunkKey);
        if (inFlight != null) {
            return inFlight;
        }
        if (this.noiseRangeViolation != null) {
            requestCrash(this.noiseRangeViolation);
            return CompletableFuture.failedFuture(
                    new ColumnMetadataUnavailableException(chunkKey, this.noiseRangeViolation));
        }
        ColumnMetadata existing = this.columnMetadata.get(chunkKey);
        if (existing == null) {
            existing = this.loadColumnMetadata(chunkKey);
        }
        if (existing != null && !this.needsNoiseProfile(existing)) {
            return CompletableFuture.completedFuture(existing);
        }
        if (this.closing) {
            // Nothing ticks the waits again once the server is stopping: fail now, as abandonColumnRequests does.
            return CompletableFuture.failedFuture(
                    new ColumnMetadataUnavailableException(chunkKey, "the server is stopping"));
        }
        CompletableFuture<ColumnMetadata> future = new CompletableFuture<>();
        this.metadataRequests.put(chunkKey, future);
        this.startMetadataGeneration(chunkKey, future);
        return future;
    }

    /** TEMP measurement: columns held by the far shell. */
    public int farShellColumnsForMeasure() {
        return this.farShell.heldColumns();
    }

    private net.minecraft.server.level.DistanceManager distanceManager() {
        return ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) this.level.getChunkSource()).maxy$distanceManager();
    }

    /** Starts the background generation once the column's structure neighbourhood is known; otherwise waits. */
    // TEMP measurement: the metadata column whose structure lookups are running (for the ticket classification).
    private long measureMetaColumn = Long.MIN_VALUE;

    private void startMetadataGeneration(long chunkKey, CompletableFuture<ColumnMetadata> future) {
        long previous = this.measureMetaColumn;
        this.measureMetaColumn = chunkKey;
        try {
            this.startMetadataGenerationMeasured(chunkKey, future);
        } finally {
            this.measureMetaColumn = previous;
        }
    }

    private void startMetadataGenerationMeasured(long chunkKey, CompletableFuture<ColumnMetadata> future) {
        ChunkPos columnPos = new ChunkPos(chunkKey);
        // No structure set can place a start near the column: nothing to read, so nothing to wait for.
        VanillaSectionStructureIndex index = null;
        if (this.mayHaveStructureStarts(columnPos)) {
            // The column's own data is read at STRUCTURE_REFERENCES, each neighbour's at STRUCTURE_STARTS.
            VanillaSectionStructureIndex.ColumnStructureSource source =
                    pos -> pos.equals(columnPos) ? this.getColumnStructureData(pos) : this.getNeighbourStructureData(pos);
            index = VanillaSectionStructureIndex.fromColumn(columnPos, source);
            if (!index.resolutionComplete()) {
                this.metadataWaiting.add(chunkKey);
                // Waits on what the index is missing: each request made while it was built wakes this column.
                for (ChunkPos waitedFor : index.waitingColumns()) {
                    this.addStructureWaiter(waitedFor.toLong(), chunkKey);
                }
                for (ChunkPos waitedFor : index.missingStartColumns()) {
                    this.addStructureWaiter(waitedFor.toLong(), chunkKey);
                }
                return;
            }
        }
        this.metadataWaiting.remove(chunkKey);
        VanillaSectionStructureIndex structures = index;
        ServerLevel serverLevel = this.level;
        net.minecraft.world.level.chunk.ChunkGenerator generator = serverLevel.getChunkSource().getGenerator();
        RandomState randomState = serverLevel.getChunkSource().randomState();
        CompletableFuture.supplyAsync(
                        Util.wrapThreadWithTaskName("maxy_column_metadata", () -> ColumnMetadata.generate(
                                serverLevel, columnPos, generator, randomState,
                                IndexStructureManager.create(serverLevel, structures))),
                        Util.backgroundExecutor())
                .whenCompleteAsync((generated, error) -> {
                    this.metadataRequests.remove(chunkKey);
                    if (error != null) {
                        MaxYMod.LOGGER.warn("MaxY: column metadata of {} failed", columnPos, error);
                        future.completeExceptionally(error);
                        return;
                    }
                    this.columnMetadata.put(generated);
                    this.markVisibilityDirty();
                    this.columnMetadata.saveAsync(generated);
                    // A generation context built from the stale record would keep serving it.
                    this.generationColumns.remove(chunkKey);
                    future.complete(generated);
                }, chunkMainThread(this.level));
    }


    /**
     * Starts the requests that ticks start (metadata generation, structure columns). The initial spawn search
     * waits for chunks before the first tick, so a wait on those requests starts them itself.
     */
    /**
     * The level is closing. Vanilla's stopServer loops until ChunkMap.hasWork() is false, which waits for every
     * ticket and queued chunk task. The structure tickets and retries of this runtime would keep that loop running
     * (a neighbour that does not load again keeps its ticket), so they end here. Metadata waits fail, and the chunks
     * waiting on them fail with them: the server is not going to start them.
     */
    private void abandonColumnRequests() {
        this.farShell.clear();
        this.contextWorkingSet.clear();
        net.minecraft.server.level.DistanceManager distanceManager =
                ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) this.level.getChunkSource()).maxy$distanceManager();
        int ticketLevel = net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_REFERENCES);
        for (long chunkKey : this.structureColumnTickets.toLongArray()) {
            ChunkPos pos = new ChunkPos(chunkKey);
            distanceManager.removeTicket(STRUCTURE_COLUMN_TICKET, pos, ticketLevel, pos);
        }
        this.structureColumnTickets.clear();
        int startLevel = net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS);
        for (long chunkKey : this.neighbourStartTickets.toLongArray()) {
            ChunkPos pos = new ChunkPos(chunkKey);
            distanceManager.removeTicket(STRUCTURE_COLUMN_TICKET, pos, startLevel, pos);
        }
        this.neighbourStartTickets.clear();
        this.neighbourStartRequests.clear();
        this.structureWaiters.clear();
        this.metadataWaiting.clear();
        for (var entry : this.metadataRequests.long2ObjectEntrySet()) {
            entry.getValue().completeExceptionally(
                    new ColumnMetadataUnavailableException(entry.getLongKey(), "the server is stopping"));
        }
        this.metadataRequests.clear();
    }

    private void pumpColumnRequests() {
        if (this.closing) {
            return;
        }
        this.pumpMetadataRequests();
    }

    /**
     * Retries pumpColumnRequests on the chunk main thread shortly after: a neighbour's ticket is only processed
     * by the distance manager, which the chunk main thread runs while it waits, so one pump is not enough.
     */
    /** Registers a column as waiting on {@code waitedFor}'s structure data. */
    private void addStructureWaiter(long waitedFor, long column) {
        this.structureWaiters.computeIfAbsent(waitedFor, key -> new LongOpenHashSet()).add(column);
    }

    /** Whether a column still waits on this neighbour (a retry for a neighbour nobody waits on is dropped). */
    private boolean hasLiveWaiter(long chunkKey) {
        LongOpenHashSet waiters = this.structureWaiters.get(chunkKey);
        if (waiters == null) {
            return false;
        }
        for (long column : waiters) {
            if (this.metadataWaiting.contains(column)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A structure request that came back unfinished is asked again after {@link #STRUCTURE_RETRY_MILLIS}, and only
     * while a column still waits on it. This replaces asking every waiting column again on every tick.
     */
    private void scheduleStructureRetry(ChunkPos pos, ChunkStatus target, int delayMillis) {
        if (this.closing) {
            return;
        }
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.RETRIES.incrementAndGet(); // TEMP measurement
        }
        java.util.concurrent.CompletableFuture.delayedExecutor(delayMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
                .execute(() -> chunkMainThread(this.level).execute(() -> {
                    if (this.closing || !this.hasLiveWaiter(pos.toLong())) {
                        return;
                    }
                    if (target == ChunkStatus.STRUCTURE_REFERENCES) {
                        this.requestStructureColumn(pos);
                    } else {
                        this.requestNeighbourStarts(pos);
                    }
                }));
    }

    /** A column's structure data arrived: the columns that waited on it are resolved again now (server thread). */
    private void wakeStructureWaiters(long chunkKey) {
        LongOpenHashSet waiters = this.structureWaiters.remove(chunkKey);
        if (waiters == null) {
            return;
        }
        for (long column : waiters) {
            if (!this.metadataWaiting.contains(column)) {
                continue;
            }
            CompletableFuture<ColumnMetadata> future = this.metadataRequests.get(column);
            if (future == null) {
                this.metadataWaiting.remove(column);
            } else {
                this.startMetadataGeneration(column, future);
            }
        }
    }
    /** Set when the level closes: nothing reschedules column requests, which would keep the stop loop running. */
    /** Read on the worldgen threads (prepareColumnMetadataForGeneration), set by the server thread. */
    private volatile boolean closing;

    private void pumpMetadataRequests() {
        if (this.metadataWaiting.isEmpty()) {
            return;
        }
        for (LongIterator iterator = new LongOpenHashSet(this.metadataWaiting).iterator(); iterator.hasNext(); ) {
            long chunkKey = iterator.nextLong();
            CompletableFuture<ColumnMetadata> future = this.metadataRequests.get(chunkKey);
            if (future == null) {
                this.metadataWaiting.remove(chunkKey);
                continue;
            }
            this.startMetadataGeneration(chunkKey, future);
        }
    }

    /**
     * False when no structure set can place a start within the structure-reference radius. The placement
     * checks are deterministic and load nothing; a true answer only means a start is possible.
     */
    private boolean mayHaveStructureStarts(ChunkPos columnPos) {
        return VanillaSectionStructureIndex.mayHaveStarts(
                ((com.maxy.mixin.ChunkMapGeneratorStateAccessor) this.level.getChunkSource().chunkMap).maxy$generatorState(), columnPos);
    }


    private boolean needsNoiseProfile(ColumnMetadata metadata) {
        return metadata.noiseProfile() == null
                && this.level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator;
    }

    /** GameTest fixtures only: full-column metadata, generated and persisted on the calling thread. */
    public ColumnMetadata initializeColumnMetadataSyncForTests(long chunkKey) {
        ColumnMetadata existing = this.columnMetadata.get(chunkKey);
        if (existing != null && !this.needsNoiseProfile(existing)) {
            return existing;
        }
        ChunkPos columnPos = new ChunkPos(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey));
        ColumnMetadata generated = ColumnMetadata.generate(this.level, columnPos);
        if (!this.columnMetadata.save(generated)) {
            throw new ColumnMetadataUnavailableException(chunkKey, "failed to persist column metadata");
        }
        this.generationColumns.remove(chunkKey);
        return generated;
    }

    /** GameTest fixtures only: surface-only metadata for the flat test generator. */
    public ColumnMetadata initializeColumnMetadataForTest(long chunkKey) {
        ColumnMetadata existing = this.columnMetadata.get(chunkKey);
        if (existing != null) {
            return existing;
        }
        ChunkPos columnPos = new ChunkPos(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey));
        ColumnMetadata generated = ColumnMetadata.generateSurfaceOnly(this.level, columnPos);
        this.columnMetadata.put(generated);
        this.markVisibilityDirty();
        return generated;
    }

    /** Vanilla's noise step waits for the column's metadata, which comes from {@link #requestColumnMetadata}. */
    public static CompletableFuture<Void> prepareColumnMetadataForGeneration(ServerLevel level, ChunkPos columnPos) {
        SectionRuntime runtime = RUNTIMES.get(level);
        if (runtime == null) {
            return CompletableFuture.failedFuture(new ColumnMetadataUnavailableException(
                    columnPos.toLong(), "no MaxY runtime is registered for the level"));
        }
        if (runtime.closing) {
            return CompletableFuture.failedFuture(new ColumnMetadataUnavailableException(
                    columnPos.toLong(), "the server is stopping"));
        }
        CompletableFuture<Void> ready = new CompletableFuture<>();
        runtime.pendingPrepares.put(ready, columnPos.toLong());
        ready.whenComplete((ignored, error) -> runtime.pendingPrepares.remove(ready));
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            // TEMP measurement (MaxYMeasure)
            com.maxy.section.MaxYMeasure.PREPARES.incrementAndGet();
            long measureStart = System.nanoTime();
            ready.whenComplete((ignored, error) -> {
                com.maxy.section.MaxYMeasure.READY.incrementAndGet();
                com.maxy.section.MaxYMeasure.READY_NANOS.addAndGet(System.nanoTime() - measureStart);
            });
        }
        if (runtime.closing) {
            // The server started stopping after the check above: answer now, as beginClosing does for the queued ones.
            ready.completeExceptionally(
                    new ColumnMetadataUnavailableException(columnPos.toLong(), "the server is stopping"));
            return ready;
        }
        chunkMainThread(level).execute(() -> {
            if (com.maxy.section.MaxYMeasure.ENABLED) {
                com.maxy.section.MaxYMeasure.metaOrigin(columnPos.toLong(), 0); // TEMP measurement
            }
            runtime.requestColumnMetadata(columnPos.toLong())
                    .whenComplete((metadata, error) -> {
                        if (error != null) {
                            ready.completeExceptionally(error);
                        } else {
                            ready.complete(null);
                        }
                    });
            runtime.pumpColumnRequests();
        });
        return ready;
    }



    /**
     * The chunk cache's main-thread executor: the queue its managedBlock drains while the server thread waits
     * for a chunk. Completions posted to the server's own queue run only at ticks, so a wait that starts
     * before the first tick (the initial spawn search) or inside one would never see them.
     */
    private static java.util.concurrent.Executor chunkMainThread(ServerLevel level) {
        try {
            return (java.util.concurrent.Executor) MAIN_THREAD_PROCESSOR.get(level.getChunkSource());
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("MaxY: the chunk cache's main-thread executor is not reachable", exception);
        }
    }

    /** ServerChunkCache.mainThreadProcessor: private, and its type is package-private in net.minecraft. */
    private static final java.lang.reflect.Field MAIN_THREAD_PROCESSOR = mainThreadProcessorField();

    private static java.lang.reflect.Field mainThreadProcessorField() {
        try {
            java.lang.reflect.Field field = net.minecraft.server.level.ServerChunkCache.class
                    .getDeclaredField("mainThreadProcessor");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("MaxY: ServerChunkCache has no mainThreadProcessor", exception);
        }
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
        this.generationContextBuilds++;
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

    /**
     * A dematerialized section keeps its final state in the {@link SectionStore} (a section object, its ticks and block
     * entities) until its column unloads, so a column whose view moved through many sections held every one of them:
     * memory grew with the height travelled, not with the sections loaded. Such a section is queued here when it
     * dematerializes; once nothing holds it, it is written (the storage serializes at the call and serves reads from
     * its pending writes, like vanilla's IOWorker) and its data leaves the store. Whatever needs it again reads it
     * back with {@link SectionStore#load}, as for any section that was never in memory.
     */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet evictable =
            new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    private static final int STORE_EVICTION_PER_TICK = 64;
    private long storeEvictions;

    /** Sections whose data left the store after being written, so far. */
    public long storeEvictionCount() {
        return this.storeEvictions;
    }

    /** Sections the last view of some kind has let go whose store holds no data: their "missing" note may go. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet missingNotes =
            new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();

    /** A kind of view let go of the section: what only served the views is a candidate for release. */
    private static final VanillaSectionGenerationPipeline SHARED_PIPELINE =
            new VanillaSectionGenerationPipeline();

    private void viewsReleased(long pos) {
        this.deferredWriteBus.offerSpill(pos);
        if (this.store.isKnownMissing(pos)) {
            this.missingNotes.add(pos);
        }
        if (!this.isWithinAnyView(pos) && !this.isForcedChunk(pos)) {
            this.viewGenerationWishes.remove(pos);
            if (this.viewAdmitted.remove(pos) && this.isGenerationPending(pos)) {
                this.cancelGeneratedSection(pos);
            }
        }
    }

    /** Drops the notes of sections no view wants (a section a view still wants is offered again when its last view goes). */
    private void forgetMissingNotes() {
        int examine = Math.min(this.missingNotes.size(), STORE_EVICTION_PER_TICK);
        for (int i = 0; i < examine; i++) {
            long pos = this.missingNotes.removeFirstLong();
            if (!this.isWithinAnyView(pos)) {
                this.store.forgetMissing(pos);
            }
        }
    }

    private enum Eviction { DONE, RETRY, SKIP }

    private void evictStoredSections() {
        this.forgetMissingNotes();
        if (this.evictable.isEmpty() || this.store.getStorage() == null) {
            return;
        }
        int examine = Math.min(this.evictable.size(), STORE_EVICTION_PER_TICK);
        var positions = this.evictable.iterator();
        long[] taken = new long[examine];
        for (int i = 0; i < examine; i++) {
            taken[i] = positions.nextLong();
            positions.remove();
        }
        for (long pos : taken) {
            if (this.tryEvictStoredSection(pos) == Eviction.RETRY) {
                this.evictable.add(pos);
            }
        }
    }

    private Eviction tryEvictStoredSection(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        ColumnStore column = this.columns.get(chunkKey);
        SectionData data = this.store.get(pos);
        // A column that is gone is saved and cleared by its unload; a held, materialized or unknown section is not ours.
        if (column == null || data == null || data.getAccess() != null || this.playerViewsBySection.containsKey(pos)) {
            return Eviction.SKIP;
        }
        SectionPos sectionPos = SectionPos.of(pos);
        if (this.deferredWriteBus.pendingWriteCount(sectionPos) > 0
                || this.deferredWriteBus.latePendingWriteCount(sectionPos) > 0
                || this.deferredWriteBus.retainedLateWriteCount(sectionPos) > 0) {
            return Eviction.SKIP;
        }
        LongOpenHashSet networkPending = this.pendingNetworkSections.get(chunkKey);
        if (networkPending != null && networkPending.contains(pos)) {
            return Eviction.RETRY;
        }
        if (data.isDirty() && !this.store.save(pos, false)) {
            return Eviction.SKIP;
        }
        this.store.remove(pos);
        ColumnSectionIndex columnIndex = this.columnSections.get(chunkKey);
        if (columnIndex != null) {
            columnIndex.remove(pos);
        }
        this.forgetGenerationRecords(pos);
        this.storeEvictions++;
        return Eviction.DONE;
    }

    /**
     * What generation recorded about a section that has left memory with its data: who wrote each block of it
     * (a late write that reaches it later is applied without that arbitration, as after its column unloads) and
     * that its features ran (the column's section index is seeded from it at load; the store and the files have it
     * now). Kept until the column unloaded, these grew with the height a loaded column had been through.
     */
    private void forgetGenerationRecords(long pos) {
        this.writeProvenance.remove(pos);
        this.generatedFeatureSections.remove(pos);
        LongOpenHashSet inColumn = this.generatedFeatureSectionsByChunk.get(SectionPosKey.chunkKey(pos));
        if (inColumn != null && inColumn.remove(pos) && inColumn.isEmpty()) {
            this.generatedFeatureSectionsByChunk.remove(SectionPosKey.chunkKey(pos));
        }
        if (!this.generatedBlockEntities.containsKey(pos) && !this.pendingWorldWrites.containsKey(pos)) {
            this.generatedKeysByColumn.remove(pos);
        }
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

        this.deferredWriteBus.reopenSection(SectionPos.of(sectionPos));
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
            ColumnSections.install(chunk, SectionPosKey.y(sectionPos), new LevelChunkSection(
                    this.level.registryAccess().registryOrThrow(Registries.BIOME)));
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

    /**
     * Whether block access (reads, writes, block entities) can use the section now. Vanilla needs only that the section
     * object is in the chunk, from FEATURES on; the lighting stages are no reason to refuse it. The network and the
     * persistence keep their own rule: a LIGHT_PENDING section is neither sent nor saved as FULL (isReady stays READY only).
     */
    public boolean isBlockAccessReady(long pos) {
        SectionAccessResult access = this.ensureSectionAccess(pos, FullSectionStatus.FULL);
        if (access.isReady()) {
            return true;
        }
        if (access.status() != SectionAccessStatus.LIGHT_PENDING || access.section() == null) {
            return false;
        }
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column == null) {
            return false;
        }
        LevelChunk chunk = column.getChunk();
        int index = sectionIndex(chunk, SectionPosKey.y(pos));
        return index >= 0 && ColumnSections.peek(chunk, SectionPosKey.y(pos)) == access.section();
    }


    /**
     * A block write needs its section now, as vanilla's setBlock does: ServerLevel reads the chunk with require=true,
     * which blocks until it is loaded (saved data) or generated. Blocks on the same pump as generateNow. Returns
     * whether the section is loaded afterwards; false only when the wait timed out (the caller keeps the write).
     */
    public boolean loadForWrite(long pos) {
        if (this.isSectionLoaded(pos)) {
            return true;
        }
        if (!this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
            this.level.getChunk(SectionPosKey.x(pos), SectionPosKey.z(pos));
        }
        long deadline = System.nanoTime() + GENERATE_NOW_TIMEOUT_NANOS;
        boolean[] timedOut = {false};
        int depth = generateOnReadDepth;
        generateOnReadDepth = 0;
        try {
            this.pumpUntilLoaded(pos, deadline, timedOut);
        } finally {
            generateOnReadDepth = depth;
        }
        // The pump returns when the section is accessible: materialized, or ready as an air placeholder when nothing is
        // generated or saved there (vanilla writes straight into that placeholder), or light is the only thing left.
        if (timedOut[0]) {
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
            // Done when the section is materialized, or when nothing is left to wait for: a READY or LIGHT_PENDING access
            // of a section still awaiting its saved data is not done (it is not in the chunk yet).
            boolean awaitingDisk = this.awaitingDiskLoad.contains(pos);
            if (this.isSectionLoaded(pos) || (!awaitingDisk && (access.isReady() || access.status() == SectionAccessStatus.LIGHT_PENDING))) {
                return;
            }
            this.distanceManager.runAllUpdates();
            this.tickGeneration();
            this.flushCompletedGeneratedAccess();
            // The blocking read installs what the tick would: saved data that arrived, and the level changes it caused
            // (a view section waiting for its data is installed here, not only by a later tick).
            this.materializeFromDisk();
            for (long changed : this.sectionMap.drainChanged()) {
                this.applyChangedLevel(changed);
            }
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
        // A sparse chunk holds a section only once something needs it, and allocates it on access: it counts as usable.
        return index >= 0 && (ColumnSections.isSparse(chunk) || ColumnSections.peek(chunk, SectionPosKey.y(pos)) != null);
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
            if (this.viewGenerationWishes.add(pos) && this.isInnerOrLookaheadSection(pos)) {
                this.priorityWishAdded = true;
            }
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

            if (trigger == GenerationTrigger.ACTIVE_VIEW && !SectionWorldgenEntry.isTestFixture(this.level)) {
                if (this.installKnownEmptySectionAsync(pos)) {
                    return true;
                }
            } else if (this.installKnownEmptySection(pos)) {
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
                boolean urgent = trigger == GenerationTrigger.ACCESS || this.isInnerSection(pos);
                if (SectionWorldgenEntry.isTestFixture(this.level)) {
                    this.initializeColumnMetadataForTest(columnKey);
                    future = this.generationDriver.request(pos, SectionStatus.FEATURES, urgent);
                } else {
                    // The scheduler needs the column's metadata: request it, then request the section.
                    if (com.maxy.section.MaxYMeasure.ENABLED) {
                        com.maxy.section.MaxYMeasure.metaOrigin(columnKey, 1); // TEMP measurement
                    }
                    CompletableFuture<ColumnMetadata> metadata = this.requestColumnMetadata(columnKey);
                    future = metadata.isDone() && !metadata.isCompletedExceptionally()
                            ? this.generationDriver.request(pos, SectionStatus.FEATURES, urgent)
                            : metadata.thenComposeAsync(
                                    ignored -> this.generationDriver.request(pos, SectionStatus.FEATURES, urgent),
                                    chunkMainThread(this.level));
                }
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

    /** Sections installed as air from their marks, without a generation request (see {@link #installKnownEmptySection}). */
    private long knownEmptyInstalls;

    public long knownEmptyInstallCount() {
        return this.knownEmptyInstalls;
    }

    /**
     * A section the level knows to be only air (it completed before, and came out empty or was cleared by its players)
     * needs no generation: it is published as a generated section with the biomes the generator gives its place, and its
     * request completes at once. The pipeline would only have rediscovered the air, after scheduling it, its column's
     * structure steps and the stages' bookkeeping. Writes that wait for it (pending) keep the section out of this: it
     * generates normally. Returns whether the section was installed.
     */
    /**
     * Async variant of {@link #installKnownEmptySection} for active view loads: runs the 64-point
     * biome noise sampling off the server thread on {@link Util#backgroundExecutor()} while holding a
     * reserved window slot until completion retains it.
     */
    private boolean installKnownEmptySectionAsync(long pos) {
        if (!this.deferredWriteBus.isKnownEmpty(pos)) {
            return false;
        }
        net.minecraft.world.level.chunk.ChunkGenerator generator = this.level.getChunkSource().getGenerator();
        VanillaSectionGeneratorKind kind = VanillaSectionGeneratorKind.of(generator);
        if (kind == VanillaSectionGeneratorKind.DEBUG || kind == VanillaSectionGeneratorKind.UNSUPPORTED) {
            return false;
        }
        long[] reservedSlot = new long[] {pos};
        if (!this.generatedSections.tryReserve(reservedSlot)) {
            return false;
        }
        net.minecraft.core.Registry<net.minecraft.world.level.biome.Biome> biomes =
                this.level.registryAccess().registryOrThrow(Registries.BIOME);
        RandomState randomState = this.level.getChunkSource().randomState();
        net.minecraft.world.level.biome.BiomeSource biomeSource = generator.getBiomeSource();
        SectionPos section = SectionPos.of(pos);
        CompletableFuture<SectionGenerationScheduler.RequestResult> future = CompletableFuture.supplyAsync(
                Util.wrapThreadWithTaskName("maxy_empty_biomes", () -> {
                    if (this.closing) {
                        throw new CancellationException("level closing");
                    }
                    LevelChunkSection carvers = new LevelChunkSection(biomes);
                    carvers.fillBiomesFromNoise(biomeSource, randomState.sampler(),
                            section.x() * 4, section.y() * 4, section.z() * 4);
                    LevelChunkSection features = copySection(carvers);
                    if (!this.generatedSections.publish(section, carvers, SectionStatus.CARVERS)
                            || !this.generatedSections.publish(section, features, SectionStatus.FEATURES)) {
                        return new SectionGenerationScheduler.RequestResult(
                                pos, SectionStatus.FEATURES, null, null, false, null, 0);
                    }
                    return new SectionGenerationScheduler.RequestResult(
                            pos, SectionStatus.FEATURES, SectionStatus.FEATURES, null, false, null, 0);
                }),
                Util.backgroundExecutor());
        this.knownEmptyInstalls++;
        this.pendingGeneratedAccess.put(pos, future);
        future.whenComplete((result, error) -> {
            try {
                this.onGeneratedAccessRequestCompleted(pos, result, error);
            } finally {
                this.generatedSections.unreserve(reservedSlot);
            }
        });
        return true;
    }

    private boolean installKnownEmptySection(long pos) {
        if (!this.deferredWriteBus.isKnownEmpty(pos)) {
            return false;
        }
        net.minecraft.world.level.chunk.ChunkGenerator generator = this.level.getChunkSource().getGenerator();
        VanillaSectionGeneratorKind kind = VanillaSectionGeneratorKind.of(generator);
        if (kind == VanillaSectionGeneratorKind.DEBUG || kind == VanillaSectionGeneratorKind.UNSUPPORTED) {
            return false;
        }
        RandomState randomState = this.level.getChunkSource().randomState();
        SectionPos section = SectionPos.of(pos);
        // The neighbours' FEATURES read this section's CARVERS snapshot: it gets its own, and the FEATURES one is a copy.
        LevelChunkSection carvers = new LevelChunkSection(this.level.registryAccess().registryOrThrow(Registries.BIOME));
        carvers.fillBiomesFromNoise(generator.getBiomeSource(), randomState.sampler(),
                section.x() * 4, section.y() * 4, section.z() * 4);
        if (!this.generatedSections.publish(section, carvers, SectionStatus.CARVERS)
                || !this.generatedSections.publish(section, copySection(carvers), SectionStatus.FEATURES)) {
            return false;
        }
        this.applyPendingLateWrites(pos);
        this.knownEmptyInstalls++;
        this.onGeneratedAccessRequestCompleted(pos, new SectionGenerationScheduler.RequestResult(
                pos, SectionStatus.FEATURES, SectionStatus.FEATURES, null, false, null, 0), null);
        return true;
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

    public boolean isSectionMaterialized(LevelChunk chunk, long pos) {
        ColumnSectionIndex index = this.columnSections.get(chunk.getPos().toLong());
        return index != null && index.isMaterialized(pos);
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
        for (int i = 0; i < sectionYs.length; i++) {
            sections[i] = ColumnSections.peek(chunk, sectionYs[i]);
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

        LevelChunkSection section = ColumnSections.peek(chunk, SectionPosKey.y(pos));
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
        // Rings beyond the player's view distance are cut to it (ViewRings.of): vanilla's view tickets load
        // exactly that view, so a ring never needs a ticket of its own.
        ViewRings rings = ViewRings.of(
                clientRings != null ? clientRings[0] : viewRadius,
                clientRings != null ? clientRings[1] : ViewRings.DEFAULT_OUTER,
                clientRings != null ? clientRings[2] : ViewRings.DEFAULT_FAR,
                simulationRadius,
                viewRadius);
        // The client's fog sees as far as the largest ring (ViewRings keeps far >= outer >= inner), so the
        // vertical radius it is sent is the far ring's: the far sections reach that high.
        int verticalRadius = verticalRadius(rings.far(), this.level.getSectionsCount());
        ViewRingState ringState = new ViewRingState(centerSectionPos, rings);
        if (!ringState.equals(this.viewRingStates.put(player.getUUID(), ringState))) {
            this.markVisibilityDirty();
        }
        // The view box is the inner ring. The outer ring holds the sections a player can see
        // (refreshVisibility) and the far ring the sections its surface reaches (refreshVisibility).
        this.updateView(
                player.getUUID(),
                centerSectionPos,
                rings.inner(),
                verticalRadius(rings.inner(), this.level.getSectionsCount()),
                rings.simulation());
        this.updateLookahead(player, centerSectionPos, rings);
        Integer sent = this.sentVerticalRadius.get(player.getUUID());
        // Recorded only once sent: before the client's channels are known nothing goes out.
        if ((sent == null || sent != verticalRadius) && com.maxy.network.VerticalViewPayload.send(player, verticalRadius)) {
            this.sentVerticalRadius.put(player.getUUID(), verticalRadius);
        }
    }

    /** Each player's three ring radii as its client sent them (inner, outer, far), by view id. */
    private final java.util.Map<UUID, int[]> clientViewRings = new java.util.HashMap<>();

    private static final class LookaheadState {
        double lastX;
        double lastY;
        double lastZ;
        boolean initialized;
        double vx;
        double vy;
        double vz;
        int idleTicks;
        long lastSignature = Long.MIN_VALUE;
        LongOpenHashSet held = new LongOpenHashSet();
    }

    private final java.util.Map<UUID, LookaheadState> lookaheadStates = new java.util.HashMap<>();

    private static UUID lookaheadViewId(UUID viewId) {
        return new UUID(viewId.getMostSignificantBits() ^ 0x4C4F4F4B41484544L, viewId.getLeastSignificantBits());
    }

    private static int lookaheadDepth(double velocityBlocksPerTick, int maxDepth) {
        double abs = Math.abs(velocityBlocksPerTick);
        if (abs < 0.20D || maxDepth <= 0) {
            return 0;
        }
        if (abs < 0.75D) {
            return Math.min(1, maxDepth);
        }
        if (abs < 1.35D) {
            return Math.min(2, maxDepth);
        }
        return Math.min(3, maxDepth);
    }

    /**
     * Velocity-driven directional pre-generation: when a player moves steadily, pre-holds 1–3
     * leading section slabs immediately ahead of the inner box (clamped inside {@code rings.far()})
     * at data-only {@link SectionLevel#FULL_SECTION_LEVEL}. Underground/vertical sections occluded
     * from {@link VisibilityOrder} start generating 0.4–1.3 s before entering the inner box.
     * Stationary players hold zero lookahead sections.
     */
    private void updateLookahead(ServerPlayer player, long centerSectionPos, ViewRings rings) {
        if (!SectionWorldgenEntry.isManaged(this.level) || SectionWorldgenEntry.isTestFixture(this.level)) {
            return;
        }
        UUID viewId = player.getUUID();
        net.minecraft.world.phys.Vec3 pos = player.position();
        LookaheadState state = this.lookaheadStates.computeIfAbsent(viewId, ignored -> new LookaheadState());
        if (!state.initialized) {
            state.lastX = pos.x;
            state.lastY = pos.y;
            state.lastZ = pos.z;
            state.initialized = true;
            return;
        }
        double dx = pos.x - state.lastX;
        double dy = pos.y - state.lastY;
        double dz = pos.z - state.lastZ;
        state.lastX = pos.x;
        state.lastY = pos.y;
        state.lastZ = pos.z;

        // Teleport / large discontinuity: clear velocity and release any stale lookahead slabs.
        if (dx * dx + dy * dy + dz * dz > 256.0D) {
            state.vx = 0.0D;
            state.vy = 0.0D;
            state.vz = 0.0D;
            state.idleTicks = 0;
            this.clearLookahead(viewId, state);
            return;
        }

        // Fast attack / smooth decay so accelerating to high speed pre-warms on the very first tick.
        state.vx = Math.abs(dx) > Math.abs(state.vx) ? dx : state.vx * 0.7D + dx * 0.3D;
        state.vy = Math.abs(dy) > Math.abs(state.vy) ? dy : state.vy * 0.7D + dy * 0.3D;
        state.vz = Math.abs(dz) > Math.abs(state.vz) ? dz : state.vz * 0.7D + dz * 0.3D;

        int maxDepth = Math.min(3, Math.max(0, rings.far() - rings.inner()));
        int depthX = lookaheadDepth(state.vx, maxDepth);
        int depthY = lookaheadDepth(state.vy, maxDepth);
        int depthZ = lookaheadDepth(state.vz, maxDepth);

        if (depthX == 0 && depthY == 0 && depthZ == 0) {
            if (!state.held.isEmpty() && ++state.idleTicks >= 5) {
                this.clearLookahead(viewId, state);
            }
            return;
        }
        state.idleTicks = 0;

        int signX = depthX == 0 ? 0 : (state.vx > 0 ? 1 : -1);
        int signY = depthY == 0 ? 0 : (state.vy > 0 ? 1 : -1);
        int signZ = depthZ == 0 ? 0 : (state.vz > 0 ? 1 : -1);
        int inner = rings.inner();
        long sig = centerSectionPos * 31L
                + (((((signX + 1L) * 4L + depthX) * 3L + (signY + 1L)) * 4L + depthY) * 3L + (signZ + 1L)) * 4L + depthZ
                + inner * 997L;
        if (sig == state.lastSignature) {
            return;
        }
        state.lastSignature = sig;

        int cx = SectionPosKey.x(centerSectionPos);
        int cy = SectionPosKey.y(centerSectionPos);
        int cz = SectionPosKey.z(centerSectionPos);
        int innerY = verticalRadius(inner, this.level.getSectionsCount());
        LongOpenHashSet next = new LongOpenHashSet();

        if (depthX > 0) {
            for (int step = 1; step <= depthX; step++) {
                int sx = cx + signX * (inner + step);
                for (int dyOff = -innerY; dyOff <= innerY; dyOff++) {
                    int sy = cy + dyOff;
                    if (sy < this.level.getMinSection() || sy >= this.level.getMaxSection()) {
                        continue;
                    }
                    for (int dzOff = -inner; dzOff <= inner; dzOff++) {
                        next.add(SectionPosKey.asLong(sx, sy, cz + dzOff));
                    }
                }
            }
        }
        if (depthY > 0) {
            for (int step = 1; step <= depthY; step++) {
                int sy = cy + signY * (innerY + step);
                if (sy < this.level.getMinSection() || sy >= this.level.getMaxSection()) {
                    continue;
                }
                for (int dxOff = -inner; dxOff <= inner; dxOff++) {
                    for (int dzOff = -inner; dzOff <= inner; dzOff++) {
                        next.add(SectionPosKey.asLong(cx + dxOff, sy, cz + dzOff));
                    }
                }
            }
        }
        if (depthZ > 0) {
            for (int step = 1; step <= depthZ; step++) {
                int sz = cz + signZ * (inner + step);
                for (int dyOff = -innerY; dyOff <= innerY; dyOff++) {
                    int sy = cy + dyOff;
                    if (sy < this.level.getMinSection() || sy >= this.level.getMaxSection()) {
                        continue;
                    }
                    for (int dxOff = -inner; dxOff <= inner; dxOff++) {
                        next.add(SectionPosKey.asLong(cx + dxOff, sy, sz));
                    }
                }
            }
        }

        UUID lookaheadId = lookaheadViewId(viewId);
        this.viewLevels.put(lookaheadId, SectionLevel.FULL_SECTION_LEVEL);
        for (LongIterator it = state.held.iterator(); it.hasNext();) {
            long oldPos = it.nextLong();
            if (!next.contains(oldPos)) {
                this.removePlayerView(oldPos, lookaheadId);
            }
        }
        for (LongIterator it = next.iterator(); it.hasNext();) {
            long newPos = it.nextLong();
            if (!state.held.contains(newPos)) {
                this.addPlayerView(newPos, lookaheadId);
            }
        }
        state.held = next;
    }

    private void clearLookahead(UUID viewId, LookaheadState state) {
        state.lastSignature = Long.MIN_VALUE;
        if (state.held.isEmpty()) {
            return;
        }
        UUID lookaheadId = lookaheadViewId(viewId);
        for (LongIterator it = state.held.iterator(); it.hasNext();) {
            this.removePlayerView(it.nextLong(), lookaheadId);
        }
        state.held.clear();
        this.viewLevels.remove(lookaheadId);
    }

    private boolean isInnerSection(long pos) {
        SectionHolder holder = this.sectionMap.getSection(pos);
        return holder != null && holder.getTicketLevel() <= SectionLevel.BLOCK_TICKING_LEVEL;
    }

    private boolean isLookaheadSection(long pos) {
        if (this.lookaheadStates.isEmpty()) {
            return false;
        }
        for (LookaheadState state : this.lookaheadStates.values()) {
            if (state.held.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private boolean isInnerOrLookaheadSection(long pos) {
        return this.isInnerSection(pos) || this.isLookaheadSection(pos);
    }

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
                pos -> {
                    this.holderEvents[0]++;
                    this.addPlayerView(pos, viewId);
                },
                pos -> this.leaveInnerBox(pos, viewId));
        this.views.put(viewId, newView);
        this.refreshContextWorkingSet(viewId);
    }

    /**
     * A view's holders by ring, for checks and reports (MaxYViewTest): inner sections in range and
     * loaded; outer holders, how many are loaded, the outer sections the visibility search reaches
     * (visibleOuter should equal outerHolders) and the outer ring's cell count; far holders, how
     * many are loaded, and far columns whose surface is not known yet.
     */
    /**
     * How shared holders are kept (MaxYViewTest with several players): positions held by more than one
     * view, and ring-set membership that disagrees with the position map. Mismatches should be zero.
     */
    public record SharingReport(int holderPositions, int sharedPositions, int membershipMismatches) {
    }

    /**
     * How many section positions a view is recorded on (its inner box and its ring holders, as playerViewsBySection
     * holds them). Checks use it for the views they created: after such a view is removed this must be zero,
     * whatever other views (a real player's, say) still hold.
     */
    public int heldPositionCount(UUID viewId) {
        int count = 0;
        for (Set<UUID> viewIds : this.playerViewsBySection.values()) {
            if (viewIds.contains(viewId)) {
                count++;
            }
        }
        return count;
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
        for (Map.Entry<UUID, RingHoldings> entry : this.ringHoldings.entrySet()) {
            membershipMismatches += this.countUnrecorded(entry.getKey(), entry.getValue().outer());
            membershipMismatches += this.countUnrecorded(entry.getKey(), entry.getValue().far());
        }
        return new SharingReport(this.playerViewsBySection.size(), shared, membershipMismatches);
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
    private int countUnrecorded(UUID viewId, LongOpenHashSet positions) {
        int unrecorded = 0;
        for (long pos : positions) {
            Set<UUID> viewIds = this.playerViewsBySection.get(pos);
            if (viewIds == null || !viewIds.contains(viewId)) {
                unrecorded++;
            }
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
     * Dev, for a view that has not moved since a fresh world: of the sections that completed generation around it,
     * how many lie in each ring and how many of those the ring does not hold; and whether the rings' holders overlap.
     * Sections generated only as another's neighbour (up to CARVERS) do not complete and are not counted.
     */
    public String ringAudit(UUID viewId) {
        ViewRingState state = this.viewRingStates.get(viewId);
        RingHoldings holdings = this.ringHoldings.get(viewId);
        if (state == null || holdings == null) {
            return "no view";
        }
        ViewRings rings = state.rings();
        long center = state.center();
        int reach = rings.far() + 4;
        int vertical = reach + 8;
        long inner = 0;
        long innerNotLoaded = 0;
        long outer = 0;
        long outerNotHeld = 0;
        long far = 0;
        long farNotHeld = 0;
        long beyond = 0;
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                for (int dy = -vertical; dy <= vertical; dy++) {
                    long pos = SectionPosKey.asLong(
                            SectionPosKey.x(center) + dx, SectionPosKey.y(center) + dy, SectionPosKey.z(center) + dz);
                    int distance = sectionDistance(pos, center);
                    if (distance <= rings.inner() && this.isSectionYInRange(pos) && !this.isSectionLoaded(pos)) {
                        innerNotLoaded++;
                    }
                    synchronized (this.deferredWriteBus()) {
                        if (!this.deferredWriteBus().marks().completed(
                                SectionPos.asLong(SectionPosKey.x(pos), SectionPosKey.y(pos), SectionPosKey.z(pos)))) {
                            continue;
                        }
                    }
                    switch (rings.ringOf(distance)) {
                        case INNER -> inner++;
                        case OUTER -> {
                            outer++;
                            outerNotHeld += holdings.outer().contains(pos) ? 0 : 1;
                        }
                        case FAR -> {
                            far++;
                            farNotHeld += holdings.far().contains(pos) ? 0 : 1;
                        }
                        default -> beyond++;
                    }
                }
            }
        }
        long both = holdings.outer().longStream().filter(holdings.far()::contains).count();
        long inBox = union(holdings.outer(), holdings.far()).longStream()
                .filter(pos -> sectionDistance(pos, center) <= rings.inner()).count();
        long outerNotVisible = holdings.outer().longStream().filter(pos -> !this.visibleDepths.containsKey(pos)).count();
        int farMin = holdings.far().longStream().mapToInt(SectionPosKey::y).min().orElse(0);
        int farMax = holdings.far().longStream().mapToInt(SectionPosKey::y).max().orElse(0);
        return "rings " + rings.inner() + "/" + rings.outer() + "/" + rings.far() + " inner generated=" + inner
                + " notLoaded=" + innerNotLoaded + " | outer generated=" + outer + " notHeld=" + outerNotHeld
                + " holders=" + holdings.outer().size() + " notVisible=" + outerNotVisible + " | far generated=" + far
                + " notHeld=" + farNotHeld + " holders=" + holdings.far().size() + " y=" + farMin + ".." + farMax
                + " | beyond=" + beyond + " | overlap outerFar=" + both + " withInner=" + inBox;
    }

    /**
     * What a column with these surface heights (heightmap values) declares: MaxY's surface layer and the
     * air above it, as the generator's {@code FarSections} changes them.
     */
    public static com.maxy.section.FarRingSections.Column declareColumn(
            net.minecraft.world.level.chunk.ChunkGenerator generator, RandomState randomState, ChunkPos column,
            int lowestHeight, int highestHeight, int minSection, int maxSection) {
        Declaration declared = declare(
                generator, randomState, column, lowestHeight, highestHeight, minSection, maxSection);
        return new com.maxy.section.FarRingSections.Column(declared.surface(), declared.air().toIntArray());
    }

    /** {@link #declareColumn} without listing the air sections: its cost does not follow the level's height. */
    public record Declaration(int[] surface, SectionRangeSet air) {
    }

    public static Declaration declare(
            net.minecraft.world.level.chunk.ChunkGenerator generator, RandomState randomState, ChunkPos column,
            int lowestHeight, int highestHeight, int minSection, int maxSection) {
        int[] surface = com.maxy.section.FarRingSections.surfaceLayer(lowestHeight, highestHeight, minSection, maxSection);
        SectionRangeSet air = com.maxy.section.FarRingSections.airSet(highestHeight, minSection, maxSection);
        com.maxy.api.FarSections extra = generator instanceof NoiseBasedChunkGenerator noise
                ? com.maxy.api.MaxYApi.farSections(noise) : null;
        if (extra != null) {
            var surfaceSet = new it.unimi.dsi.fastutil.ints.IntOpenHashSet(surface);
            extra.collect(column, randomState, surfaceSet, air);
            surface = surfaceSet.toIntArray();
        }
        return new Declaration(surface, air);
    }

    /**
     * The far-ring sections of a column, initialising the column's metadata when it has none (a few per
     * tick); null while unknown.
     */
    @Nullable
    private int[] farColumnSections(int columnX, int columnZ) {
        long chunkKey = ChunkPos.asLong(columnX, columnZ);
        ColumnMetadata metadata = this.peekColumnMetadata(chunkKey);
        if (metadata == null) {
            if (this.columnMetadata.prefetchAsync(chunkKey, this::markVisibilityDirtyFromWorker)) {
                return null;
            }
            if (!this.ensureFreshColumnMetadata(chunkKey)) {
                return null;
            }
            metadata = this.peekColumnMetadata(chunkKey);
            if (metadata == null) {
                return null;
            }
        }
        com.maxy.section.FarRingSections.Column column =
                this.readColumn(columnX, columnZ, metadata, this.adaptiveChunk(columnX, columnZ));
        return column == null ? null : column.surface();
    }

    /** What a chunk packet declares for its column: what the far ring reads, or the chunk's own surface without metadata. */
    public com.maxy.section.FarRingSections.Column declaredColumn(net.minecraft.world.level.chunk.LevelChunk chunk) {
        int columnX = chunk.getPos().x;
        int columnZ = chunk.getPos().z;
        ColumnMetadata metadata = this.peekColumnMetadata(chunk.getPos().toLong());
        if (metadata == null) {
            metadata = this.loadColumnMetadata(chunk.getPos().toLong());
        }
        if (metadata != null) {
            com.maxy.section.FarRingSections.Column column =
                    this.readColumn(columnX, columnZ, metadata, this.adaptiveChunk(columnX, columnZ));
            if (column != null) {
                return column;
            }
        }
        // A level MaxY has no metadata for.
        return this.readColumn(columnX, columnZ, null, chunk);
    }

    /**
     * Adaptive shell (off by default): the metadata's height is the surface before the features (trees, structures) and
     * edits; the loaded chunk's own WORLD_SURFACE is the surface as it is, and what stands on it lies in sections above.
     */
    @Nullable
    private net.minecraft.world.level.chunk.LevelChunk adaptiveChunk(int columnX, int columnZ) {
        return com.maxy.Config.FAR_RING_ADAPTIVE_SHELL.get() ? this.level.getChunkSource().getChunkNow(columnX, columnZ) : null;
    }

    @Nullable
    private com.maxy.section.FarRingSections.Column readColumn(
            int columnX, int columnZ, @Nullable ColumnMetadata metadata,
            @Nullable net.minecraft.world.level.chunk.LevelChunk chunk) {
        long chunkKey = ChunkPos.asLong(columnX, columnZ);
        // A column is read once per metadata object: every visibility search asks for each column of the far
        // square (256 height reads each), and a column's metadata is not changed after it is built. Only whole-column
        // reads are kept: a height band active on this thread answers for a different range.
        boolean keep = metadata != null && com.maxy.section.generation.HeightBand.current() == null;
        if (keep) {
            CachedColumn cached = this.cachedColumns.get(chunkKey);
            if (cached != null && cached.metadata() == metadata && cached.chunk() == chunk) {
                return cached.column();
            }
        }
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        try {
            for (int localZ = 0; localZ < 16; localZ++) {
                for (int localX = 0; localX < 16; localX++) {
                    if (metadata != null) {
                        int height = metadata.height(Heightmap.Types.WORLD_SURFACE_WG, localX, localZ);
                        lowest = Math.min(lowest, height);
                        highest = Math.max(highest, height);
                    }
                    if (chunk != null) {
                        // A chunk's getHeight is the top block; a heightmap value is the air above it.
                        int real = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ) + 1;
                        lowest = Math.min(lowest, real);
                        highest = Math.max(highest, real);
                    }
                }
            }
        } catch (ColumnMetadataUnavailableException ignored) {
            return null;
        }
        com.maxy.section.FarRingSections.Column column = declareColumn(this.level.getChunkSource().getGenerator(),
                this.level.getChunkSource().randomState(), new ChunkPos(columnX, columnZ),
                lowest, highest, this.level.getMinSection(), this.level.getMaxSection());
        if (keep) {
            if (this.cachedColumns.size() >= CACHED_COLUMN_LIMIT) {
                this.cachedColumns.clear();
            }
            BitSet air = new BitSet();
            for (int y : column.air()) {
                if (y >= this.level.getMinSection()) {
                    air.set(y - this.level.getMinSection());
                }
            }
            this.cachedColumns.put(chunkKey, new CachedColumn(metadata, chunk, column, air));
        }
        return column;
    }

    /** Whether the column declares the section open air; false while its metadata is not in memory. */
    private boolean isDeclaredAir(long pos) {
        if (!this.isSectionYInRange(pos)) {
            return false;
        }
        long chunkKey = SectionPosKey.chunkKey(pos);
        ColumnMetadata metadata = this.peekColumnMetadata(chunkKey);
        if (metadata == null) {
            return false;
        }
        int columnX = SectionPosKey.x(pos);
        int columnZ = SectionPosKey.z(pos);
        if (this.readColumn(columnX, columnZ, metadata, this.adaptiveChunk(columnX, columnZ)) == null) {
            return false;
        }
        CachedColumn cached = this.cachedColumns.get(chunkKey);
        return cached != null && cached.air().get(SectionPosKey.y(pos) - this.level.getMinSection());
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

    /**
     * Checks only: removes every view the runtime still holds (views other tests left behind share its holders and
     * move them, which a check of one view cannot tell apart from its own changes).
     */
    /** Checks only: the views the runtime holds (their ids). */
    public int viewCountForTest() {
        return this.views.size();
    }

    /** Checks only: the access status of a section as block access sees it (LIGHT_PENDING is the case isBlockAccessReady covers). */
    public String sectionAccessStatusForTest(long pos) {
        return this.ensureSectionAccess(pos, FullSectionStatus.FULL).status().name();
    }

    public void forgetAllViewsForTest() {
        java.util.Set<UUID> ids = new java.util.HashSet<>(this.views.keySet());
        ids.addAll(this.viewRingStates.keySet());
        ids.addAll(this.ringHoldings.keySet());
        for (UUID viewId : ids) {
            this.removeView(viewId);
        }
    }

    public void removeView(UUID viewId) {
        this.markVisibilityDirty();
        this.lastPlayerPositions.remove(viewId);
        LookaheadState lookahead = this.lookaheadStates.remove(viewId);
        if (lookahead != null) {
            this.clearLookahead(viewId, lookahead);
        }
        this.sentVerticalRadius.remove(viewId);
        this.viewRingStates.remove(viewId);
        this.clientViewRings.remove(viewId);
        this.farShell.remove(viewId);
        this.contextWorkingSet.remove(viewId);
        // Before the view's level is forgotten: its ring holders are removed at their level.
        RingHoldings holdings = this.ringHoldings.remove(viewId);
        this.boxLeavers.remove(viewId);
        if (holdings != null) {
            // Once per position: a position in both sets holds its column once (refreshVisibility).
            for (long pos : union(holdings.outer(), holdings.far())) {
                this.removePlayerView(pos, viewId);
            }
        }
        SectionTrackingView view = this.views.remove(viewId);
        if (SPAWN_VIEW_ID.equals(viewId)) {
            this.spawnView = null;
            this.spawnViewCenter = Long.MIN_VALUE;
            this.spawnViewRadius = -1;
        }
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

    /** A ring holder (outer or far): the view holds the section while the ring claims it. */
    private void addRingHolder(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }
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
        SectionTrackingView view = this.views.get(viewId);
        if (view == null || !view.contains(pos)) {
            this.removePlayerView(pos, viewId);
        }
    }

    /** The inner box gives up a position: the view stops holding it unless a ring still claims it. */
    private void removeBoxHolder(long pos, UUID viewId) {
        if (!this.ringClaims(viewId, pos)) {
            this.holderEvents[1]++;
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
                && sectionDistance(pos, state.center()) <= state.rings().outer() + RING_HYSTERESIS) {
            holdings.outer().add(pos);
            if (sectionDistance(pos, state.center()) <= state.rings().inner() + RING_HYSTERESIS) {
                this.boxLeavers.computeIfAbsent(viewId, ignored -> new LongOpenHashSet()).add(pos);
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
            this.viewsReleased(pos);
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
            this.viewsReleased(pos);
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
            this.viewsReleased(pos);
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
        if (!this.deferredWriteBus.hasLateWrites(pos)) {
            return 0;
        }
        SectionPos sectionPos = SectionPos.of(pos);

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
        ColumnStore lateColumn = this.columns.get(SectionPosKey.chunkKey(pos));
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
            this.generatedKeysByColumn.add(pos);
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
            this.viewsReleased(pos);
            this.removeViewTicket(SectionTicketType.FORCED, pos, VIEW_TICKET_LEVEL);
        }
    }

    private static final UUID VIEW_TICKET_KEY = new UUID(0x4D415859L, 0x56494557L);

    private void addViewTicket(SectionTicketType<UUID> type, long pos, int level) {
        this.distanceManager.addTicket(type, pos, level, VIEW_TICKET_KEY);
    }

    private void removeViewTicket(SectionTicketType<UUID> type, long pos, int level) {
        this.distanceManager.removeTicket(type, pos, level, VIEW_TICKET_KEY);
    }

    /**
     * Once a second: the front of the generation, sent to this level's players (SectionRatePayload). The front is what
     * the views wait for; sections generated far out (structure neighbours) are not counted in it.
     */
    private void publishRates() {
        if (this.rateWindowTick < 0) {
            this.startRateWindow();
            return;
        }
        long elapsed = this.tickCount - this.rateWindowTick;
        if (elapsed < 20) {
            return;
        }
        double seconds = elapsed / 20.0;
        FrontStats front = this.frontStats();
        com.maxy.network.SectionRatePayload rates = new com.maxy.network.SectionRatePayload(
                (int) Math.round((this.finishedInView - this.rateWindowFinished) / seconds),
                front.inFlightView(),
                front.inFlightTotal(),
                front.waitingView(),
                front.missingInner(),
                (int) Math.round(this.level.getServer().getCurrentSmoothedTickTime() * 100));
        for (ServerPlayer player : this.level.players()) {
            com.maxy.network.SectionRatePayload.send(player, rates);
        }
        this.startRateWindow();
    }

    private void startRateWindow() {
        this.rateWindowTick = this.tickCount;
        this.rateWindowFinished = this.finishedInView;
    }

    /**
     * The front as the views see it now: sections in flight inside a view, all sections in flight, sections waiting
     * for a view's turn, and the sections of the players' inner boxes that are not loaded yet.
     */
    public record FrontStats(int inFlightView, int inFlightTotal, int waitingView, int missingInner) {
    }

    public FrontStats frontStats() {
        int inFlightView = 0;
        int inFlightTotal;
        synchronized (this.generatedAccessLock) {
            inFlightTotal = this.pendingGeneratedAccess.size();
            for (long pos : this.pendingGeneratedAccess.keySet()) {
                if (this.isWithinAnyView(pos)) {
                    inFlightView++;
                }
            }
        }
        int missing = 0;
        for (long pos : this.playerViewsBySection.keySet()) {
            if (!this.isSectionLoaded(pos) && this.innerBoxClaims(pos)) {
                missing++;
            }
        }
        return new FrontStats(inFlightView, inFlightTotal, this.viewGenerationWishes.size(), missing);
    }

    /** Sections of views that finished generating so far, inside a view (the front's throughput). */
    public long finishedInViewCount() {
        return this.finishedInView;
    }

    private boolean innerBoxClaims(long pos) {
        for (SectionTrackingView view : this.views.values()) {
            if (view.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    public void tick() {
        if (!Config.p3Enabled()) {
            return;
        }
        this.publishRates();

        long startNanos = System.nanoTime();
        int budgetMs = Config.SECTION_TICK_BUDGET_MS.get();
        long budgetNanos = Math.max(1, budgetMs) * 1_000_000L;

        // Each phase's time is kept (TICK_PHASES) and logged with the instrument flag, so a slow tick says where it went.
        long mark = startNanos;
        this.syncForcedViews();

        for (ServerPlayer player : this.level.players()) {
            this.updateView(player, SectionPos.asLong(player.blockPosition()));
        }
        mark = this.phaseMark(0, mark);

        this.distanceManager.purgeExpiredTickets(this.tickCount);
        this.distanceManager.runAllUpdates();
        mark = this.phaseMark(1, mark);
        this.tickGeneration();
        mark = this.phaseMark(2, mark);
        this.flushCompletedGeneratedAccess();
        this.materializeFromDisk();
        this.replayPendingWorldWrites();
        this.reextractPendingChunks(startNanos, budgetNanos);
        this.extractPendingChunkEntities(System.nanoTime(), budgetNanos);
        mark = this.phaseMark(3, mark);

        Set<Long> changed = this.sectionMap.drainChanged();
        if (!changed.isEmpty()) {
            this.applyChangedBatch(changed);
            this.scheduleUnloads(changed);
        }
        mark = this.phaseMark(4, mark);
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            long searchStart = System.nanoTime(); // TEMP measurement (remove after the measurement)
            this.refreshVisibility();
            com.maxy.section.MaxYMeasure.SEARCH_NANOS.addAndGet(System.nanoTime() - searchStart);
        } else {
            this.refreshVisibility();
        }
        mark = this.phaseMark(5, mark);
        this.admitViewGeneration();
        mark = this.phaseMark(6, mark);

        int batchSize = budgetMs;
        int processed;
        do {
            processed = this.sectionMap.processUnloads(batchSize, this::onSectionUnloaded);
        } while (processed > 0
                && this.sectionMap.pendingUnloadCount() > 0
                && System.nanoTime() - startNanos < budgetNanos);
        mark = this.phaseMark(7, mark);

        this.lightLifecycle.tick(budgetMs);
        mark = this.phaseMark(8, mark);
        this.flushPendingSkyLight();
        mark = this.phaseMark(9, mark);
        this.advanceGeneratedSectionLifecycles();
        this.accessTouchedThisTick.clear();
        this.tickCount++;
        this.flushPendingVisibilityChanges();
        this.flushPendingEntityActivations();
        mark = this.phaseMark(10, mark);
        this.flushSectionNetwork(true);
        mark = this.phaseMark(11, mark);
        this.flushLightChanges();
        this.evictStoredSections();
        this.spillPendingWrites();
        this.phaseMark(12, mark);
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
            MaxYMod.LOGGER.info("[MaxYBenchmark] tickPhases ms per tick over the last 100 ticks: {}", this.tickPhaseReport());
            java.util.Arrays.fill(this.tickPhaseNanos, 0L);
        }
    }

    /** Generation tasks (one per section and status) the scheduler has completed since the level loaded. */
    public long generationTaskCount() {
        return this.generationDriver.scheduler().completedTaskCount();
    }

    /** The tick() phases, in the order tick() runs them (see phaseMark). */
    private static final String[] TICK_PHASES = {
        "views", "purgeAndRunUpdates", "generation", "materialize", "changedApply", "visibility", "admit", "unloads", "lightLifecycle", "pendingSky", "lifecycles", "network", "lightChanges"};
    private final long[] tickPhaseNanos = new long[TICK_PHASES.length];
    private final long[] cumulativeTickPhaseNanos = new long[TICK_PHASES.length];

    /** Read-only snapshot of cumulative tick phase nanoseconds (for profilers). */
    public long[] copyTickPhaseNanos() {
        return this.cumulativeTickPhaseNanos.clone();
    }

    public static String[] tickPhaseNames() {
        return TICK_PHASES.clone();
    }

    /** Adds the time since {@code mark} to a phase; returns now, the mark of the next phase. */
    private long phaseMark(int phase, long mark) {
        long now = System.nanoTime();
        long delta = now - mark;
        this.tickPhaseNanos[phase] += delta;
        this.cumulativeTickPhaseNanos[phase] += delta;
        return now;
    }

    private String tickPhaseReport() {
        StringBuilder report = new StringBuilder();
        for (int i = 0; i < TICK_PHASES.length; i++) {
            report.append(String.format("%s=%.2f ", TICK_PHASES[i], this.tickPhaseNanos[i] / 100.0 / 1e6));
        }
        return report.toString().trim();
    }

    /**
     * Runs the generation scheduler for at least one fixed batch and keeps going while it reports
     * a full batch and the per-tick generation budget allows. A single fixed 16-unit batch is a few
     * section stages per tick (plan, run and completion each cost a unit, and FEATURES pulls a
     * 3x3x3 CARVERS neighbourhood), which caps throughput regardless of how cheap the stages are.
     */
    private void tickGeneration() {
        // Structure requests refused for a holder whose allowed status had not been updated yet: this tick's distance
        // update has run before this point, so they are asked again now.
        for (Runnable retry = this.afterDistanceUpdate.poll(); retry != null; retry = this.afterDistanceUpdate.poll()) {
            retry.run();
        }
        long writeVersion = this.deferredWriteBus.version();
        if (writeVersion != this.persistedWriteVersion) {
            this.persistedWriteVersion = writeVersion;
            this.pendingWriteData.setDirty();
        }
        this.flushParkedLateWrites(false);
        // Waiting columns are re-checked against the caches each tick, but make no structure requests here: the
        // requests come from their completions and retries. A completion missed the wake in tests, so this stays.
        this.structureReadOnly = true;
        this.pumpMetadataRequests();
        this.structureReadOnly = false;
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
    /** Per view: sections the inner box just left, that stay held while within RING_HYSTERESIS beyond it. */
    private final java.util.Map<UUID, LongOpenHashSet> boxLeavers = new java.util.HashMap<>();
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
    /**
     * A visibility input changed since the last search (see {@link #markVisibilityDirty}). The search runs only
     * when this is set: design 4.4, with no dirty input there is no full search.
     */
    private volatile boolean visibilityDirty;

    private void markVisibilityDirtyFromWorker() {
        this.visibilityDirty = true;
    }
    /** Reusable dense BFS scratch buffers for {@link #refreshVisibility()}. */
    private final VisibilityOrder.Scratch visibilityScratch = new VisibilityOrder.Scratch();
    /** The tick the earliest outer-ring grace expires: the search runs then even if nothing else changed. */
    private long visibilityExpiryTick = Long.MAX_VALUE;
    /** Visibility searches run so far (see {@link #visibilitySearchCount()}). */
    private long visibilitySearchCount;

    /**
     * Visibility searches run so far. Checks use it: a view with no change runs none (design 4.4), so an idle
     * server must not grow it.
     */
    public long visibilitySearchCount() {
        return this.visibilitySearchCount;
    }

    /**
     * Records a change to what the visibility search reads: a section loaded, unloaded or changed (its faces),
     * a column appeared or left, a view moved or was removed, a column's metadata arrived (the far ring reads it),
     * or saved data arrived. The next tick's search picks it up.
     */
    private void markVisibilityDirty() {
        this.visibilityDirty = true;
        this.visibilityInputChanges++;
    }

    /** Every {@link #markVisibilityDirty} call so far (see {@link #visibilityInputChanges()}). */
    private long visibilityInputChanges;
    /** View sections installed and dematerialized so far: a view that moves without a change in what it holds adds none. */
    private long installs;
    private long dematerializations;
    /** Sections in a view whose generation finished so far, and the one-second window the F3 front rates are taken over. */
    private long finishedInView;
    private long rateWindowTick = -1L;
    private long rateWindowInstalls;
    private long rateWindowFinished;

    /**
     * A column's generation context (shared SURFACE noise chunk, feature plan, surface and biome caches, about 130 KB)
     * is rebuilt from the seed and the persisted column metadata (about 4 ms of CPU), and a column never finishes
     * generating (every column has more sections above and below), so what keeps it is demand, not completeness or
     * time: a context stays while a generation task holds it (generationColumnPins) or while any view's working set
     * covers its column, and goes the moment neither holds. The working set is the square of columns the view's outer
     * ring reaches (its inner box and its visible sections: the columns whose next sections are requested as the view
     * moves), moving with the view the way the far shell does (one chunk of hysteresis). A far-ring column asks for
     * its surface sections once, when it enters the ring; its context is built for that and dropped after it.
     */
    private final FarShell contextWorkingSet = new FarShell(new FarShell.Tickets() {
        @Override
        public void add(long column) {
        }

        @Override
        public void remove(long column) {
            SectionRuntime.this.dropGenerationContextIfUnneeded(column);
        }
    });
    private long generationContextDrops;
    private long generationContextBuilds;

    /** Contexts dropped because nothing needed them so far. */
    public long generationContextDropCount() {
        return this.generationContextDrops;
    }

    /** Contexts built so far (a context dropped and needed again is built again). */
    public long generationContextBuildCount() {
        return this.generationContextBuilds;
    }

    private void refreshContextWorkingSet(UUID viewId) {
        if (!SectionWorldgenEntry.isManaged(this.level) || SectionWorldgenEntry.isTestFixture(this.level)) {
            return;
        }
        SectionTrackingView view = this.views.get(viewId);
        if (view == null) {
            return;
        }
        ViewRingState rings = this.viewRingStates.get(viewId);
        int radius = Math.max(view.radiusXZ(), rings == null ? 0 : rings.rings().outer());
        this.contextWorkingSet.update(viewId, SectionPosKey.x(view.center()), SectionPosKey.z(view.center()), radius);
    }

    /**
     * Pending writes into sections no view holds go to the spill instead of staying in memory: at the edge of the
     * loaded area every generated section writes into sections beyond it, and a long flight in one direction would
     * hold all of them. Demand decides, not time: a section is offered when a write arrives for it and when the last
     * view lets it go, and its writes come back at the drain of its own FEATURES.
     */
    private static final int SPILL_SECTIONS_PER_TICK = 32;

    private void spillPendingWrites() {
        if (this.pendingSpillStore == null) {
            return;
        }
        if (!this.spillAttached) {
            if (!SectionWorldgenEntry.isManaged(this.level)) {
                return;
            }
            this.deferredWriteBus.setSpill(this.pendingSpillStore);
            this.spillAttached = true;
        }
        this.deferredWriteBus.spillPending(
                this::isWithinAnyView,
                SPILL_SECTIONS_PER_TICK);
    }

    private void dropGenerationContextIfUnneeded(long chunkKey) {
        if (this.generationColumnPins.get(chunkKey) > 0 || this.contextWorkingSet.holds(chunkKey)) {
            return;
        }
        if (this.generationColumns.remove(chunkKey) != null) {
            com.maxy.section.generation.CarverReplay.forgetColumn(this.level.getChunkSource().randomState(), chunkKey);
            this.generationContextDrops++;
        }
    }

    /** Dev measurement (server thread, nothing in flight): drops every column generation context; returns how many. */
    public int dropGenerationColumnsForMeasure() {
        int count = this.generationColumns.size();
        this.generationColumns.clear();
        return count;
    }

    /** Dev: holder events by cause, so far: box add, box leave (released), outer add, outer remove, far add, far remove. */
    private final long[] holderEvents = new long[6];

    public long[] holderEventCounts() {
        return this.holderEvents.clone();
    }

    /** Dev: sections an install actually materialized (an install of one that is loaded already does nothing). */
    private long materializations;

    public long materializationCount() {
        return this.materializations;
    }

    public long installCount() {
        return this.installs;
    }

    public long dematerializationCount() {
        return this.dematerializations;
    }


    /**
     * Visibility input changes so far. A search needs at least one of these before it (design 4.4), so checks
     * compare the two counts: a search without a change is a regression.
     */
    public long visibilityInputChanges() {
        return this.visibilityInputChanges;
    }
    /** {@code -Dmaxy.diag=true}: section state in the log every 10 ticks and at each visibility search ([MaxYDiag]). */
    private static final boolean DIAG = Boolean.getBoolean("maxy.diag");
    /** An outer section stays a holder this long after a player last could see it (ticks). */
    private static final long OUTER_GRACE_TICKS = 200L;
    /** How far past its edge an outer holder lingers, in sections (the far ring's hysteresis). */
    private static final int RING_HYSTERESIS = FarRingSections.HYSTERESIS;
    private long visibilityRefreshTick = Long.MIN_VALUE / 2;
    /** Ticks between two visibility searches (and far-ring passes). */
    public static final int VISIBILITY_SEARCH_TICKS = 5;

    private static it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap noVisibility() {
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap depths = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        depths.defaultReturnValue(Integer.MAX_VALUE);
        return depths;
    }

    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet viewGenerationWishes =
            new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    private static final int MAX_SECTION_FACE_MASKS = 65_536;
    /** Open-face masks of generated sections (VisibilityOrder.World#openFaces), LRU-bounded and dropped when they change. */
    private final it.unimi.dsi.fastutil.longs.Long2ByteLinkedOpenHashMap sectionFaceMasks =
            createFaceMaskMap();

    private static it.unimi.dsi.fastutil.longs.Long2ByteLinkedOpenHashMap createFaceMaskMap() {
        it.unimi.dsi.fastutil.longs.Long2ByteLinkedOpenHashMap map =
                new it.unimi.dsi.fastutil.longs.Long2ByteLinkedOpenHashMap();
        map.defaultReturnValue((byte) -1);
        return map;
    }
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
    private static final int VIEW_GENERATION_MIN_IN_FLIGHT = 384;
    private static final int VIEW_GENERATION_MAX_IN_FLIGHT = 4096;
    private static final int VIEW_GENERATION_BACKLOG_SECONDS = 2;
    private static final int VIEW_GENERATION_REORDER_TICKS = 5;
    /** How far ahead along the players' movement the order looks. */
    private static final int VIEW_GENERATION_LOOKAHEAD_TICKS = 40;
    /** Set when an inner or lookahead wish arrives so ordering refreshes immediately. */
    private boolean priorityWishAdded;

    private void admitViewGeneration() {
        if (this.viewGenerationWishes.isEmpty()) {
            this.priorityWishAdded = false;
            return;
        }
        List<ServerPlayer> players = this.level.players();
        if (players.isEmpty()) {
            // Nobody to see: request everything, as before.
            long[] all = this.viewGenerationWishes.toLongArray();
            this.viewGenerationWishes.clear();
            this.priorityWishAdded = false;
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
        int effectiveLimit = this.priorityWishAdded
                ? Math.min(VIEW_GENERATION_MAX_IN_FLIGHT, this.viewGenerationInFlight + 256)
                : this.viewGenerationInFlight;
        int capacity = effectiveLimit - inFlight;
        if (capacity <= 0) {
            return;
        }

        long key = 0L;
        for (ServerPlayer player : players) {
            key = key * 31 + SectionPos.asLong(player.blockPosition());
        }
        boolean stale = this.priorityWishAdded
                || this.viewGenerationOrder.length == 0
                || key != this.viewGenerationOrderKey
                || this.tickCount - this.viewGenerationOrderTick >= VIEW_GENERATION_REORDER_TICKS;
        this.priorityWishAdded = false;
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
     * Visibility, and the outer-ring holders it implies, when a visibility input changed ({@link #markVisibilityDirty}).
     * A player's search (VisibilityOrder) reaches out to its outer ring only through loaded sections:
     * an unloaded section ends it but is itself visible. The outer-ring sections the search reaches
     * get holders, so generation spreads as far as it is visible and no further.
     */
    private static LongOpenHashSet union(LongOpenHashSet first, LongOpenHashSet second) {
        LongOpenHashSet union = new LongOpenHashSet(first);
        union.addAll(second);
        return union;
    }

    private boolean hasPendingFarColumns() {
        if (this.ringHoldings.size() != this.viewRingStates.size()) {
            return true;
        }
        for (RingHoldings holdings : this.ringHoldings.values()) {
            if (holdings.pendingColumns() > 0) {
                return true;
            }
        }
        return false;
    }

    private void refreshVisibility() {
        // The one time input: an outer section that was not seen for OUTER_GRACE_TICKS leaves the ring.
        if (this.tickCount >= this.visibilityExpiryTick) {
            this.markVisibilityDirty();
        }
        // Every VISIBILITY_SEARCH_TICKS when an input changed (or far-ring metadata is still pending):
        // a search is a flood fill over the outer ring plus a far-ring pass, so input changes wait for
        // the next search instead of each starting one, and an idle view runs no searches.
        // VISIBILITY_SEARCH_TICKS is the steady-state upper bound; when inputs actually changed
        // (e.g. prefetched sections or far column metadata arrived) during active loading, advance
        // immediately on the next tick instead of waiting 5 ticks per expansion wave.
        boolean activeReloadProgress = this.visibilityDirty
                && (!this.awaitingDiskLoad.isEmpty()
                        || !this.diskReady.isEmpty()
                        || (this.hasPendingFarColumns() && SectionWorldgenEntry.isManaged(this.level)));
        int cadence = activeReloadProgress ? 1 : VISIBILITY_SEARCH_TICKS;
        boolean due = this.tickCount - this.visibilityRefreshTick >= cadence;
        if (this.viewRingStates.isEmpty() || !due || (!this.visibilityDirty && !this.hasPendingFarColumns())) {
            return;
        }
        this.visibilityRefreshTick = this.tickCount;
        this.visibilitySearchCount++;
        this.visibilityDirty = false;
        this.visibilityExpiryTick = Long.MAX_VALUE;
        int sectionsCount = this.level.getSectionsCount();
        // A section never loaded but declared air is passed like loaded air: the search reaches the surface behind it
        // at once instead of one layer per search. What the section really holds wins as soon as it is known.
        VisibilityOrder.World world = new VisibilityOrder.World() {
            @Override
            public boolean unknown(long pos) {
                return this.probeFaces(pos) < 0;
            }

            @Override
            public int openFaces(long pos) {
                int faces = this.probeFaces(pos);
                return faces >= 0 ? faces : VisibilityOrder.ALL_FACES;
            }

            @Override
            public int probeFaces(long pos) {
                byte cached = SectionRuntime.this.sectionFaceMasks.get(pos);
                if (cached >= 0) {
                    return cached;
                }
                if (SectionRuntime.this.isSectionLoaded(pos) || SectionRuntime.this.hasKnownFaces(pos)) {
                    return SectionRuntime.this.openFaces(pos);
                }
                return SectionRuntime.this.isDeclaredAir(pos) ? VisibilityOrder.ALL_FACES : -1;
            }
        };
        // One view: its depths are the merged depths (no per-entry merge). Several views: the minimum per section.
        boolean single = this.viewRingStates.size() == 1;
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap merged = single ? null : noVisibility();
        for (Map.Entry<UUID, ViewRingState> entry : this.viewRingStates.entrySet()) {
            UUID viewId = entry.getKey();
            ViewRingState state = entry.getValue();
            ViewRings rings = state.rings();
            it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap depths = VisibilityOrder.depths(
                    state.center(), rings.outer(), verticalRadius(rings.outer(), sectionsCount), world,
                    this.visibilityScratch);
            if (single) {
                depths.defaultReturnValue(Integer.MAX_VALUE);
                merged = depths;
            }
            LongOpenHashSet outer = new LongOpenHashSet();
            for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry depth : depths.long2IntEntrySet()) {
                long pos = depth.getLongKey();
                if (!single && depth.getIntValue() < merged.get(pos)) {
                    merged.put(pos, depth.getIntValue());
                }
                if (this.isSectionYInRange(pos)
                        && rings.ringOf(sectionDistance(pos, state.center())) == ViewRings.Ring.OUTER) {
                    outer.add(pos);
                }
            }
            RingHoldings previous = this.ringHoldings.get(viewId);
            long now = this.tickCount;
            // The grace map belongs to this view's holdings and the record is replaced below: it is updated in place.
            it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap lastVisible = previous == null
                    ? new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap() : previous.lastVisible();
            for (long pos : outer) {
                lastVisible.put(pos, now);
            }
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
                    this.visibilityExpiryTick = Math.min(
                            this.visibilityExpiryTick, seenEntry.getLongValue() + OUTER_GRACE_TICKS + 1);
                } else {
                    seen.remove();
                }
            }
            // Spatial hysteresis: an outer holder that the ring's edge has just passed (at most RING_HYSTERESIS sections
            // beyond it) stays until it is farther than that, so a player who steps back and forth over a section
            // boundary does not release and reinstall the face of the ring on every step. Only sections already held
            // linger; nothing is added beyond the ring.
            if (previous != null) {
                for (long pos : previous.outer()) {
                    if (!outer.contains(pos) && this.isSectionYInRange(pos)) {
                        int distance = sectionDistance(pos, state.center());
                        if (distance > rings.outer() && distance <= rings.outer() + RING_HYSTERESIS) {
                            outer.add(pos);
                        }
                    }
                }
            }
            // The same for the inner box: what it just left stays held, visible or not, while within the band.
            LongOpenHashSet leavers = this.boxLeavers.get(viewId);
            if (leavers != null) {
                it.unimi.dsi.fastutil.longs.LongIterator each = leavers.iterator();
                while (each.hasNext()) {
                    long pos = each.nextLong();
                    int distance = sectionDistance(pos, state.center());
                    if (distance > rings.inner() && distance <= rings.inner() + RING_HYSTERESIS
                            && this.isSectionYInRange(pos)) {
                        outer.add(pos);
                    } else {
                        each.remove();
                    }
                }
            }
            // The far ring reads column surfaces (markVisibilityDirty covers their arrival), so it is recomputed
            // with the search that saw the change.
            // Every column the far ring reads a surface for (out to far + hysteresis) is held before it is read.
            if (SectionWorldgenEntry.isManaged(this.level) && !SectionWorldgenEntry.isTestFixture(this.level)
                    && !"1".equals(System.getenv("MAXY_NO_FAR_SHELL"))) { // TEMP switch for the A/B
                this.farShell.update(viewId, SectionPosKey.x(state.center()), SectionPosKey.z(state.center()),
                        rings.far() + FarRingSections.HYSTERESIS);
                this.refreshContextWorkingSet(viewId);
            }
            FarRingSections.Result far = FarRingSections.compute(state.center(), rings,
                    this.level.getMinSection(), this.level.getMaxSection(), this::farColumnSections,
                    previous == null ? null : previous.far(), com.maxy.Config.FAR_RING_SHELL.get());
            // Holders are the outer and far sets; a section in both is one holder. Compared in place (no union copies).
            LongOpenHashSet farNow = far.positions();
            if (previous != null) {
                FarRingSections.handInward(state.center(), rings, previous.far(), farNow, outer);
            }
            int removed = 0;
            int added = 0;
            if (previous != null) {
                for (long pos : previous.outer()) {
                    if (!outer.contains(pos) && !farNow.contains(pos)) {
                        this.removeRingHolder(pos, viewId);
                        this.holderEvents[3]++;
                        removed++;
                    }
                }
                for (long pos : previous.far()) {
                    if (!previous.outer().contains(pos) && !outer.contains(pos) && !farNow.contains(pos)) {
                        this.removeRingHolder(pos, viewId);
                        this.holderEvents[5]++;
                        removed++;
                    }
                }
            }
            for (long pos : outer) {
                if (previous == null || !previous.outer().contains(pos) && !previous.far().contains(pos)) {
                    this.addRingHolder(pos, viewId);
                    this.holderEvents[2]++;
                    added++;
                }
            }
            for (long pos : farNow) {
                if (!outer.contains(pos) && (previous == null || !previous.outer().contains(pos) && !previous.far().contains(pos))) {
                    this.addRingHolder(pos, viewId);
                    this.holderEvents[4]++;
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
                MaxYMod.LOGGER.info("[MaxYDiag] search tick={} visible={} frontier={} visibleOuter={} "
                                + "added={} removed={} held={}",
                        this.tickCount, depths.size(), frontier, outer.size(), added, removed,
                        union(outer, farNow).size());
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
            long rank;
            if (depth == 0) {
                rank = 0L;
            } else if (this.isInnerSection(pos)) {
                rank = 1L;
            } else if (this.isLookaheadSection(pos)) {
                rank = 2L;
            } else if (depth < Integer.MAX_VALUE) {
                rank = 3L;
            } else {
                rank = 4L;
            }
            keys[index] = rank << 32 | Math.min((long) (best * 16.0), 0xFFFFFFFFL);
        }
        if (order.length > 1) {
            it.unimi.dsi.fastutil.Arrays.quickSort(
                    0,
                    order.length,
                    (first, second) -> Long.compare(keys[first], keys[second]),
                    (first, second) -> {
                        long tmpPos = order[first];
                        order[first] = order[second];
                        order[second] = tmpPos;
                        long tmpKey = keys[first];
                        keys[first] = keys[second];
                        keys[second] = tmpKey;
                    });
        }
        return order;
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
            LevelChunkSection section = index < 0 ? null : ColumnSections.peek(chunk, SectionPos.y(pos));
            if (section != null && !section.hasOnlyAir()) {
                faces = SectionFaces.of(section);
            }
        }
        this.putSectionFaceMask(pos, (byte) faces);
        return faces;
    }

    private void putSectionFaceMask(long pos, byte faces) {
        this.sectionFaceMasks.putAndMoveToLast(pos, faces);
        if (this.sectionFaceMasks.size() > MAX_SECTION_FACE_MASKS) {
            this.sectionFaceMasks.removeFirstByte();
        }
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

    /**
     * Applies a tick's section level transitions. Multi-section dematerializations in the same column
     * are grouped so tick/block-entity captures scan each column's containers at most once, while
     * preserving nearest-player-first ordering for loads and generation requests.
     */
    private void applyChangedBatch(Set<Long> changed) {
        long[] ordered = this.nearestPlayerFirst(changed);
        Long2ObjectOpenHashMap<LongOpenHashSet> dematsByChunk = null;
        for (long pos : ordered) {
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder == null || holder.getTicketLevel() <= SectionLevel.FULL_SECTION_LEVEL) {
                continue;
            }
            long chunkKey = SectionPosKey.chunkKey(pos);
            ColumnStore column = this.columns.get(chunkKey);
            if (column == null || !this.isSectionMaterialized(pos, column)) {
                continue;
            }
            if (dematsByChunk == null) {
                dematsByChunk = new Long2ObjectOpenHashMap<>();
            }
            dematsByChunk.computeIfAbsent(chunkKey, ignored -> new LongOpenHashSet()).add(pos);
        }

        if (dematsByChunk == null) {
            for (long pos : ordered) {
                this.applyChangedLevel(pos);
            }
            return;
        }

        // Batch-capture columns that have 2+ dematerializing sections AND non-empty tick/BE state.
        Long2ObjectOpenHashMap<ColumnCaptureBatch> batches = null;
        for (Long2ObjectMap.Entry<LongOpenHashSet> entry : dematsByChunk.long2ObjectEntrySet()) {
            LongOpenHashSet sections = entry.getValue();
            if (sections.size() < 2) {
                continue;
            }
            ColumnStore column = this.columns.get(entry.getLongKey());
            if (column == null) {
                continue;
            }
            LevelChunk chunk = column.getChunk();
            if (chunk.getBlockTicks().count() == 0
                    && chunk.getFluidTicks().count() == 0
                    && chunk.getBlockEntities().isEmpty()
                    && ((ChunkAccessAccessor) chunk).maxy$getPendingBlockEntities().isEmpty()) {
                continue;
            }
            ColumnCaptureBatch batch = this.captureColumnBatch(chunk, sections);
            if (batch != null) {
                if (batches == null) {
                    batches = new Long2ObjectOpenHashMap<>();
                }
                batches.put(entry.getLongKey(), batch);
            }
        }

        if (batches == null) {
            for (long pos : ordered) {
                this.applyChangedLevel(pos);
            }
            return;
        }

        ColumnCaptureBatch previous = COLUMN_CAPTURE.get();
        try {
            for (long pos : ordered) {
                ColumnCaptureBatch batch = batches.get(SectionPosKey.chunkKey(pos));
                if (batch != null) {
                    COLUMN_CAPTURE.set(batch);
                } else if (previous == null) {
                    COLUMN_CAPTURE.remove();
                } else {
                    COLUMN_CAPTURE.set(previous);
                }
                this.applyChangedLevel(pos);
            }
        } finally {
            if (previous == null) {
                COLUMN_CAPTURE.remove();
            } else {
                COLUMN_CAPTURE.set(previous);
            }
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
            this.removeAwaitingDiskLoad(pos);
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
                if (this.addAwaitingDiskLoad(pos) && !this.store.prefetch(pos)) {
                    this.diskReady.enqueue(pos);
                }
            } else {
                this.removeAwaitingDiskLoad(pos);
                // Already installed: the ticking edge of a moving view crossed it, which is no load. Installing it
                // again would mark the visibility dirty (a full search each time the edge crosses).
                if (!this.isSectionMaterialized(pos, column)) {
                    this.installViewSection(pos);
                }
            }
        } else if (level <= SectionLevel.FULL_SECTION_LEVEL) {
            // Column is still loading asynchronously in ChunkMap: start prefetching saved section
            // data in parallel on reader threads so inner/outer/far sections are ready in RAM when
            // onChunkLoad fires (avoiding synchronous disk reads on the server thread).
            this.store.prefetch(pos);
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
        this.markVisibilityDirty();
        this.installs++;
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
        boolean[] anyPrefetched = {false};
        this.store.drainPrefetched(
                pos -> {
                    SectionHolder holder = this.sectionMap.getSection(pos);
                    return holder != null && holder.isDataLevel();
                },
                pos -> {
                    anyPrefetched[0] = true;
                    if (this.awaitingDiskLoad.contains(pos)) {
                        this.diskReady.enqueue(pos);
                    }
                });
        if (anyPrefetched[0]) {
            // The search passes through sections whose data is in memory (hasKnownFaces): it can
            // reach further now, without waiting for them to be installed.
            this.visibilityDirty = true;
        }
        long start = System.nanoTime();
        int installed = 0;
        while (!this.diskReady.isEmpty()
                && (installed < DISK_INSTALL_MIN_PER_TICK || System.nanoTime() - start < DISK_INSTALL_BUDGET_NANOS)) {
            long pos = this.diskReady.dequeueLong();
            if (!this.removeAwaitingDiskLoad(pos)) {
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

    private boolean addAwaitingDiskLoad(long pos) {
        if (!this.awaitingDiskLoad.add(pos)) {
            return false;
        }
        this.pendingDiskLoadsByChunk.addTo(SectionPosKey.chunkKey(pos), 1);
        return true;
    }

    private boolean removeAwaitingDiskLoad(long pos) {
        if (!this.awaitingDiskLoad.remove(pos)) {
            return false;
        }
        long chunkKey = SectionPosKey.chunkKey(pos);
        int prev = this.pendingDiskLoadsByChunk.addTo(chunkKey, -1);
        if (prev <= 1) {
            this.pendingDiskLoadsByChunk.remove(chunkKey);
        }
        return true;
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
        this.putSectionFaceMask(pos, (byte) SectionFaces.of(section));
        this.markVisibilityDirty();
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
            if (!wasBlockTicking) {
                this.blockTickingByChunk.computeIfAbsent(chunkKey, ignored -> new LinkedHashSet<>()).add(pos);
                this.randomTickCache.remove(chunkKey);
            }
        } else if (wasBlockTicking) {
            this.removeChunkEntry(this.blockTickingByChunk, chunkKey, pos);
            this.randomTickCache.remove(chunkKey);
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
        this.randomTickCache.remove(chunkKey);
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
        this.markVisibilityDirty();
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

            LevelChunkSection section = ColumnSections.peek(chunk, sectionY);
            if (section == null || section.hasOnlyAir()) {
                continue;
            }

            if (skyLight.getDataLayerData(SectionPos.of(chunk.getPos(), sectionY)) == null) {
                return false;
            }
        }

        return true;
    }

    /** Progress of the 3D spawn view aligned to vanilla's {@code spawnChunkRadius}. */
    public record SpawnViewProgress(int loaded, int total) {
        public boolean isComplete() {
            return this.total <= 0 || this.loaded >= this.total;
        }
    }

    /**
     * Synchronises the 3D spawn view with vanilla's {@code spawnChunkRadius} around {@code spawnPos}:
     * a 3D cube of horizontal and vertical radius {@code spawnChunkRadius} clamped to the level's
     * vertical bounds, removed when {@code spawnChunkRadius <= 0}.
     */
    public void syncSpawnView(BlockPos spawnPos, int spawnChunkRadius) {
        if (!Config.p3Enabled()) {
            return;
        }
        int clampedRadius = Math.max(0, Math.min(32, spawnChunkRadius));
        if (clampedRadius == 0) {
            if (this.spawnView != null) {
                this.removeView(SPAWN_VIEW_ID);
            }
            this.spawnViewRadius = 0;
            return;
        }
        int sectionX = SectionPos.blockToSectionCoord(spawnPos.getX());
        int sectionZ = SectionPos.blockToSectionCoord(spawnPos.getZ());
        int sectionY = Mth.clamp(
                SectionPos.blockToSectionCoord(spawnPos.getY()),
                this.level.getMinSection(),
                this.level.getMaxSection() - 1);
        long center = SectionPos.asLong(sectionX, sectionY, sectionZ);
        if (this.spawnView != null && this.spawnViewCenter == center && this.spawnViewRadius == clampedRadius) {
            return;
        }
        int sectionSpan = this.level.getMaxSection() - this.level.getMinSection();
        int vertRadius = SectionVerticalWindow.radiusY(sectionSpan, clampedRadius);
        SectionTrackingView view = SectionTrackingView.of(center, clampedRadius, vertRadius);
        this.spawnViewCenter = center;
        this.spawnViewRadius = clampedRadius;
        this.spawnView = view;
        this.updateForcedView(SPAWN_VIEW_ID, view);
    }

    /** How many 3D spawn sections are currently loaded out of the clamped 3D spawn box. */
    public SpawnViewProgress spawnViewProgress() {
        SectionTrackingView view = this.spawnView;
        if (view == null) {
            return new SpawnViewProgress(0, 0);
        }
        int cx = SectionPosKey.x(view.center());
        int cy = SectionPosKey.y(view.center());
        int cz = SectionPosKey.z(view.center());
        int rx = view.radiusXZ();
        int ry = view.getRadiusY();
        int loaded = 0;
        int total = 0;
        for (int x = cx - rx; x <= cx + rx; x++) {
            for (int z = cz - rx; z <= cz + rx; z++) {
                for (int y = cy - ry; y <= cy + ry; y++) {
                    long pos = SectionPosKey.asLong(x, y, z);
                    if (this.isSectionYInRange(pos)) {
                        total++;
                        if (this.isSectionLoaded(pos)) {
                            loaded++;
                        }
                    }
                }
            }
        }
        return new SpawnViewProgress(loaded, total);
    }

    /**
     * Synchronously drives 3D spawn-section generation/loading during {@code MinecraftServer.prepareLevels}
     * until every section in the 3D spawn box aligned to {@code spawnChunkRadius} is loaded.
     */
    public SpawnViewProgress prepareSpawnSections(MinecraftServer server, BlockPos spawnPos, int spawnChunkRadius) {
        this.syncSpawnView(spawnPos, spawnChunkRadius);
        SpawnViewProgress progress = this.spawnViewProgress();
        if (progress.isComplete()) {
            return progress;
        }

        long startNanos = System.nanoTime();
        long lastProgressNanos = startNanos;
        long lastLogNanos = startNanos;
        int lastLoaded = progress.loaded();
        net.minecraft.server.level.ServerChunkCache chunks = this.level.getChunkSource();

        while (!progress.isComplete() && !this.closing && !Thread.currentThread().isInterrupted()) {
            this.tick();
            int drained = 0;
            while (drained < 64 && chunks.pollTask()) {
                drained++;
            }
            if (drained == 0) {
                java.util.concurrent.locks.LockSupport.parkNanos(500_000L);
            }
            progress = this.spawnViewProgress();
            long now = System.nanoTime();
            if (progress.loaded() != lastLoaded) {
                lastLoaded = progress.loaded();
                lastProgressNanos = now;
            }
            if (now - lastLogNanos >= 1_000_000_000L) {
                lastLogNanos = now;
                int pct = progress.total() == 0 ? 100 : (int) ((progress.loaded() * 100L) / progress.total());
                MaxYMod.LOGGER.info(
                        "[MaxYSpawnPregen] Preparing 3D spawn sections: {}/{} ({}%) radius={} elapsedMs={}",
                        progress.loaded(),
                        progress.total(),
                        pct,
                        spawnChunkRadius,
                        (now - startNanos) / 1_000_000L);
                notifyBenchSample();
            }
            if (now - lastProgressNanos >= SPAWN_PREGEN_STALL_NANOS) {
                MaxYMod.LOGGER.warn(
                        "[MaxYSpawnPregen] Timed out waiting for 3D spawn sections: {}/{} (radius={}, {})",
                        progress.loaded(),
                        progress.total(),
                        spawnChunkRadius,
                        this.generationProgress());
                break;
            }
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        MaxYMod.LOGGER.info(
                "[MaxYSpawnPregen] Prepared 3D spawn sections: {}/{} in {} ms (radius={}, center={},{},{})",
                progress.loaded(),
                progress.total(),
                elapsedMs,
                spawnChunkRadius,
                spawnPos.getX(),
                spawnPos.getY(),
                spawnPos.getZ());
        return progress;
    }

    private static void notifyBenchSample() {
        try {
            Class.forName("com.maxy.selftest.bench.ServerBenchProfiler")
                    .getMethod("sampleIfDue")
                    .invoke(null);
        } catch (ClassNotFoundException ignored) {
            // Release jar: selftest package absent.
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void syncForcedViews() {
        if (!SectionWorldgenEntry.isTestFixture(this.level)
                && this.level.dimension().equals(net.minecraft.world.level.Level.OVERWORLD)) {
            int spawnRadius = this.level.getGameRules().getInt(net.minecraft.world.level.GameRules.RULE_SPAWN_CHUNK_RADIUS);
            this.syncSpawnView(this.level.getSharedSpawnPos(), spawnRadius);
        }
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
            Heightmap.Types type = entry.getKey();
            java.util.function.Predicate<BlockState> matches = type.isOpaque();
            Heightmap heightmap = entry.getValue();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int current = heightmap.getFirstAvailable(x, z);
                    // A height strictly above this section cannot be raised or lowered by blocks inside it.
                    if (current > maxY) {
                        continue;
                    }
                    if (empty) {
                        if (current > minY && !isHole(metadata, type, x, z, levelMinY)) {
                            ((com.maxy.mixin.HeightmapAccessor) heightmap).maxy$setHeight(x, z, levelMinY);
                        }
                        continue;
                    }
                    if (isHole(metadata, type, x, z, levelMinY)) {
                        continue;
                    }
                    // Not -1: that is a real height, above everything in a world that goes below zero.
                    int top = com.maxy.section.HeightmapScan.NONE;
                    for (int y = 15; y >= 0; y--) {
                        if (matches.test(section.getBlockState(x, y, z))) {
                            top = minY + y + 1;
                            break;
                        }
                    }
                    if (top > current) {
                        ((com.maxy.mixin.HeightmapAccessor) heightmap).maxy$setHeight(x, z, top);
                    } else if (current > minY && top < current) {
                        ((com.maxy.mixin.HeightmapAccessor) heightmap).maxy$setHeight(x, z,
                                top == com.maxy.section.HeightmapScan.NONE ? levelMinY : top);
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
        this.generatedKeysByColumn.add(SectionPos.asLong(pos));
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
        this.unparkLateWrites(chunk.getPos());
        Long noiseStart = this.columnNoiseStart.remove(chunkKey);
        if (noiseStart != null) {
            GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.COLUMN_LATENCY, noiseStart);
        }
        ColumnMetadata metadata = this.columnMetadata.load(chunkKey);
        if (metadata == null && SectionWorldgenEntry.isManaged(this.level)) {
            // Lost async write or an older storage format: metadata is a pure function of the
            // seed and column, so regenerate it in the background (as ColumnMetadataStore.saveAsync documents).
            MaxYMod.LOGGER.warn("MaxY: regenerating missing column metadata for {}", chunk.getPos());
            if (com.maxy.section.MaxYMeasure.ENABLED) {
                com.maxy.section.MaxYMeasure.metaOrigin(chunkKey, 2); // TEMP measurement
            }
            this.requestColumnMetadata(chunkKey).thenAcceptAsync(regenerated -> {
                ColumnStore current = this.columns.get(chunkKey);
                if (current != null && current.getChunk() == chunk) {
                    initializeHeightmaps(chunk, regenerated);
                    this.restoreCarverSnapshots(chunk.getPos());
                }
            }, chunkMainThread(this.level));
        }
        if (metadata != null && SectionWorldgenEntry.isManaged(this.level)) {
            initializeHeightmaps(chunk, metadata);
            this.restoreCarverSnapshots(chunk.getPos());
        }
        // GameTest uses a non-managed flat fixture rather than the worldgen pipeline. Its test
        // columns need metadata too, but this branch never runs for a production managed level.
        if (metadata == null && SectionWorldgenEntry.isTestFixture(this.level)) {
            this.initializeColumnMetadataForTest(chunkKey);
        }
        ColumnStore column = new ColumnStore(chunk);
        this.columns.put(chunkKey, column);
        this.markVisibilityDirty();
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
        if (!SectionWorldgenEntry.isManaged(this.level) || chunk.getHighestFilledSectionIndex() >= 0) {
            this.queueSkyLightFlush(chunk);
        }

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

    /** A column loads: the late writes the store kept for it are its own again (see VanillaSectionDeferredWriteBus). */
    private void unparkLateWrites(ChunkPos column) {
        java.util.Map<Long, java.util.List<com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite>> stored =
                java.util.Map.of();
        if (this.lateWriteStore != null) {
            try {
                stored = this.lateWriteStore.read(column);
                if (!stored.isEmpty()) {
                    this.lateWriteStore.clear(column);
                }
            } catch (java.io.IOException | RuntimeException failure) {
                MaxYMod.LOGGER.warn("MaxY: could not read the stored late writes of {}", column, failure);
            }
        }
        this.deferredWriteBus.unparkColumn(column, this.level.getMinSection(), this.level.getMaxSection(), stored);
    }

    /**
     * Stores the parked late writes of unloaded columns, every {@link #LATE_WRITE_FLUSH_TICKS} ticks (or now, when
     * {@code force}, as the level closes). A write that fails to store goes back into memory.
     */
    private void flushParkedLateWrites(boolean force) {
        if (this.lateWriteStore == null || !this.deferredWriteBus.hasParked()) {
            return;
        }
        if (!force && ++this.lateWriteFlushCountdown < LATE_WRITE_FLUSH_TICKS) {
            return;
        }
        this.lateWriteFlushCountdown = 0;
        java.util.Map<Long, java.util.Map<Long, java.util.List<com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite>>> parked =
                this.deferredWriteBus.drainParked();
        // The saved copy no longer holds these: it must be saved again.
        this.pendingWriteData.setDirty();
        for (java.util.Map.Entry<Long, java.util.Map<Long, java.util.List<com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite>>> column
                : parked.entrySet()) {
            ChunkPos pos = new ChunkPos(column.getKey());
            try {
                this.lateWriteStore.append(pos, column.getValue());
            } catch (java.io.IOException | RuntimeException failure) {
                MaxYMod.LOGGER.warn("MaxY: could not store the late writes of {}; kept in memory", pos, failure);
                this.deferredWriteBus.requeueParked(column.getValue());
            }
        }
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
        this.restoredSkyDigestByChunk.remove(chunkKey);
        this.skyLightDeferUntilTick.remove(chunkKey);
        this.dirtySkyChunks.remove(chunkKey);
        this.prefetchedCarverTags.remove(chunkKey);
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
        this.markVisibilityDirty();
        this.columnSections.remove(chunkKey);
        this.clearBlockEntityIndex(chunkKey);
        this.generationColumns.remove(chunkKey);
        this.structureColumns.remove(chunkKey);
        this.neighbourStarts.remove(chunkKey);
        this.columnMetadata.remove(chunkKey);
        // Pending writes into this column's sections are kept (and saved): their sections apply them. Late writes
        // leave memory for the store (flushed on the tick), and come back when the column loads.
        if (this.lateWriteStore != null) {
            this.deferredWriteBus.parkColumn(chunk.getPos(), this.level.getMinSection(), this.level.getMaxSection());
        }
        this.persistCarverSnapshots(chunk.getPos());
        this.discardGeneratedSections(chunk.getPos());
        // By Y, not by walking every generated section of the level.
        for (long sectionKey : this.generatedKeysByColumn.drain(chunkKey)) {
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
    /**
     * Called from {@code ChunkSerializer.read} (off the server thread) for reloaded LEVELCHUNKs:
     * preloads column metadata and raw carver-snapshot NBT in parallel so {@link #onChunkLoad}
     * does not perform synchronous region-file I/O on the server thread.
     */
    public static void prefetchColumnOnRead(ServerLevel level, ChunkPos pos) {
        SectionRuntime runtime = get(level);
        if (runtime == null || !SectionWorldgenEntry.isManaged(level)) {
            return;
        }
        long chunkKey = pos.toLong();
        runtime.columnMetadata.load(chunkKey);
        if (runtime.carverSnapshots != null) {
            CompoundTag raw = runtime.carverSnapshots.loadRawTag(pos);
            runtime.prefetchedCarverTags.put(chunkKey, java.util.Optional.ofNullable(raw));
        }
    }

    private void restoreCarverSnapshots(ChunkPos chunkPos) {
        if (this.carverSnapshots == null) {
            return;
        }
        long chunkKey = chunkPos.toLong();
        java.util.Optional<CompoundTag> prefetched = this.prefetchedCarverTags.remove(chunkKey);
        CompoundTag raw = prefetched != null ? prefetched.orElse(null) : this.carverSnapshots.loadRawTag(chunkPos);
        if (raw == null || raw.isEmpty()) {
            return;
        }
        this.carverRecordColumns.add(chunkKey);
        SectionStorage storage = this.store.getStorage();
        Map<Integer, LevelChunkSection> snapshots = this.carverSnapshots.decodeFiltered(
                chunkPos,
                raw,
                sectionY -> {
                    SectionPos pos = SectionPos.of(chunkPos.x, sectionY, chunkPos.z);
                    long key = pos.asLong();
                    return !this.generatedSections.containsAtLeast(pos, SectionStatus.CARVERS)
                            && this.store.get(key) == null
                            && (storage == null || !storage.isOnDisk(key));
                });
        for (Map.Entry<Integer, LevelChunkSection> entry : snapshots.entrySet()) {
            SectionPos pos = SectionPos.of(chunkPos.x, entry.getKey(), chunkPos.z);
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
            boolean wasLoaded = this.isSectionLoaded(pos);
            this.materializeSectionInternal(pos);
            if (!wasLoaded && this.isSectionLoaded(pos)) {
                this.materializations++;
            }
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
        ColumnSections.require(chunk, sectionY);
        int index = sectionIndex(chunk, sectionY);
        if (index < 0) {
            return;
        }

        ColumnSectionIndex columnIndex = this.columnSections.get(SectionPosKey.chunkKey(pos));
        if (columnIndex != null) {
            columnIndex.add(pos);
        }
        LevelChunkSection current = ColumnSections.peek(chunk, sectionY);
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
                data = this.materializeGeneratedSection(pos, chunk, generated, data);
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
                    ColumnSections.install(chunk, sectionY, section);
                    this.randomTickCache.remove(SectionPosKey.chunkKey(pos));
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
                byte[] restoredBlockLight = this.restoreSectionLight(pos, chunk, section, data);

                this.onSkySectionLoaded(chunk, pos);
                this.queueSkyLightFlush(chunk);

                this.lightLifecycle.onSectionLoaded(pos, chunk, section, restoredBlockLight, this::isSectionLoaded);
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
            LevelChunkSection generated,
            @Nullable SectionData data) {
        GeneratedSectionLifecycle.Stage stage = this.generatedSectionLifecycle.begin(pos);
        this.updateGeneratedSectionStage(pos, stage);

        ColumnSections.install(chunk, SectionPosKey.y(pos), generated);
        this.randomTickCache.remove(SectionPosKey.chunkKey(pos));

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
        this.dirtySkyChunks.add(chunk.getPos().toLong());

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
        if (this.isWithinAnyView(pos)) {
            this.finishedInView++;
        }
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

        // Section-local light readiness (matching isNetworkLightReady): do not stall unrelated
        // sections on a global light-engine backlog once this column's sky flush ran and this
        // section's own sky DataLayer is present.
        LayerLightEventListener skyLight = this.level.getLightEngine().getLayerListener(LightLayer.SKY);
        if (skyLight == null) {
            return true;
        }

        int sectionY = SectionPosKey.y(pos);
        int index = sectionIndex(chunk, sectionY);
        if (index < 0) {
            return true;
        }

        LevelChunkSection section = ColumnSections.peek(chunk, sectionY);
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

    /** Dev: dematerializations by Chebyshev distance to the (first) view's center, capped at 31. */
    private final long[] dematerializedByDistance = new long[32];

    public long[] dematerializedByDistance() {
        return this.dematerializedByDistance.clone();
    }

    public void dematerializeSection(long pos) {
        this.markVisibilityDirty();
        this.dematerializations++;
        for (ViewRingState ringState : this.viewRingStates.values()) {
            this.dematerializedByDistance[Math.min(31, sectionDistance(pos, ringState.center()))]++;
            break;
        }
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
        LevelChunkSection current = ColumnSections.peek(chunk, sectionY);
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
                this.evictable.add(pos);
                this.deferredWriteBus.setEmpty(pos, false);
            } else if (wasMaterialized) {
                clearSectionData(data);
                data.markDirty();
                if (data.isEmpty()) {
                    this.store.delete(pos);
                    // Its blocks are gone and its record with them: regenerating it must not bring them back.
                    this.deferredWriteBus.setEmpty(pos, true);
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
            ColumnSections.release(chunk, sectionY);
            this.randomTickCache.remove(chunk.getPos().toLong());
            this.dirtySkyChunks.add(chunk.getPos().toLong());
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
        this.captureSectionLight(pos, chunk, data);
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
        data.clearSkyLight();
        data.clearPostProcessing();
        data.clearAttachments();
    }

    private void captureSectionLight(long pos, LevelChunk chunk, SectionData data) {
        this.captureBlockLight(pos, data);
        this.captureSkyLight(pos, chunk, data);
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

    private void captureSkyLight(long pos, LevelChunk chunk, SectionData data) {
        if (!this.level.dimensionType().hasSkyLight()) {
            return;
        }
        long chunkKey = chunk.getPos().toLong();
        if (this.pendingSkyLightChunks.contains(chunkKey)) {
            return;
        }
        if (!(((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources sources)) {
            return;
        }
        SectionPos sectionPos = SectionPos.of(pos);
        byte[] skyLight = copyStoredLightData(
                this.level.getLightEngine().getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos),
                LightLayer.SKY,
                sectionPos);
        if (skyLight != null) {
            data.setSkyLight(skyLight, sources.effectiveDigest());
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

    @Nullable
    private byte[] restoreSectionLight(long pos, LevelChunk chunk, LevelChunkSection section, SectionData data) {
        byte[] restoredBlockLight = this.restoreBlockLight(pos, data);
        long chunkKey = chunk.getPos().toLong();
        if (!this.level.dimensionType().hasSkyLight()) {
            return restoredBlockLight;
        }
        if (data.hasSkyLight()) {
            byte[] skyLight = data.getSkyLight();
            boolean hasDigest = data.hasSkySourceDigest();
            long digest = data.getSkySourceDigest();
            data.clearSkyLight();
            this.queueLightData(LightLayer.SKY, SectionPos.of(pos), skyLight);
            if (hasDigest) {
                if (this.restoredSkyDigestByChunk.containsKey(chunkKey)) {
                    if (this.restoredSkyDigestByChunk.get(chunkKey) != digest) {
                        this.dirtySkyChunks.add(chunkKey);
                    }
                } else {
                    this.restoredSkyDigestByChunk.put(chunkKey, digest);
                }
            } else {
                this.dirtySkyChunks.add(chunkKey);
            }
        } else if (section != null && !section.hasOnlyAir()) {
            this.dirtySkyChunks.add(chunkKey);
        }
        return restoredBlockLight;
    }

    @Nullable
    private byte[] restoreBlockLight(long pos, SectionData data) {
        SectionPos sectionPos = SectionPos.of(pos);
        if (data.hasBlockLight()) {
            byte[] blockLight = data.getBlockLight();
            data.clearBlockLight();
            queueLightData(LightLayer.BLOCK, sectionPos, blockLight);
            return data.isPersisted() ? blockLight : null;
        }
        return null;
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
        int[] saved = {0};
        LongOpenHashSet[] failed = {null};
        this.store.forEachByChunk(chunkKey, data -> {
            if (!data.isDirty() && (!force || data.getAccess() == null)) {
                return;
            }

            LevelChunkSection standIn = this.unexposedLiveSection(chunk, data);
            if (chunk instanceof LevelChunk levelChunk && (data.getAccess() != null || standIn != null)) {
                this.captureSectionLight(data.getPos(), levelChunk, data);
            }
            boolean written;
            if (standIn == null) {
                written = this.store.save(data.getPos(), force);
            } else {
                data.setSection(standIn);
                try {
                    written = this.store.save(data.getPos(), force);
                } finally {
                    data.setSection(null);
                }
            }
            if (written) {
                saved[0]++;
            } else {
                if (failed[0] == null) {
                    failed[0] = new LongOpenHashSet();
                }
                failed[0].add(data.getPos());
            }
        });

        return new SectionSaveResult(saved[0], failed[0] == null ? new LongOpenHashSet() : failed[0]);
    }

    /**
     * A generated section is live in its chunk from FEATURES on, but its data gets the section (an access) only at FULL,
     * and its light and spawn stages can wait for as long as the light engine is busy. Edits that land meanwhile (fluid,
     * redstone, falling blocks) mark its data dirty, yet a record written from data holding no section has no blocks:
     * the chunk's save or unload lost them and the section came back as generated. For the write only, the live section
     * stands in for the missing one (the serializer copies it on this thread); the data itself is left as it is, so the
     * lifecycle goes on as if nothing had been saved.
     */
    @Nullable
    private LevelChunkSection unexposedLiveSection(ChunkAccess chunk, SectionData data) {
        if (!(chunk instanceof LevelChunk levelChunk) || !isBlockMaterializationEnabled() || storedSection(data) != null) {
            return null;
        }
        LevelChunkSection live = ColumnSections.peek(levelChunk, SectionPosKey.y(data.getPos()));
        return live == null || live.hasOnlyAir() ? null : live;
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

    private static final LevelChunkSection[] EMPTY_RANDOM_TICK_SECTIONS = new LevelChunkSection[0];
    private static final int[] EMPTY_RANDOM_TICK_YS = new int[0];

    private record RandomTickSections(LevelChunkSection[] sections, int[] sectionYs) {
    }

    private final Long2ObjectOpenHashMap<RandomTickSections> randomTickCache = new Long2ObjectOpenHashMap<>();

    public LevelChunkSection[] getSectionsForRandomTick(LevelChunk chunk) {
        this.randomTickCalls++;
        long chunkKey = chunk.getPos().toLong();
        RandomTickSections cached = this.randomTickCache.get(chunkKey);
        if (cached != null) {
            this.randomTickSectionYs.set(cached.sectionYs());
            this.randomTickSections += cached.sections().length;
            return cached.sections();
        }

        Set<Long> blockTicking = this.blockTickingByChunk.get(chunkKey);
        if (blockTicking == null || blockTicking.isEmpty()) {
            this.randomTickSectionYs.set(EMPTY_RANDOM_TICK_YS);
            return EMPTY_RANDOM_TICK_SECTIONS;
        }

        int size = blockTicking.size();
        int[] ys = new int[size];
        int n = 0;
        for (long pos : blockTicking) {
            ys[n++] = SectionPosKey.y(pos);
        }
        Arrays.sort(ys, 0, n);

        LevelChunkSection[] result = new LevelChunkSection[n];
        int[] sectionYs = new int[n];
        int count = 0;
        for (int i = 0; i < n; i++) {
            int sectionY = ys[i];
            int index = sectionIndex(chunk, sectionY);
            if (index < 0) {
                continue;
            }

            LevelChunkSection section = ColumnSections.peek(chunk, sectionY);
            if (section == null) {
                continue;
            }

            result[count] = section;
            sectionYs[count] = sectionY;
            count++;
        }

        if (count == 0) {
            RandomTickSections empty = new RandomTickSections(EMPTY_RANDOM_TICK_SECTIONS, EMPTY_RANDOM_TICK_YS);
            this.randomTickCache.put(chunkKey, empty);
            this.randomTickSectionYs.set(EMPTY_RANDOM_TICK_YS);
            return EMPTY_RANDOM_TICK_SECTIONS;
        }

        if (count < result.length) {
            result = Arrays.copyOf(result, count);
            sectionYs = Arrays.copyOf(sectionYs, count);
        }

        this.randomTickCache.put(chunkKey, new RandomTickSections(result, sectionYs));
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

    /**
     * The server has started stopping (MinecraftServer.stopServer, before the loop over ChunkMap.hasWork that
     * waits for every chunk). Close() comes only after that loop, so the runtimes stop asking for column
     * metadata and structure columns here: a request made inside the loop would wait on a tick that never comes.
     */
    public static void beginShutdown() {
        for (SectionRuntime runtime : RUNTIMES.values()) {
            runtime.beginClosing();
        }
    }

    /** Checks only: queues a task on the chunk main thread, the queue the stop loop has to run (GameTest). */
    public static void postToChunkMainThreadForTest(ServerLevel level, Runnable task) {
        chunkMainThread(level).execute(task);
    }

    /** The runtimes' requests still in flight, for the stop diagnostic (ServerChunkCacheStopMixin). */
    public static String shutdownState() {
        StringBuilder state = new StringBuilder();
        for (SectionRuntime runtime : RUNTIMES.values()) {
            state.append(String.format(" closing=%s prepares=%d metadata=%d structureTickets=%d",
                    runtime.closing, runtime.pendingPrepares.size(), runtime.metadataRequests.size(),
                    runtime.structureColumnTickets.size()));
        }
        return state.toString();
    }

    /**
     * Checks only: the GameTest server keeps running after a check of beginShutdown, so its runtimes are
     * reopened here (the column requests abandoned by beginShutdown stay abandoned).
     */
    public static void reopenAfterShutdownForTest() {
        for (SectionRuntime runtime : RUNTIMES.values()) {
            runtime.closing = false;
        }
    }

    private void beginClosing() {
        if (this.closing) {
            return;
        }
        this.closing = true;
        this.abandonColumnRequests();
        // The prepare requests still queued on the chunk main thread would run only when that executor is polled,
        // which the stop loop does not do: they are answered here, so the chunks waiting on them can finish.
        for (Map.Entry<CompletableFuture<Void>, Long> queued : this.pendingPrepares.entrySet()) {
            queued.getKey().completeExceptionally(
                    new ColumnMetadataUnavailableException(queued.getValue(), "the server is stopping"));
        }
    }

    /** prepareColumnMetadataForGeneration calls not yet answered, with their column key. Worldgen threads add them. */
    private final java.util.concurrent.ConcurrentHashMap<CompletableFuture<Void>, Long> pendingPrepares =
            new java.util.concurrent.ConcurrentHashMap<>();

    public void close() {
        this.beginClosing();
        for (Long pos : List.copyOf(this.distanceManager.getSourceLevels().keySet())) {
            this.distanceManager.removeAllTickets(pos);
        }

        for (Long pos : List.copyOf(this.getActiveSections())) {
            SectionEntityBridge.updateVisibility(this.level, pos, Visibility.HIDDEN);
        }

        for (ColumnStore column : List.copyOf(this.columns.values())) {
            this.saveSectionsForChunk(column.getChunk());
        }
        this.flushParkedLateWrites(true);
        this.store.saveDirty();
        this.store.flush();
        if (this.pendingSpillStore != null) {
            try {
                this.pendingSpillStore.close();
            } catch (java.io.IOException failure) {
                MaxYMod.LOGGER.warn("MaxY: could not close the pending write spill", failure);
            }
        }
        if (this.lateWriteStore != null) {
            try {
                this.lateWriteStore.close();
            } catch (java.io.IOException failure) {
                MaxYMod.LOGGER.warn("MaxY: could not close the late write store", failure);
            }
        }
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
        this.lastPlayerPositions.clear();
        this.lookaheadStates.clear();
        this.priorityWishAdded = false;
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
        this.randomTickCache.clear();
        this.chunksNeedingReextraction.clear();
        this.chunksNeedingEntityExtraction.clear();
        this.pendingSkyLightChunks.clear();
        this.skyLightRetryAtTick.clear();
        this.pendingDiskLoadsByChunk.clear();
        this.restoredSkyDigestByChunk.clear();
        this.skyLightDeferUntilTick.clear();
        this.dirtySkyChunks.clear();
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
        this.prefetchedCarverTags.clear();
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
        this.generatedKeysByColumn.clear();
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
        this.markVisibilityDirty();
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
        this.randomTickCache.remove(chunkKey);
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

    // A column without metadata starts its background request here. For the far ring the column is inside the view's
    // FarShell, so the request's structure tickets do not change any level.

    private boolean ensureFreshColumnMetadata(long chunkKey) {
        if (SectionWorldgenEntry.isTestFixture(this.level)
                || !SectionWorldgenEntry.isManaged(this.level)
                || this.getGenerationColumn(chunkKey) != null) {
            return true;
        }
        ColumnMetadata metadata = this.peekColumnMetadata(chunkKey);
        if (metadata == null) {
            metadata = this.loadColumnMetadata(chunkKey);
        }
        if (metadata != null && !this.needsNoiseProfile(metadata)) {
            return true;
        }
        // Not ready: the background request is started (or reused); the caller retries later.
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.metaOrigin(chunkKey, 3); // TEMP measurement
        }
        this.requestColumnMetadata(chunkKey);
        return false;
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
            if (com.maxy.section.MaxYMeasure.ENABLED) {
                com.maxy.section.MaxYMeasure.metaOrigin(SectionPosKey.chunkKey(sectionPos), 5); // TEMP measurement
            }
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
        LevelChunkSection seedToCopy = null;
        boolean seedHasNoise = false;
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
                seedToCopy = seed;
                seedHasNoise = true;
                session.resumeFrom(fromStatus);
            }
        } else if (fromStatus.isAfter(SectionStatus.EMPTY)) {
            session.resumeFrom(fromStatus);
        }

        VanillaSectionGenerationPipeline pipeline = SHARED_PIPELINE;
        SectionStatus from = effectiveFrom;
        boolean useWorkers = generator == null
                && finalStateSource == null
                && Config.SECTION_GENERATION_WORKERS.get()
                && SectionWorldgenEntry.isManaged(this.level)
                && targetStatus.isAfter(SectionStatus.BIOMES)
                && from.isBefore(targetStatus);
        if (!useWorkers) {
            if (seedToCopy != null) {
                session.replaceTargetSection(copySection(seedToCopy), seedHasNoise);
            }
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
            if (seedToCopy != null) {
                session.replaceTargetSection(copySection(seedToCopy), seedHasNoise);
            }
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
        LevelChunkSection workerSeed = seedToCopy;
        boolean workerSeedHasNoise = seedHasNoise;
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> workerPart = CompletableFuture.supplyAsync(
                Util.wrapThreadWithTaskName("maxy_section_gen", () -> {
                    if (workerSeed != null) {
                        session.replaceTargetSection(copySection(workerSeed), workerSeedHasNoise);
                    }
                    return pipeline.generate(session, workerStart, workerTarget).execution();
                }),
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
                this.generatedKeysByColumn.add(sectionPos);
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
            this.generatedKeysByColumn.add(sectionPos);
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
                SectionRuntime.this.dropGenerationContextIfUnneeded(chunkKey);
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
        return Config.sectionLifecycleEnabled() && Config.blockMaterializationEnabled();
    }

    private static boolean isEntityMaterializationEnabled() {
        return Config.sectionLifecycleEnabled() && Config.entityMaterializationEnabled();
    }

    private static boolean needsPostLoadProcessing(LevelChunk chunk) {
        if (!chunk.getUpgradeData().isEmpty() || !chunk.getBlockEntitiesPos().isEmpty()) {
            return true;
        }

        return ColumnSections.hasPostProcessing(chunk);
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
        LongOpenHashSet indexed = this.blockEntitiesBySection.get(sectionPos);
        if (indexed != null && !indexed.isEmpty()) {
            List<BlockPos> extracted = null;
            for (long packedPos : indexed) {
                BlockPos blockPos = BlockPos.of(packedPos);
                BlockEntity blockEntity = ((ChunkAccessAccessor) chunk)
                        .maxy$getBlockEntitiesMap()
                        .get(blockPos);
                if (blockEntity == null || blockEntity.isRemoved()) {
                    continue;
                }

                BlockPos immutablePos = blockPos.immutable();
                data.putBlockEntity(
                        immutablePos,
                        blockEntity.saveWithFullMetadata(this.level.registryAccess()));
                if (extracted == null) {
                    extracted = new ArrayList<>();
                }
                extracted.add(immutablePos);
            }

            if (extracted != null) {
                for (BlockPos blockPos : extracted) {
                    chunk.removeBlockEntity(blockPos);
                    this.unindexBlockEntity(blockPos);
                }
            }
        }

        Map<BlockPos, CompoundTag> pending = ((ChunkAccessAccessor) chunk).maxy$getPendingBlockEntities();
        if (pending.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<BlockPos, CompoundTag>> iterator = pending.entrySet().iterator();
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
        Map<BlockPos, CompoundTag> pending = ((ChunkAccessAccessor) chunk).maxy$getPendingBlockEntities();
        if (pending.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<BlockPos, CompoundTag>> iterator = pending.entrySet().iterator();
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

        // While more sections of this column are actively arriving from disk, wait briefly (at most
        // 12 ticks) so the column's sky sources settle once before issuing sky-light updates.
        if (this.pendingDiskLoadsByChunk.get(chunkKey) > 0) {
            int deferUntil = this.skyLightDeferUntilTick.getOrDefault(chunkKey, -1);
            if (deferUntil < 0) {
                this.skyLightDeferUntilTick.put(chunkKey, (int) Math.min(Integer.MAX_VALUE, this.tickCount + 12L));
                this.pendingSkyLightChunks.add(chunkKey);
                return;
            }
            if (this.tickCount < deferUntil) {
                this.pendingSkyLightChunks.add(chunkKey);
                return;
            }
        }
        this.skyLightDeferUntilTick.remove(chunkKey);

        boolean restoredConverged = !this.dirtySkyChunks.remove(chunkKey)
                && this.restoredSkyDigestByChunk.containsKey(chunkKey)
                && this.restoredSkyDigestByChunk.get(chunkKey) == sources.effectiveDigest();
        if (restoredConverged || this.pendingDiskLoadsByChunk.get(chunkKey) <= 0) {
            this.restoredSkyDigestByChunk.remove(chunkKey);
        }

        if (restoredConverged) {
            // Every reloaded section of this column restored converged sky light matching the
            // column's settled sky sources: skip the 256-column checkBlock / propagateLightSources flood.
            sources.clearDirtyColumns();
            if (sources.consumeFullPropagationRequest()) {
                this.level.getChunkSource().getLightEngine().setLightEnabled(chunk.getPos(), true);
            }
        } else {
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
        }

        if (!this.hasMissingSkyLightData(chunk)) {
            this.skyLightRetryAtTick.remove(chunkKey);
            return;
        }

        // Throttle re-enabling missing sections: onSectionLoaded already queued enableSection on
        // the async light thread, so wait before re-issuing onSectionLoaded every tick while the
        // light mailbox catches up.
        int retryAt = this.skyLightRetryAtTick.getOrDefault(chunkKey, -1);
        if (retryAt < 0) {
            this.skyLightRetryAtTick.put(chunkKey, (int) Math.min(Integer.MAX_VALUE, this.tickCount + 4L));
            this.pendingSkyLightChunks.add(chunkKey);
            return;
        }
        if (this.tickCount < retryAt) {
            this.pendingSkyLightChunks.add(chunkKey);
            return;
        }

        this.enableMissingSkyLightSections(chunk);
        if (!this.hasMissingSkyLightData(chunk)) {
            this.skyLightRetryAtTick.remove(chunkKey);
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

        ColumnSectionIndex columnIndex = this.columnSections.get(chunk.getPos().toLong());
        if (columnIndex == null || columnIndex.materializedSize() == 0) {
            return false;
        }

        return columnIndex.anyMaterialized(pos -> {
            int sectionY = SectionPos.y(pos);
            LevelChunkSection section = ColumnSections.peek(chunk, sectionY);
            return section != null
                    && !section.hasOnlyAir()
                    && skyLight.getDataLayerData(SectionPos.of(chunk.getPos(), sectionY)) == null;
        });
    }

    private static int sectionIndex(ChunkAccess chunk, int sectionY) {
        if (sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
            return -1;
        }

        return chunk.getSectionIndexFromSectionY(sectionY);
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
