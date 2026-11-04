package com.maxy.section;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nullable;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.network.SectionNetwork;
import com.maxy.section.store.ColumnStore;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionStore;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

public final class SectionRuntime {
    private static final Map<ResourceKey<Level>, SectionRuntime> RUNTIMES = new HashMap<>();
    private static final int VIEW_TICKET_LEVEL = SectionLevel.byStatus(FullSectionStatus.ENTITY_TICKING);
    private static final int MAX_ENTITY_EXTRACTION_CHUNKS_PER_TICK = 8;
    private static final long FORCED_VIEW_UUID_NAMESPACE = 0x4D41585900000000L;
    private static final ThreadLocal<Integer> BLOCK_ENTITY_MATERIALIZE_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Set<Long>> SECTION_MATERIALIZE_GUARD = ThreadLocal.withInitial(HashSet::new);

    private final ServerLevel level;
    private final SectionLightLifecycle lightLifecycle;
    private SectionDistanceManager distanceManager;
    private SectionMap sectionMap;
    private final SectionStore store;
    private final Map<UUID, SectionTrackingView> views;
    private final Map<Long, UUID> forcedViewIds;
    private final Map<Long, Set<UUID>> playerViewsBySection;
    private final Map<Long, Set<UUID>> forcedViewsBySection;
    private final Map<Long, ColumnStore> columns;
    private final Map<Long, Integer> activeCounts;
    private final Map<Long, LinkedHashSet<Long>> activeByChunk;
    private final Map<Long, LinkedHashSet<Long>> blockTickingByChunk;
    private final Set<Long> pendingUnloadPositions;
    private final Set<Long> chunksNeedingReextraction;
    private final Set<Long> chunksNeedingEntityExtraction;
    private final Map<Long, Visibility> pendingVisibilityChanges;
    private final Map<Long, Long> pendingLightSyncs;
    private final ThreadLocal<int[]> randomTickSectionYs = ThreadLocal.withInitial(() -> new int[0]);
    private long tickCount;
    private long sectionTickOrder;
    private long lastTickNanos;
    private long randomTickCalls;
    private long randomTickSections;

    private SectionRuntime(ServerLevel level) {
        this.level = level;
        this.lightLifecycle = new VanillaSectionLightAdapter(level);
        this.distanceManager = new SectionDistanceManager();
        this.sectionMap = new SectionMap();
        this.store = new SectionStore(createStorage(level));
        this.views = new HashMap<>();
        this.forcedViewIds = new HashMap<>();
        this.playerViewsBySection = new HashMap<>();
        this.forcedViewsBySection = new HashMap<>();
        this.columns = new HashMap<>();
        this.activeCounts = new HashMap<>();
        this.activeByChunk = new HashMap<>();
        this.blockTickingByChunk = new HashMap<>();
        this.pendingUnloadPositions = new HashSet<>();
        this.chunksNeedingReextraction = new HashSet<>();
        this.chunksNeedingEntityExtraction = new HashSet<>();
        this.pendingVisibilityChanges = new HashMap<>();
        this.pendingLightSyncs = new HashMap<>();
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

    public static SectionRuntime get(ServerLevel level) {
        return RUNTIMES.get(level.dimension());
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
        RUNTIMES.computeIfAbsent(level.dimension(), key -> new SectionRuntime(level));
    }

    public static void onLevelUnload(ServerLevel level) {
        SectionRuntime runtime = RUNTIMES.remove(level.dimension());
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

    public Set<Long> getLoadedChunkKeys() {
        return Set.copyOf(this.columns.keySet());
    }

    public SectionHolder ensureSection(long pos, FullSectionStatus status) {
        SectionHolder holder = this.sectionMap.ensureSection(pos, status);
        this.distanceManager.addTicket(
                SectionTicketType.ACCESS,
                pos,
                SectionLevel.byStatus(FullSectionStatus.FULL),
                pos);

        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column == null || SECTION_MATERIALIZE_GUARD.get().contains(pos)) {
            return holder;
        }

        if (this.isSectionMaterialized(pos, column)) {
            return holder;
        }

        this.materializeSection(pos);
        return holder;
    }

    public boolean isSectionLoaded(long pos) {
        SectionHolder holder = this.sectionMap.getSection(pos);
        if (holder == null || !holder.getFullStatus().isLoaded()) {
            return false;
        }

        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        return column != null && this.isSectionMaterialized(pos, column);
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
        for (SectionHolder holder : this.sectionMap.getAllSections()) {
            if (holder.getPos() == pos) {
                return true;
            }
        }

        return false;
    }

    public void updateView(ServerPlayer player, long centerSectionPos) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        int serverViewDistance = this.level.getServer().getPlayerList().getViewDistance();
        int horizontalRadius = Mth.clamp(player.requestedViewDistance(), 2, Math.max(2, serverViewDistance));
        this.updateView(player.getUUID(), centerSectionPos, horizontalRadius);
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
        int sectionsCount = this.level.getSectionsCount();
        int verticalRadius = Math.min(Math.max(0, horizontalRadius), maxVerticalRadius(sectionsCount));

        int minSection = this.level.getMinSection();
        int maxSection = this.level.getMaxSection();
        int sectionY = Math.max(minSection, Math.min(maxSection - 1, SectionPosKey.y(centerSectionPos)));
        long clampedCenter = SectionPosKey.asLong(
                SectionPosKey.x(centerSectionPos),
                sectionY,
                SectionPosKey.z(centerSectionPos));

        this.updateView(viewId, SectionTrackingView.of(
                clampedCenter,
                Math.max(0, horizontalRadius),
                verticalRadius));
    }

