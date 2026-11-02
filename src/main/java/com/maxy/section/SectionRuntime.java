package com.maxy.section;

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
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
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
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;

public final class SectionRuntime {
    private static final Map<ResourceKey<Level>, SectionRuntime> RUNTIMES = new HashMap<>();
    private static final int ACTIVE_TICKET_LEVEL = SectionLevel.byStatus(FullSectionStatus.ENTITY_TICKING);
    private static final int MAX_ENTITY_EXTRACTION_CHUNKS_PER_TICK = 8;
    private static final long FORCED_VIEW_UUID_NAMESPACE = 0x4D41585900000000L;
    private static final ThreadLocal<Integer> INTERNAL_SECTIONS_ACCESS_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> BLOCK_ENTITY_MATERIALIZE_DEPTH = ThreadLocal.withInitial(() -> 0);

    private final ServerLevel level;
    private SectionDistanceManager distanceManager;
    private SectionMap sectionMap;
    private final SectionStore store;
    private final Map<UUID, SectionTrackingView> views;
    private final Map<Long, UUID> forcedViewIds;
    private final Map<Long, ColumnStore> columns;
    private final Map<Long, Integer> activeCounts;
    private final Map<Long, LinkedHashSet<Long>> activeByChunk;
    private final Set<Long> pendingActiveAdditions;
    private final Set<Long> compatColumns;
    private final Set<Long> pendingUnloadPositions;
    private final Set<Long> chunksNeedingReextraction;
    private final Set<Long> chunksNeedingEntityExtraction;
    private final ThreadLocal<int[]> randomTickSectionYs = ThreadLocal.withInitial(() -> new int[0]);
    private long tickCount;
    private long sectionTickOrder;
    private long lastTickNanos;
    private long randomTickCalls;
    private long randomTickSections;
    private long columnGuardHits;