    public static int maxVerticalRadius(int sectionsCount) {
        return Math.max(0, (sectionsCount - 2) / 2);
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
    }

    private void addPlayerView(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }

        Set<UUID> viewIds = this.playerViewsBySection.computeIfAbsent(pos, ignored -> new HashSet<>());
        if (viewIds.add(viewId) && viewIds.size() == 1) {
            this.addViewTicket(SectionTicketType.PLAYER, pos);
        }
    }

    private void removePlayerView(long pos, UUID viewId) {
        Set<UUID> viewIds = this.playerViewsBySection.get(pos);
        if (viewIds == null || !viewIds.remove(viewId)) {
            return;
        }

        if (viewIds.isEmpty()) {
            this.playerViewsBySection.remove(pos);
            this.removeViewTicket(SectionTicketType.PLAYER, pos);
        }
    }

    private void addForcedView(long pos, UUID viewId) {
        if (!this.isSectionYInRange(pos)) {
            return;
        }

        Set<UUID> viewIds = this.forcedViewsBySection.computeIfAbsent(pos, ignored -> new HashSet<>());
        if (viewIds.add(viewId) && viewIds.size() == 1) {
            this.addViewTicket(SectionTicketType.FORCED, pos);
        }
    }

    private boolean isSectionYInRange(long pos) {
        int sectionY = SectionPosKey.y(pos);
        return sectionY >= this.level.getMinSection() && sectionY < this.level.getMaxSection();
    }

    private void removeForcedView(long pos, UUID viewId) {
        Set<UUID> viewIds = this.forcedViewsBySection.get(pos);
        if (viewIds == null || !viewIds.remove(viewId)) {
            return;
        }

        if (viewIds.isEmpty()) {
            this.forcedViewsBySection.remove(pos);
            this.removeViewTicket(SectionTicketType.FORCED, pos);
        }
    }

    private void addViewTicket(SectionTicketType<UUID> type, long pos) {
        this.distanceManager.addTicket(type, pos, VIEW_TICKET_LEVEL, viewTicketKey(type, pos));
    }

    private void removeViewTicket(SectionTicketType<UUID> type, long pos) {
        this.distanceManager.removeTicket(type, pos, VIEW_TICKET_LEVEL, viewTicketKey(type, pos));
    }

    private static UUID viewTicketKey(SectionTicketType<?> type, long pos) {
        return UUID.nameUUIDFromBytes(
                ("maxy:" + type.name() + ":" + pos).getBytes(StandardCharsets.UTF_8));
    }

    public void tick() {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        long startNanos = System.nanoTime();
        int budgetMs = Config.SECTION_TICK_BUDGET_MS.get();
        long budgetNanos = Math.max(1, budgetMs) * 1_000_000L;

        this.syncForcedViews();

        for (ServerPlayer player : this.level.players()) {
            this.updateView(player, SectionPos.asLong(player.blockPosition()));
        }

        Set<Long> changedTicketLevels = this.distanceManager.runAllUpdates();
        this.ensureSourceHolders();
        this.syncChangedHolderTicketLevels(changedTicketLevels);
        this.reextractPendingChunks(startNanos, budgetNanos);
        this.extractPendingChunkEntities(System.nanoTime(), budgetNanos);
        this.applyHolderStates();
        this.scheduleUnloads();

        this.sectionMap.promote();

        int batchSize = budgetMs;
        int processed;
        do {
            processed = this.sectionMap.processUnloads(batchSize, this::onSectionUnloaded);
        } while (processed > 0
                && this.sectionMap.pendingUnloadCount() > 0
                && System.nanoTime() - startNanos < budgetNanos);

        this.lightLifecycle.tick(budgetMs);
        this.distanceManager.purgeExpiredTickets(this.tickCount);
        this.tickCount++;
        this.flushPendingLightSyncs();
        this.rebuildActiveCaches();
        this.flushPendingVisibilityChanges();
        this.lastTickNanos = System.nanoTime() - startNanos;
    }

    private void ensureSourceHolders() {
        for (Map.Entry<Long, Integer> entry : this.distanceManager.getSourceLevels().entrySet()) {
            long pos = entry.getKey();
            int level = entry.getValue();
            FullSectionStatus status = SectionLevel.fullStatus(level);
            if (status == FullSectionStatus.INACCESSIBLE) {
                continue;
            }

            SectionHolder holder = this.sectionMap.ensureSection(pos, status);
            if (holder.getTicketLevel() != level) {
                holder.setTicketLevel(level);
            }
        }
    }

    private void applyHolderStates() {
        for (SectionHolder holder : this.sectionMap.getAllSections()) {
            long pos = holder.getPos();
            ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
            FullSectionStatus status = holder.getFullStatus();

            if (status.isLoaded()) {
                if (column != null && !this.isSectionMaterialized(pos, column)) {
                    this.materializeSection(pos);
                }
            } else if (column != null && this.isSectionMaterialized(pos, column)) {
                this.dematerializeSection(pos);
            }

            boolean active = column != null && status.isEntityTicking();
            if (active != this.activeCounts.containsKey(pos)) {
                this.queueVisibility(pos, active ? Visibility.TICKING : Visibility.HIDDEN);
            }
        }
    }

    public void queueVisibility(long sectionPos, Visibility visibility) {
        this.pendingVisibilityChanges.put(sectionPos, visibility);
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

    private void scheduleUnloads() {
        for (SectionHolder holder : this.sectionMap.getVisibleSections()) {
            long pos = holder.getPos();
            if (!holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING)
                    && !this.distanceManager.hasTicket(pos, SectionTicketType.ACCESS)
                    && holder.getReferenceCount() == 0) {
                this.sectionMap.scheduleUnload(pos, holder);
                this.pendingUnloadPositions.add(pos);
            }
        }
    }

    private void rebuildActiveCaches() {
        this.activeCounts.clear();
        this.activeByChunk.clear();
        this.blockTickingByChunk.clear();
        for (SectionHolder holder : this.sectionMap.getVisibleSections()) {
            long pos = holder.getPos();
            long chunkKey = SectionPosKey.chunkKey(pos);
            if (!this.columns.containsKey(chunkKey)) {
                continue;
            }

            if (holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING)) {
                this.activeCounts.put(pos, 1);
                this.activeByChunk
                        .computeIfAbsent(chunkKey, ignored -> new LinkedHashSet<>())
                        .add(pos);
            }

            if (holder.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING)) {
                this.blockTickingByChunk
                        .computeIfAbsent(chunkKey, ignored -> new LinkedHashSet<>())
                        .add(pos);
            }
        }
    }

    private void syncChangedHolderTicketLevels(Set<Long> changed) {
        if (changed.isEmpty()) {
            return;
        }

        for (long pos : changed) {
            SectionHolder holder = this.sectionMap.getSection(pos);
            if (holder != null) {
                holder.setTicketLevel(this.distanceManager.getLevel(pos));
            }
        }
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
        this.columns.put(chunkKey, new ColumnStore(chunk));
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
        this.resetChunkSkyLayers(chunk);

        for (SectionHolder holder : this.sectionMap.getVisibleSections()) {
            if (SectionPosKey.chunkKey(holder.getPos()) == chunkKey) {
                this.attachAccess(holder);
            }
        }

        SectionEntityBridge.refreshChunk(this.level, chunkKey, this::isActive);
    }

    public void onChunkUnload(LevelChunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        this.pendingLightSyncs.remove(chunkKey);
        this.saveSectionsForChunk(chunk);
        this.store.flush();
        this.chunksNeedingReextraction.remove(chunkKey);
        this.chunksNeedingEntityExtraction.remove(chunkKey);
        if (((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources sources) {
            sources.onColumnUnloaded();
        }
        this.clearChunkSkyLayers(chunk);

        for (SectionData data : this.store.getByChunk(chunkKey)) {
            long pos = data.getPos();
            data.setAccess(null);
            SectionHolder holder = this.sectionMap.getVisibleSection(pos);
            if (holder == null) {
                holder = this.sectionMap.getUpdatingSection(pos);
            }
            if (holder != null) {
                holder.setFuture(SectionStatus.FULL, null);
            }
            this.store.remove(pos);
        }
        this.columns.remove(chunkKey);
    }

    public void materializeSection(long pos) {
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

        if (materializeBlocks && this.isSectionMaterialized(pos, column)) {
            if (materializeEntities) {
                SectionData data = this.store.get(pos);
                if (data != null) {
                    SectionEntityBridge.restoreSectionEntities(this.level, pos, data, true);
                }
            }
            return;
        }

        LevelChunk chunk = column.getChunk();
        int sectionY = SectionPosKey.y(pos);
        int index = sectionIndex(chunk, sectionY);
        if (index < 0) {
            return;
        }

        LevelChunkSection[] sections = sectionsOf(chunk);
        LevelChunkSection current = sections[index];
        SectionData data = this.store.get(pos);
        if (data == null) {
            data = this.store.load(pos);
        }

        if (materializeBlocks) {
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
            byte[] storedBlockLight = data.hasBlockLight() ? data.getBlockLight() : null;
            byte[] storedSkyLight = data.hasSkyLight() ? data.getSkyLight() : null;
            boolean resetSky = storedSkyLight != null || (section != null && !section.hasOnlyAir());
            this.restoreSectionLight(pos, data);
            if (resetSky) {
                this.resetSkyLayersAtOrBelow(chunk, sectionY, pos, true);
            }

            this.onSkySectionLoaded(chunk, pos);
            if (resetSky) {
                this.rebuildSkyLight(chunk);
                this.queueLightSync(chunk.getPos());
            }

            this.lightLifecycle.onSectionLoaded(pos, chunk, section);
            SectionNetwork.sendSection(this.level, pos, storedBlockLight, storedSkyLight);
        } else if (data != null) {
            data.setStatus(SectionStatus.FULL);
        }

        if (materializeEntities && data != null) {
            SectionEntityBridge.restoreSectionEntities(this.level, pos, data, true);
        }
    }

    @Nullable
    private static LevelChunkSection storedSection(@Nullable SectionData data) {
        if (data == null) {
            return null;
        }

        if (data.getSection() != null) {
            return data.getSection();
        }

        if (data.getAccess() instanceof VanillaSectionAccess vanillaAccess) {
            return vanillaAccess.getSection();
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

        LevelChunkSection[] sections = sectionsOf(chunk);
        LevelChunkSection current = sections[index];
        SectionData data = this.store.get(pos);
        boolean currentHasBlocks = current != null && !current.hasOnlyAir();
        boolean wasMaterialized = data != null && data.getAccess() != null;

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

                data.setStatus(SectionStatus.FULL);
                SectionTicks.capture(this.level, chunk, pos, data);
                this.captureSectionLight(pos, data);
                data.setSection(current);
                data.setAccess(null);
                data.markDirty();
                extractBlockEntities(chunk, pos, data);
            } else if (wasMaterialized) {
                clearSectionData(data);
                data.markDirty();
                if (data.isEmpty()) {
                    this.store.delete(pos);
                }
                discardPendingBlockEntities(chunk, pos);
            } else if (data == null) {
                discardPendingBlockEntities(chunk, pos);
            }
        }

        if (materializeBlocks) {
            if (current != null) {
                this.lightLifecycle.onSectionUnloading(pos, chunk, current);
            }
            sections[index] = createEmptySection();
            this.onSkySectionUnloaded(chunk, pos);
            if (currentHasBlocks) {
                this.resetSkyLayersAtOrBelow(chunk, sectionY, pos, false);
                this.rebuildSkyLight(chunk);
            } else {
                this.resetSkySection(pos, false);
            }
            this.queueLightSync(chunk.getPos());
            this.lightLifecycle.onSectionUnloaded(pos, chunk);
            SectionNetwork.broadcast(this.level, pos, null, List.of());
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

    private void captureSectionLight(long pos, SectionData data) {
        SectionPos sectionPos = SectionPos.of(pos);
        byte[] blockLight = copyLightData(
                this.level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos),
                LightLayer.BLOCK,
                sectionPos);
        if (blockLight != null) {
            data.setBlockLight(blockLight);
        }

        byte[] skyLight = copyLightData(
                this.level.getLightEngine().getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos),
                LightLayer.SKY,
                sectionPos);
        if (skyLight != null) {
            data.setSkyLight(skyLight);
        }
    }

    @Nullable
    private static byte[] copyLightData(@Nullable DataLayer layer, LightLayer lightLayer, SectionPos sectionPos) {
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

    private void restoreSectionLight(long pos, SectionData data) {
        SectionPos sectionPos = SectionPos.of(pos);
        if (data.hasBlockLight()) {
            byte[] blockLight = data.getBlockLight();
            data.clearBlockLight();
            queueLightData(LightLayer.BLOCK, sectionPos, blockLight);
        }

        data.clearSkyLight();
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
        if (!this.columns.containsKey(chunkKey)) {
            return;
        }

        int chunkX = chunk.getPos().x;
        int chunkZ = chunk.getPos().z;
        int sectionCount = chunk.getSectionsCount();
        for (int index = 0; index < sectionCount; index++) {
            int sectionY = chunk.getSectionYFromSectionIndex(index);
            long pos = SectionPos.asLong(chunkX, sectionY, chunkZ);
            if (this.isActive(pos)) {
                this.materializeSection(pos);
            } else {
                this.dematerializeSection(pos);
            }
        }
    }

    public int saveSectionsForChunk(ChunkAccess chunk) {
        long chunkKey = chunk.getPos().toLong();
        int saved = 0;
        for (SectionData data : this.store.getByChunk(chunkKey)) {
            if (data.isDirty() || data.getAccess() != null) {
                if (this.store.save(data.getPos(), true)) {
                    saved++;
                }
            }
        }

        return saved;
    }

    public SectionStats snapshot() {
        return new SectionStats(
                this.columns.size(),
                this.getActiveSectionCount(),
                this.sectionMap.size(),
                this.sectionMap.visibleSize(),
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
                0L,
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
        for (SectionHolder holder : this.sectionMap.getAllSections()) {
            long pos = holder.getPos();
            if (holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING)
                    && this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
                active.add(pos);
            }
        }

        return Set.copyOf(active);
    }

    public int getActiveSectionCount() {
        int count = 0;
        for (SectionHolder holder : this.sectionMap.getAllSections()) {
            long pos = holder.getPos();
            if (holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING)
                    && this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
                count++;
            }
        }

        return count;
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
                if (chunkSection == null) {
                    problems.add("Store entry is outside its column at " + formatPos(pos));
                } else if (this.isActive(pos)) {
                    if (chunkSection != vanillaAccess.getSection()) {
                        problems.add("Active store access is not materialized at " + formatPos(pos));
                    }
                } else if (!this.distanceManager.hasTicket(pos, SectionTicketType.ACCESS)
                        && chunkSection == vanillaAccess.getSection()
                        && !this.chunksNeedingReextraction.contains(chunkKey)) {
                    problems.add("Inactive store access is still materialized at " + formatPos(pos));
                }
            }
        });

        for (SectionHolder holder : this.sectionMap.getVisibleSections()) {
            long pos = holder.getPos();
            if (!holder.isFullStatusAtLeast(FullSectionStatus.ENTITY_TICKING)
                    && !this.pendingUnloadPositions.contains(pos)
                    && !this.distanceManager.hasTicket(pos, SectionTicketType.ACCESS)
                    && holder.getReferenceCount() == 0) {
                problems.add("Visible holder is not active at " + formatPos(pos));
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
        this.forcedViewIds.clear();
        this.playerViewsBySection.clear();
        this.forcedViewsBySection.clear();
        this.lightLifecycle.clear();
        this.activeCounts.clear();
        this.activeByChunk.clear();
        this.blockTickingByChunk.clear();
        this.pendingUnloadPositions.clear();
        this.chunksNeedingReextraction.clear();
        this.chunksNeedingEntityExtraction.clear();
        this.pendingVisibilityChanges.clear();
        this.pendingLightSyncs.clear();
        this.columns.clear();
        this.store.clear();
        this.sectionMap = new SectionMap();
        this.distanceManager = new SectionDistanceManager();
        this.randomTickSectionYs.set(new int[0]);
        this.tickCount = 0L;
        this.sectionTickOrder = 0L;
        this.lastTickNanos = 0L;
        this.randomTickCalls = 0L;
        this.randomTickSections = 0L;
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
    }

    private void onSectionUnloaded(SectionHolder holder) {
        long pos = holder.getPos();
        this.pendingUnloadPositions.remove(pos);
        ColumnStore column = this.columns.get(SectionPosKey.chunkKey(pos));
        if (column == null) {
            this.store.remove(pos);
            return;
        }

        if (this.isSectionMaterialized(pos, column)) {
            this.dematerializeSection(pos);
        }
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

    private void extractBlockEntities(LevelChunk chunk, long sectionPos, SectionData data) {
        List<BlockPos> extracted = new ArrayList<>();
        for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
            BlockPos blockPos = entry.getKey();
            if (SectionPos.asLong(blockPos) != sectionPos) {
                continue;
            }

            BlockEntity blockEntity = entry.getValue();
            if (blockEntity == null || blockEntity.isRemoved()) {
                continue;
            }

            data.putBlockEntity(blockPos.immutable(), blockEntity.saveWithFullMetadata(this.level.registryAccess()));
            extracted.add(blockPos.immutable());
        }

        for (BlockPos blockPos : extracted) {
            chunk.removeBlockEntity(blockPos);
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
        if (data.getBlockEntities().isEmpty()) {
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

            if (chunk.getBlockEntities().containsKey(blockPos)) {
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
            if (chunk.getBlockEntities().containsKey(blockPos)) {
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

        SectionSkyLightSources sources = new SectionSkyLightSources(this, this.level, chunk);
        ((ChunkAccessAccessor) chunk).maxy$setSkyLightSources(sources);
        sources.fillFrom(chunk);
    }

    private void resetChunkSkyLayers(LevelChunk chunk) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        LevelChunkSection[] sections = sectionsOf(chunk);
        for (int index = 0; index < sections.length; index++) {
            int sectionY = chunk.getSectionYFromSectionIndex(index);
            long pos = SectionPos.asLong(chunk.getPos().x, sectionY, chunk.getPos().z);
            this.lightLifecycle.resetSkySection(pos, true);
        }

        this.lightLifecycle.rebuildSkyLight(chunk.getPos());
        this.queueLightSync(chunk.getPos());
    }

    private void clearChunkSkyLayers(LevelChunk chunk) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        LevelChunkSection[] sections = sectionsOf(chunk);
        for (int index = 0; index < sections.length; index++) {
            int sectionY = chunk.getSectionYFromSectionIndex(index);
            long pos = SectionPos.asLong(chunk.getPos().x, sectionY, chunk.getPos().z);
            this.lightLifecycle.resetSkySection(pos, false);
        }
    }

    private void resetSkySection(long pos, boolean keepData) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        this.lightLifecycle.resetSkySection(pos, keepData);
    }

    private void resetSkyLayersAtOrBelow(
            LevelChunk chunk,
            int maxSectionY,
            long requiredPos,
            boolean requiredKeepData) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        LevelChunkSection[] sections = sectionsOf(chunk);
        for (int index = 0; index < sections.length; index++) {
            int sectionY = chunk.getSectionYFromSectionIndex(index);
            if (sectionY > maxSectionY) {
                continue;
            }

            long pos = SectionPos.asLong(chunk.getPos().x, sectionY, chunk.getPos().z);
            boolean keepData;
            if (pos == requiredPos) {
                keepData = requiredKeepData;
            } else if (this.isSectionLoaded(pos)) {
                keepData = true;
            } else {
                continue;
            }

            this.lightLifecycle.resetSkySection(pos, keepData);
        }
    }

    private void rebuildSkyLight(LevelChunk chunk) {
        if (!isBlockMaterializationEnabled()) {
            return;
        }

        this.lightLifecycle.rebuildSkyLight(chunk.getPos());
    }

    private void queueLightSync(ChunkPos chunkPos) {
        if (!isBlockMaterializationEnabled() || !this.level.dimensionType().hasSkyLight()) {
            return;
        }

        long chunkKey = chunkPos.toLong();
        if (!this.columns.containsKey(chunkKey)) {
            return;
        }

        this.pendingLightSyncs.put(chunkKey, this.tickCount);
    }

    private void flushPendingLightSyncs() {
        if (this.pendingLightSyncs.isEmpty()) {
            return;
        }

        List<Long> ready = new ArrayList<>();
        Iterator<Map.Entry<Long, Long>> iterator = this.pendingLightSyncs.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, Long> entry = iterator.next();
            if (this.tickCount - entry.getValue() < 2L) {
                continue;
            }

            iterator.remove();
            ready.add(entry.getKey());
        }

        for (long chunkKey : ready) {
            if (this.columns.containsKey(chunkKey)) {
                SectionNetwork.sendLightUpdate(this.level, new ChunkPos(chunkKey));
            }
        }
    }

    public int getPendingLightSyncCount() {
        return this.pendingLightSyncs.size();
    }

    public boolean isLightSyncPending(long chunkKey) {
        return this.pendingLightSyncs.containsKey(chunkKey);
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

    void markSkyLightColumnDirty(LevelChunk chunk, int localX, int localZ, int sourceY) {
        int checkY = Math.max(this.level.getMinBuildHeight(), sourceY - 1);
        BlockPos pos = new BlockPos(
                chunk.getPos().getMinBlockX() + localX,
                checkY,
                chunk.getPos().getMinBlockZ() + localZ);
        this.level.getLightEngine().checkBlock(pos);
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
            long columnGuardHits,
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