    private SectionRuntime(ServerLevel level) {
        this.level = level;
        this.distanceManager = new SectionDistanceManager();
        this.sectionMap = new SectionMap();
        this.store = new SectionStore(createStorage(level));
        this.views = new HashMap<>();
        this.forcedViewIds = new HashMap<>();
        this.columns = new HashMap<>();
        this.activeCounts = new HashMap<>();
        this.activeByChunk = new HashMap<>();
        this.pendingActiveAdditions = new LinkedHashSet<>();
        this.compatColumns = new HashSet<>();
        this.pendingUnloadPositions = new HashSet<>();
        this.chunksNeedingReextraction = new HashSet<>();
        this.chunksNeedingEntityExtraction = new HashSet<>();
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

    public static void beginInternalSectionsAccess() {
        INTERNAL_SECTIONS_ACCESS_DEPTH.set(INTERNAL_SECTIONS_ACCESS_DEPTH.get() + 1);
    }

    public static void endInternalSectionsAccess() {
        int depth = INTERNAL_SECTIONS_ACCESS_DEPTH.get() - 1;
        if (depth <= 0) {
            INTERNAL_SECTIONS_ACCESS_DEPTH.remove();
        } else {
            INTERNAL_SECTIONS_ACCESS_DEPTH.set(depth);
        }
    }

    public static boolean isInternalSectionsAccess() {
        return INTERNAL_SECTIONS_ACCESS_DEPTH.get() > 0;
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

    public BlockState getDormantBlockState(LevelChunk chunk, BlockPos pos) {
        LevelChunkSection section = this.getDormantStoredSection(chunk, SectionPos.asLong(pos));
        if (section == null) {
            return Blocks.AIR.defaultBlockState();
        }

        return section.getBlockState(
                SectionPos.sectionRelative(pos.getX()),
                SectionPos.sectionRelative(pos.getY()),
                SectionPos.sectionRelative(pos.getZ()));
    }

    public FluidState getDormantFluidState(LevelChunk chunk, BlockPos pos) {
        LevelChunkSection section = this.getDormantStoredSection(chunk, SectionPos.asLong(pos));
        if (section == null) {
            return Fluids.EMPTY.defaultFluidState();
        }

        return section.getFluidState(
                SectionPos.sectionRelative(pos.getX()),
                SectionPos.sectionRelative(pos.getY()),
                SectionPos.sectionRelative(pos.getZ()));
    }

    @Nullable
    public Holder<Biome> getDormantNoiseBiome(LevelChunk chunk, int x, int y, int z) {
        if (chunk.getLevel() != this.level) {
            return null;
        }

        int minQuartY = QuartPos.fromBlock(chunk.getMinBuildHeight());
        int maxQuartY = minQuartY + QuartPos.fromBlock(chunk.getHeight()) - 1;
        int clampedY = Mth.clamp(y, minQuartY, maxQuartY);
        long sectionPos = SectionPos.asLong(
                chunk.getPos().x,
                QuartPos.toSection(clampedY),
                chunk.getPos().z);
        LevelChunkSection section = this.getDormantStoredSection(chunk, sectionPos);
        if (section == null) {
            return null;
        }

        return section.getNoiseBiome(x & 3, clampedY & 3, z & 3);
    }

    @Nullable
    private LevelChunkSection getDormantStoredSection(LevelChunk chunk, long sectionPos) {
        if (chunk.getLevel() != this.level) {
            return null;
        }

        SectionData data = this.store.get(sectionPos);
        if (data == null) {
            data = this.store.load(sectionPos);
        }

        return data == null ? null : storedSection(data);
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

        newView.difference(oldView, this::addActive, this::removeActive);
        this.views.put(viewId, newView);
    }

    public void removeView(UUID viewId) {
        SectionTrackingView view = this.views.remove(viewId);
        if (view == null) {
            return;
        }

        view.difference(null, this::removeActive, pos -> {
        });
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

        this.distanceManager.runAllUpdates();
        this.retryPendingActiveAdditions();
        this.reextractPendingChunks(startNanos, budgetNanos);
        this.extractPendingChunkEntities(startNanos, budgetNanos);

        for (Map.Entry<Long, Integer> entry : this.activeCounts.entrySet()) {
            long pos = entry.getKey();
            int ticketLevel = this.distanceManager.getLevel(pos);
            SectionHolder holder = this.sectionMap.getUpdatingSection(pos);
            if (holder == null) {
                holder = this.sectionMap.getVisibleSection(pos);
            }
            if (holder == null) {
                holder = new SectionHolder(pos, ticketLevel);
            }

            holder.setTicketLevel(ticketLevel);
            this.sectionMap.putUpdatingSection(pos, holder);
            this.attachAccess(holder);
        }

        for (SectionHolder holder : this.sectionMap.getVisibleSections()) {
            long pos = holder.getPos();
            if (!this.activeCounts.containsKey(pos)) {
                this.sectionMap.scheduleUnload(pos, holder);
                this.pendingUnloadPositions.add(pos);
            }
        }

        this.sectionMap.promote();

        int batchSize = budgetMs;
        int processed;
        do {
            processed = this.sectionMap.processUnloads(batchSize, this::onSectionUnloaded);
        } while (processed > 0
                && this.sectionMap.pendingUnloadCount() > 0
                && System.nanoTime() - startNanos < budgetNanos);

        this.tickCount++;
        this.lastTickNanos = System.nanoTime() - startNanos;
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
            this.updateView(viewId, this.createForcedView(chunkKey));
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

        for (SectionHolder holder : this.sectionMap.getVisibleSections()) {
            if (SectionPosKey.chunkKey(holder.getPos()) == chunkKey) {
                this.attachAccess(holder);
            }
        }

        SectionEntityBridge.refreshChunk(this.level, chunkKey, this::isActive);
    }

    public void onChunkUnload(LevelChunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        this.saveSectionsForChunk(chunk);
        this.store.flush();
        this.compatColumns.remove(chunkKey);
        this.chunksNeedingReextraction.remove(chunkKey);
        this.chunksNeedingEntityExtraction.remove(chunkKey);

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

    public boolean isCompatColumn(long chunkKey) {
        return this.compatColumns.contains(chunkKey);
    }

    public void enterCompatMode(LevelChunk chunk) {
        if (!Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            return;
        }

        long chunkKey = chunk.getPos().toLong();
        if (!this.columns.containsKey(chunkKey) || !this.compatColumns.add(chunkKey)) {
            return;
        }

        int chunkX = chunk.getPos().x;
        int chunkZ = chunk.getPos().z;
        int sectionCount = chunk.getSectionsCount();
        DormantSectionHolder holder = (DormantSectionHolder) chunk;
        for (int index = 0; index < sectionCount; index++) {
            int sectionY = chunk.getSectionYFromSectionIndex(index);
            this.materializeSection(SectionPos.asLong(chunkX, sectionY, chunkZ));
            holder.maxy$setDormantSection(index, false);
        }
    }

    public boolean exitCompatMode(long chunkKey) {
        return this.compatColumns.remove(chunkKey);
    }

    public boolean exitCompatMode(LevelChunk chunk) {
        if (chunk == null || chunk.getLevel() != this.level) {
            return false;
        }

        long chunkKey = chunk.getPos().toLong();
        if (!this.exitCompatMode(chunkKey)) {
            return false;
        }

        if (isBlockMaterializationEnabled() || isEntityMaterializationEnabled()) {
            int chunkX = chunk.getPos().x;
            int chunkZ = chunk.getPos().z;
            int sectionCount = chunk.getSectionsCount();
            for (int index = 0; index < sectionCount; index++) {
                int sectionY = chunk.getSectionYFromSectionIndex(index);
                long pos = SectionPos.asLong(chunkX, sectionY, chunkZ);
                if (!this.isActive(pos)) {
                    this.dematerializeSection(pos);
                }
            }
        }

        return true;
    }

    public void materializeSection(long pos) {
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

            ((DormantSectionHolder) chunk).maxy$setDormantSection(index, false);

            if (data == null) {
                data = new SectionData(pos, SectionStatus.FULL, new VanillaSectionAccess(pos, section));
                this.store.put(data);
            } else {
                data.setStatus(SectionStatus.FULL);
                data.setAccess(new VanillaSectionAccess(pos, section));
            }

            restoreBlockEntities(chunk, pos, section, data, true);
            SectionTicks.restore(this.level, chunk, pos, data, () -> ++this.sectionTickOrder);
            this.restoreSectionLight(pos, data);
            this.level.getLightEngine().updateSectionStatus(SectionPos.of(pos), section.hasOnlyAir());
            SectionNetwork.sendSection(this.level, pos);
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
        if (this.compatColumns.contains(SectionPosKey.chunkKey(pos))) {
            return;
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
            sections[index] = createEmptySection();
            ((DormantSectionHolder) chunk).maxy$setDormantSection(index, true);
            this.level.getLightEngine().updateSectionStatus(SectionPos.of(pos), true);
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

        if (data.hasSkyLight()) {
            byte[] skyLight = data.getSkyLight();
            data.clearSkyLight();
            queueLightData(LightLayer.SKY, sectionPos, skyLight);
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
        if (!this.columns.containsKey(chunkKey) || this.compatColumns.contains(chunkKey)) {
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
                this.compatColumns.size(),
                this.activeCounts.size(),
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
            if (size == capacity) {
                columnsAtCapacity++;
            }
        }

        return new LoadProof(
                sectionsCount,
                maxActiveSectionsPerColumn,
                columnsAtCapacity,
                this.columnGuardHits,
                this.compatColumns.size(),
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
        return this.activeCounts.containsKey(sectionPos);
    }

    public boolean isColumnActive(long chunkKey) {
        return this.activeByChunk.containsKey(chunkKey);
    }

    public Set<Long> getActiveSections() {
        return Set.copyOf(this.activeCounts.keySet());
    }

    public int getActiveSectionCount() {
        return this.activeCounts.size();
    }

    public LevelChunkSection[] getSectionsForRandomTick(LevelChunk chunk) {
        this.randomTickSectionYs.set(new int[0]);
        this.randomTickCalls++;
        Set<Long> active = this.activeByChunk.get(chunk.getPos().toLong());
        if (active == null || active.isEmpty()) {
            return new LevelChunkSection[0];
        }

        List<Long> positions = new ArrayList<>(active);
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
        Set<Long> ticketSources = this.distanceManager.getSourceLevels().keySet();

        for (Map.Entry<Long, Integer> entry : this.activeCounts.entrySet()) {
            long pos = entry.getKey();
            int count = entry.getValue();
            if (count <= 0) {
                problems.add("Non-positive active count " + count + " at " + formatPos(pos));
            }
            if (!ticketSources.contains(pos) && this.distanceManager.getLevel(pos) == SectionLevel.MAX_LEVEL) {
                problems.add("Active section has no ticket at " + formatPos(pos));
            }
        }

        int sectionsCount = this.level.getSectionsCount();
        for (Map.Entry<Long, LinkedHashSet<Long>> entry : this.activeByChunk.entrySet()) {
            int active = entry.getValue().size();
            if (active >= sectionsCount) {
                long chunkKey = entry.getKey();
                problems.add("Column (" + ChunkPos.getX(chunkKey) + ", " + ChunkPos.getZ(chunkKey)
                        + ") has " + active + " active sections >= sectionsCount " + sectionsCount);
            }
        }

        this.store.forEach((pos, data) -> {
            long chunkKey = SectionPosKey.chunkKey(pos);
            ColumnStore column = this.columns.get(chunkKey);
            if (column == null) {
                problems.add("Store entry has no loaded column at " + formatPos(pos));
                return;
            }

            if (this.compatColumns.contains(chunkKey)) {
                return;
            }

            if (data.getAccess() instanceof VanillaSectionAccess vanillaAccess) {
                LevelChunkSection chunkSection = column.getSection(SectionPosKey.y(pos));
                if (chunkSection == null) {
                    problems.add("Store entry is outside its column at " + formatPos(pos));
                } else if (this.activeCounts.containsKey(pos)) {
                    if (chunkSection != vanillaAccess.getSection()) {
                        problems.add("Active store access is not materialized at " + formatPos(pos));
                    }
                } else if (chunkSection == vanillaAccess.getSection()
                        && !this.chunksNeedingReextraction.contains(chunkKey)) {
                    problems.add("Inactive store access is still materialized at " + formatPos(pos));
                }
            }
        });

        for (SectionHolder holder : this.sectionMap.getVisibleSections()) {
            long pos = holder.getPos();
            if (!this.activeCounts.containsKey(pos) && !this.pendingUnloadPositions.contains(pos)) {
                problems.add("Visible holder is not active at " + formatPos(pos));
            }
        }

        return List.copyOf(problems);
    }

    public void close() {
        for (SectionTrackingView view : List.copyOf(this.views.values())) {
            view.difference(null, this::removeActive, pos -> {
            });
        }

        for (Long pos : List.copyOf(this.distanceManager.getSourceLevels().keySet())) {
            this.distanceManager.removeTicket(pos);
        }

        for (Long pos : List.copyOf(this.activeCounts.keySet())) {
            SectionEntityBridge.updateVisibility(this.level, pos, Visibility.HIDDEN);
        }

        for (ColumnStore column : List.copyOf(this.columns.values())) {
            this.saveSectionsForChunk(column.getChunk());
        }
        this.store.saveDirty();
        this.store.flush();

        this.views.clear();
        this.forcedViewIds.clear();
        this.activeCounts.clear();
        this.activeByChunk.clear();
        this.pendingActiveAdditions.clear();
        this.compatColumns.clear();
        this.pendingUnloadPositions.clear();
        this.chunksNeedingReextraction.clear();
        this.chunksNeedingEntityExtraction.clear();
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
        this.columnGuardHits = 0L;
    }

    private void retryPendingActiveAdditions() {
        if (this.pendingActiveAdditions.isEmpty()) {
            return;
        }

        int capacity = Math.max(0, this.level.getSectionsCount() - 1);
        for (Long pending : List.copyOf(this.pendingActiveAdditions)) {
            long pos = pending;
            if (!this.isNeededByAnyView(pos)) {
                this.pendingActiveAdditions.remove(pos);
                continue;
            }

            Set<Long> columnSections = this.activeByChunk.get(SectionPosKey.chunkKey(pos));
            int active = columnSections == null ? 0 : columnSections.size();
            if (active >= capacity) {
                continue;
            }

            this.addActive(pos);
        }
    }

    private boolean isNeededByAnyView(long pos) {
        for (SectionTrackingView view : this.views.values()) {
            if (view.contains(pos)) {
                return true;
            }
        }

        return false;
    }

    private void addActive(long pos) {
        int sectionY = SectionPosKey.y(pos);
        if (sectionY < this.level.getMinSection() || sectionY >= this.level.getMaxSection()) {
            return;
        }

        long chunkKey = SectionPosKey.chunkKey(pos);
        LinkedHashSet<Long> columnSections = this.activeByChunk.get(chunkKey);
        if (columnSections != null
                && !columnSections.contains(pos)
                && columnSections.size() >= this.level.getSectionsCount() - 1) {
            this.columnGuardHits++;
            this.pendingActiveAdditions.add(pos);
            return;
        }

        this.pendingActiveAdditions.remove(pos);
        this.activeCounts.merge(pos, 1, Integer::sum);
        this.activeByChunk.computeIfAbsent(chunkKey, key -> new LinkedHashSet<>()).add(pos);
        this.pendingUnloadPositions.remove(pos);
        this.distanceManager.addTicket(pos, ACTIVE_TICKET_LEVEL);

        if (this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
            this.materializeSection(pos);
            SectionEntityBridge.updateVisibility(this.level, pos, Visibility.TICKING);
        }
    }

    private void removeActive(long pos) {
        Integer count = this.activeCounts.get(pos);
        if (count == null) {
            return;
        }

        if (count <= 1) {
            this.activeCounts.remove(pos);
            long chunkKey = SectionPosKey.chunkKey(pos);
            Set<Long> chunkSections = this.activeByChunk.get(chunkKey);
            if (chunkSections != null) {
                chunkSections.remove(pos);
                if (chunkSections.isEmpty()) {
                    this.activeByChunk.remove(chunkKey);
                }
            }
            this.distanceManager.removeTicket(pos);
            this.dematerializeSection(pos);
            this.sectionMap.markToDrop(pos);
            SectionEntityBridge.updateVisibility(this.level, pos, Visibility.HIDDEN);
        } else {
            this.activeCounts.put(pos, count - 1);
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
        if (!this.columns.containsKey(SectionPosKey.chunkKey(pos))) {
            this.store.remove(pos);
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
            if (!this.columns.containsKey(chunkKey) || this.compatColumns.contains(chunkKey)) {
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
            int compatColumns,
            int activeColumns) {
    }

    public record SectionStats(
            int columns,
            int compatColumns,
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
