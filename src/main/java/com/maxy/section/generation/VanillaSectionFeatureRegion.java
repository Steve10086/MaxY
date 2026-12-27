package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.FluidState;

/**
 * Section-target {@link WorldGenRegion} for vanilla feature and structure placement.
 *
 * <p>The region accepts writes for the target section and routes every other write to an explicit
 * deferred-write ledger keyed by the owning section. On commit those writes are published to
 * {@link VanillaSectionDeferredWriteBus} for the owning section's own {@code FEATURES} stage; on
 * rollback they are discarded and any writes already drained from the bus are republished. Writes
 * that fall outside the configured feature write radius are rejected and counted. Cross-section
 * feature writes are therefore never silently discarded: they are either applied to the target
 * section or delivered to the owning section's stage.</p>
 *
 * <p>Reads of the target section come from the in-progress target section; other reads prefer the
 * overlay of routed writes, then a read-only final-state source for already-loaded columns. This
 * region is strict: a read outside the target section that cannot be satisfied by actual final
 * state throws
 * {@link VanillaSectionFeatureDependencyException}. Base-noise columns are never consulted for
 * feature reads, and placement snapshots are rolled back when a dependency disappears after
 * placement starts.</p>
 */
public final class VanillaSectionFeatureRegion extends WorldGenRegion {
    public static final int FEATURE_VERTICAL_WRITE_RADIUS = 1;
    public static final int FEATURE_HORIZONTAL_WRITE_RADIUS = 1;

    private final VanillaSectionGenerationSession session;
    private final VanillaSectionColumnReader reader;
    private final VanillaSectionFinalStateSource finalStateSource;
    private final VanillaSectionDeferredWriteBus deferredWriteBus;
    private final ChunkPos targetPos;
    private final int targetSectionY;
    private final int targetMinY;
    private final int targetMaxY;
    private final int featureVerticalRadius;
    private final int featureHorizontalRadius;
    private final Long2ObjectOpenHashMap<BlockState> overlay = new Long2ObjectOpenHashMap<>();
    private final List<net.minecraft.nbt.CompoundTag> capturedEntities = new java.util.ArrayList<>();
    private int capturedEntitiesAtPlacement;
    private final Long2ObjectLinkedOpenHashMap<BlockState> deferredStates =
            new Long2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectMap<Integer> deferredBySection = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<VanillaSectionFeatureChunkView> neighbourViews =
            new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<RoutedSection> sectionViews = new Long2ObjectOpenHashMap<>();
    private final List<VanillaSectionDeferredWriteBus.DeferredWrite> drainedDeferredWrites =
            new ArrayList<>();
    private final LongSet touchedBlockEntityPositions = new LongOpenHashSet();
    // Block entities of writes routed to other sections, so features can configure them (spawner
    // mob, loot table) through getBlockEntity; published with the write as NBT.
    private final Long2ObjectOpenHashMap<BlockEntity> deferredBlockEntities = new Long2ObjectOpenHashMap<>();
    private WriteProvenance provenance = new WriteProvenance();
    private final Long2ObjectOpenHashMap<BlockEntity> originalBlockEntities =
            new Long2ObjectOpenHashMap<>();

    private int targetWrites;
    private int deferredWrites;
    private int drainedWrites;
    private int rejectedWrites;
    private int duplicateWrites;
    private int finalStateReads;
    @Nullable
    private PlacementSnapshot placementSnapshot;

    public VanillaSectionFeatureRegion(
            VanillaSectionGenerationSession session,
            int featureVerticalRadius,
            int featureHorizontalRadius) {
        this(
                session,
                featureVerticalRadius,
                featureHorizontalRadius,
                session.finalStateSource(),
                session.deferredWriteBus());
    }

    public VanillaSectionFeatureRegion(
            VanillaSectionGenerationSession session,
            int featureVerticalRadius,
            int featureHorizontalRadius,
            VanillaSectionFinalStateSource finalStateSource) {
        this(
                session,
                featureVerticalRadius,
                featureHorizontalRadius,
                finalStateSource,
                session.deferredWriteBus());
    }

    public VanillaSectionFeatureRegion(
            VanillaSectionGenerationSession session,
            int featureVerticalRadius,
            int featureHorizontalRadius,
            VanillaSectionFinalStateSource finalStateSource,
            VanillaSectionDeferredWriteBus deferredWriteBus) {
        super(
                session.level(),
                cache(session),
                ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES),
                session.chunk());
        this.session = session;
        this.reader = session.reader();
        this.finalStateSource = Objects.requireNonNull(finalStateSource, "finalStateSource");
        this.deferredWriteBus = Objects.requireNonNull(deferredWriteBus, "deferredWriteBus");
        this.targetPos = session.chunk().getPos();
        this.targetSectionY = session.sectionY();
        this.targetMinY = SectionPos.sectionToBlockCoord(this.targetSectionY);
        this.targetMaxY = this.targetMinY + 16;
        this.featureVerticalRadius = featureVerticalRadius;
        this.featureHorizontalRadius = featureHorizontalRadius;
        session.targetChunk().setSectionViewFactory(this::sectionFor);
    }

    private static StaticCache2D<GenerationChunkHolder> cache(VanillaSectionGenerationSession session) {
        ChunkPos pos = session.chunk().getPos();
        return StaticCache2D.create(
                pos.x,
                pos.z,
                1,
                (x, z) -> new VanillaSectionGenerationChunkHolder(new ChunkPos(x, z), session.chunk()));
    }

    public int targetWrites() {
        return this.targetWrites;
    }

    public int deferredWrites() {
        return this.deferredWrites;
    }

    public int drainedWrites() {
        return this.drainedWrites;
    }

    public int rejectedWrites() {
        return this.rejectedWrites;
    }

    public int duplicateWrites() {
        return this.duplicateWrites;
    }

    public int finalStateReads() {
        return this.finalStateReads;
    }

    public Map<Long, Integer> deferredWritesBySection() {
        return Collections.unmodifiableMap(this.deferredBySection);
    }

    /**
     * Blocks this FEATURES run has written, per block column: vanilla updates the chunk's
     * heightmaps as features place, so a later feature's heightmap position sees the trees placed
     * before it (and a tree is not planted again inside an existing one). The column metadata's
     * heightmaps are the NOISE-stage ones; {@link #getHeight} raises them by these writes.
     */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<java.util.List<ColumnWrite>> liveWrites =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    private record ColumnWrite(int y, BlockState state) {
    }

    private void recordLiveWrite(BlockPos pos, BlockState state) {
        if (!state.isAir()) {
            this.liveWrites.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(pos.getX(), pos.getZ()),
                    ignored -> new java.util.ArrayList<>()).add(new ColumnWrite(pos.getY(), state));
        }
    }

    /** The worldgen heightmaps ({@code *_WG}) stay as they were: vanilla stops updating them before features. */
    private int liveHeight(Heightmap.Types type, int x, int z, int height) {
        if (!type.keepAfterWorldgen()) {
            return height;
        }
        java.util.List<ColumnWrite> writes = this.liveWrites.get(net.minecraft.world.level.ChunkPos.asLong(x, z));
        if (writes == null) {
            return height;
        }
        Integer band = HeightBand.current();
        for (ColumnWrite write : writes) {
            if (write.y() + 1 > height && (band == null || write.y() < band) && type.isOpaque().test(write.state())) {
                height = write.y() + 1;
            }
        }
        return height;
    }

    /**
     * A planned candidate's position now. The column plan took its height from the heightmap before anything was placed
     * (then {@code surfaceY}); vanilla asks when the candidate runs, so a second tree on a column finds the first one's
     * top under it, not the ground.
     */
    public BlockPos onLiveSurface(Heightmap.Types type, int surfaceY, BlockPos planned) {
        int top = this.liveHeight(type, planned.getX(), planned.getZ(), surfaceY);
        return top == surfaceY ? planned : planned.above(top - surfaceY);
    }

    public void beginPlacement() {
        if (this.placementSnapshot != null) {
            throw new IllegalStateException("Feature placement snapshot is already active");
        }
        this.liveWrites.clear();
        this.touchedBlockEntityPositions.clear();
        this.originalBlockEntities.clear();
        this.provenance = new WriteProvenance();
        this.capturedEntitiesAtPlacement = this.capturedEntities.size();
        this.placementSnapshot = PlacementSnapshot.capture(this);
        // Writes routed in from neighbouring sections are applied after this section's own
        // features (applyRoutedWrites), never before: they must not change what its features read.
    }

    /** Own-write mask and routed-in sources of this FEATURES run. */
    public WriteProvenance provenance() {
        return this.provenance;
    }

    /**
     * Applies the writes neighbouring sections routed into this section, after its own features.
     * Own writes win; between neighbours the fixed source priority decides (see
     * {@link WriteProvenance}), so the result does not depend on arrival order.
     */
    public void applyRoutedWrites() {
        SectionPos target = SectionPos.of(this.targetPos, this.targetSectionY);
        List<VanillaSectionDeferredWriteBus.DeferredWrite> drained = this.deferredWriteBus.drain(target);
        for (VanillaSectionDeferredWriteBus.DeferredWrite write : drained) {
            if (!this.provenance.accept(write.pos(), WriteProvenance.sourceCode(write.source(), target.asLong()))) {
                continue;
            }
            BlockState replaced = this.session.targetChunk().setBlockState(write.pos(), write.state(), false);
            this.applyBlockEntityAndPostProcessing(write.pos(), replaced, write.state());
            if (write.blockEntity() != null && write.state().hasBlockEntity()) {
                BlockEntity loaded = BlockEntity.loadStatic(
                        write.pos(), write.state(), write.blockEntity(), this.registryAccess());
                if (loaded != null) {
                    this.session.targetChunk().setBlockEntity(loaded);
                }
            }
            this.drainedWrites++;
        }
    }

    public void commitPlacement() {
        this.publishDeferredWrites();
        if (!this.capturedEntities.isEmpty() && this.getLevel() != null) {
            net.minecraft.server.level.ServerLevel level = this.getLevel();
            level.addWorldGenChunkEntities(
                    net.minecraft.world.entity.EntityType.loadEntitiesRecursive(List.copyOf(this.capturedEntities), level));
            this.capturedEntities.clear();
        }
        this.placementSnapshot = null;
        this.drainedDeferredWrites.clear();
        this.touchedBlockEntityPositions.clear();
        this.originalBlockEntities.clear();
    }

    public void rollbackPlacement() {
        PlacementSnapshot snapshot = this.placementSnapshot;
        if (snapshot == null) {
            return;
        }
        snapshot.restore(this);
        this.liveWrites.clear();
        this.capturedEntities.subList(this.capturedEntitiesAtPlacement, this.capturedEntities.size()).clear();
        this.placementSnapshot = null;
        this.republishDrainedWrites();
        this.drainedDeferredWrites.clear();
        this.touchedBlockEntityPositions.clear();
        this.originalBlockEntities.clear();
    }

    private void drainDeferredWrites() {
        List<VanillaSectionDeferredWriteBus.DeferredWrite> drained =
                this.deferredWriteBus.drain(SectionPos.of(this.targetPos, this.targetSectionY));
        if (drained.isEmpty()) {
            return;
        }

        this.drainedDeferredWrites.addAll(drained);
        for (VanillaSectionDeferredWriteBus.DeferredWrite write : drained) {
            this.setBlock(write.pos(), write.state(), 2, 512);
            if (write.blockEntity() != null && write.state().hasBlockEntity()) {
                BlockEntity loaded = BlockEntity.loadStatic(
                        write.pos(), write.state(), write.blockEntity(), this.registryAccess());
                if (loaded != null) {
                    this.session.targetChunk().setBlockEntity(loaded);
                }
            }
        }
        this.drainedWrites += drained.size();
    }

    /** Worker-prepared per-section write groups for zero-grouping server-thread commit. */
    @Nullable
    private it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<VanillaSectionDeferredWriteBus.SectionWriteBatch>
            preparedDeferredGroups;

    /**
     * Worker thread: pre-groups deferred cross-section writes by target section so the server
     * thread's {@link #commitPlacement()} avoids per-block coordinate decoding and map lookups.
     */
    public void prepareCommitOnWorker() {
        if (this.deferredStates.isEmpty()) {
            this.preparedDeferredGroups = null;
            return;
        }
        it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<VanillaSectionDeferredWriteBus.SectionWriteBatch>
                groups = new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<>(8);
        boolean hasBlockEntities = !this.deferredBlockEntities.isEmpty();
        for (Long2ObjectMap.Entry<BlockState> entry : this.deferredStates.long2ObjectEntrySet()) {
            long posKey = entry.getLongKey();
            long sectionKey = SectionPos.asLong(
                    SectionPos.blockToSectionCoord(BlockPos.getX(posKey)),
                    SectionPos.blockToSectionCoord(BlockPos.getY(posKey)),
                    SectionPos.blockToSectionCoord(BlockPos.getZ(posKey)));
            VanillaSectionDeferredWriteBus.SectionWriteBatch batch = groups.get(sectionKey);
            if (batch == null) {
                batch = new VanillaSectionDeferredWriteBus.SectionWriteBatch(16);
                groups.put(sectionKey, batch);
            }
            net.minecraft.nbt.CompoundTag blockEntityTag = null;
            if (hasBlockEntities) {
                BlockEntity blockEntity = this.deferredBlockEntities.get(posKey);
                if (blockEntity != null) {
                    blockEntityTag = blockEntity.saveWithFullMetadata(this.registryAccess());
                }
            }
            batch.add(posKey, entry.getValue(), blockEntityTag);
        }
        this.preparedDeferredGroups = groups;
    }

    private void publishDeferredWrites() {
        if (this.deferredStates.isEmpty()) {
            return;
        }
        long sourceSection = SectionPos.asLong(this.targetPos.x, this.targetSectionY, this.targetPos.z);
        it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<VanillaSectionDeferredWriteBus.SectionWriteBatch>
                groups = this.preparedDeferredGroups;
        this.preparedDeferredGroups = null;
        if (groups != null) {
            this.deferredWriteBus.publishBatchGrouped(groups, sourceSection);
            return;
        }
        if (this.deferredBlockEntities.isEmpty()) {
            this.deferredWriteBus.publishBatch(this.deferredStates, null, sourceSection);
        } else {
            this.deferredWriteBus.publishBatch(
                    this.deferredStates,
                    posKey -> {
                        BlockEntity blockEntity = this.deferredBlockEntities.get(posKey);
                        return blockEntity == null ? null : blockEntity.saveWithFullMetadata(this.registryAccess());
                    },
                    sourceSection);
        }
    }

    private void republishDrainedWrites() {
        for (VanillaSectionDeferredWriteBus.DeferredWrite write : this.drainedDeferredWrites) {
            this.deferredWriteBus.publish(
                    SectionPos.of(write.pos()), write.pos(), write.state(), write.blockEntity(), write.source());
        }
    }

    public BoundingBox targetSectionBox() {
        return new BoundingBox(
                this.targetPos.getMinBlockX(),
                this.reader.worldMinY(),
                this.targetPos.getMinBlockZ(),
                this.targetPos.getMaxBlockX(),
                this.reader.worldMaxY() - 1,
                this.targetPos.getMaxBlockZ());
    }

    @Override
    public ChunkAccess getChunk(int chunkX, int chunkZ) {
        return this.chunkAt(chunkX, chunkZ);
    }

    @Override
    @Nullable
    public ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus chunkStatus, boolean requireChunk) {
        if (!this.hasChunk(chunkX, chunkZ)) {
            return null;
        }
        return this.chunkAt(chunkX, chunkZ);
    }

    @Override
    public boolean hasChunk(int chunkX, int chunkZ) {
        return Math.abs(chunkX - this.targetPos.x) <= this.featureHorizontalRadius
                && Math.abs(chunkZ - this.targetPos.z) <= this.featureHorizontalRadius;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return this.blockAt(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return this.blockAt(pos.getX(), pos.getY(), pos.getZ()).getFluidState();
    }

    @Override
    public boolean ensureCanWrite(BlockPos pos) {
        // Horizontally vanilla's 3x3 chunk write limit. Vertically any section of the build range:
        // features taller than one section (giant trees, End spikes) write through the deferred
        // bus to the owning section, as a pending write or a late write if it is already generated.
        // Reads keep the one-section radius of the FEATURES dependency pyramid.
        int chunkX = SectionPos.blockToSectionCoord(pos.getX());
        int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
        return Math.abs(chunkX - this.targetPos.x) <= this.featureHorizontalRadius
                && Math.abs(chunkZ - this.targetPos.z) <= this.featureHorizontalRadius
                && pos.getY() >= this.reader.worldMinY()
                && pos.getY() < this.reader.worldMaxY();
    }

    /**
     * Entities from features and structure templates (End crystals, item frames, ...), saved like
     * vanilla's {@code ProtoChunk.addEntity} (placement may run on a worker thread) and added to
     * the level when the placement commits on the server thread, like {@code postLoadProtoChunk}.
     */
    @Override
    public boolean addFreshEntity(net.minecraft.world.entity.Entity entity) {
        if (entity instanceof net.minecraft.world.entity.Mob mob && mob.isSpawnCancelled()) {
            return false;
        }
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        if (entity.save(tag)) {
            this.capturedEntities.add(tag);
        }
        return true;
    }

    @Override
    public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
        int chunkX = SectionPos.blockToSectionCoord(pos.getX());
        int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
        int sectionY = SectionPos.blockToSectionCoord(pos.getY());
        long posKey = pos.asLong();

        if (chunkX == this.targetPos.x && chunkZ == this.targetPos.z && sectionY == this.targetSectionY) {
            // The target section holds this pass's writes: a repeat of its own last write is one
            // whose position it owns and whose state is already there.
            BlockState current = this.session.targetSection().getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
            if (current == state && this.provenance.isOwn(pos)) {
                this.duplicateWrites++;
                return true;
            }

            this.recordLiveWrite(pos, state);
            this.targetWrites++;
            this.provenance.markOwn(pos);
            if (current.hasBlockEntity() || state.hasBlockEntity()) {
                this.captureOriginalBlockEntity(pos, posKey);
            }
            BlockState replaced = this.session.targetChunk().setBlockState(pos, state, false);
            this.applyBlockEntityAndPostProcessing(pos, replaced, state);
            return true;
        }

        if (this.ensureCanWrite(pos)) {
            BlockState previous = this.deferredStates.get(posKey);
            if (previous == state) {
                this.duplicateWrites++;
                return true;
            }

            this.deferredStates.put(posKey, state);
            this.recordLiveWrite(pos, state);
            this.overlay.put(posKey, state);
            this.deferredWrites++;
            BlockEntity deferredBlockEntity = state.getBlock() instanceof EntityBlock entityBlock
                    ? entityBlock.newBlockEntity(pos.immutable(), state)
                    : null;
            if (deferredBlockEntity != null) {
                this.deferredBlockEntities.put(posKey, deferredBlockEntity);
            } else {
                this.deferredBlockEntities.remove(posKey);
            }
            long sectionKey = SectionPos.asLong(chunkX, sectionY, chunkZ);
            Integer current = this.deferredBySection.get(sectionKey);
            this.deferredBySection.put(
                    Long.valueOf(sectionKey),
                    Integer.valueOf(current == null ? 1 : current + 1));
            return true;
        }

        this.rejectedWrites++;
        return false;
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        return this.liveHeight(type, x, z, this.reader.height(type, x, z));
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

    @Nullable
    LevelChunkSection peekBiomeSection(int sectionX, int sectionY, int sectionZ) {
        if (sectionX == this.targetPos.x && sectionZ == this.targetPos.z && sectionY == this.targetSectionY) {
            return this.session.targetBiomesFilled() ? this.session.targetSection() : null;
        }
        if (this.finalStateSource.providesSections()
                && Math.abs(sectionX - this.targetPos.x) <= 1
                && Math.abs(sectionZ - this.targetPos.z) <= 1
                && Math.abs(sectionY - this.targetSectionY) <= 1) {
            long key = SectionPos.asLong(sectionX, sectionY, sectionZ);
            LevelChunkSection section = this.neighbourSections.get(key);
            if (section == null && !this.neighbourSections.containsKey(key)) {
                section = this.finalStateSource.section(SectionPos.of(key));
                this.neighbourSections.put(key, section);
            }
            return section;
        }
        return null;
    }

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
        // Inside the 3x3x3 window the target section and CARVERS snapshots hold these biomes
        // already (filled from the same source at NOISE): reading them spares sampling the climate
        // for every biome check.
        LevelChunkSection section = this.peekBiomeSection(quartX >> 2, quartY >> 2, quartZ >> 2);
        if (section != null) {
            return section.getNoiseBiome(quartX & 3, quartY & 3, quartZ & 3);
        }
        return this.session.biomeAtQuart(quartX, quartY, quartZ);
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(int quartX, int quartY, int quartZ) {
        return this.getNoiseBiome(quartX, quartY, quartZ);
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        if (this.isTargetBlock(pos)) {
            return this.session.targetChunk().getBlockEntity(pos);
        }
        return this.deferredBlockEntities.get(pos.asLong());
    }

    // Neighbour CARVERS snapshots fetched once per section: per-block lookups took the window's
    // monitor for every read, which serialized feature placement across worker threads.
    private final Long2ObjectOpenHashMap<LevelChunkSection> neighbourSections = new Long2ObjectOpenHashMap<>();

    @Nullable
    private BlockState neighbourState(int x, int y, int z) {
        if (!this.finalStateSource.providesSections()) {
            return this.finalStateSource.getBlockState(x, y, z);
        }
        long key = SectionPos.asLong(
                SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(y), SectionPos.blockToSectionCoord(z));
        LevelChunkSection section = this.neighbourSections.get(key);
        if (section == null && !this.neighbourSections.containsKey(key)) {
            section = this.finalStateSource.section(SectionPos.of(key));
            this.neighbourSections.put(key, section);
        }
        return section == null ? null : section.getBlockState(x & 15, y & 15, z & 15);
    }

    private LevelChunkSection sectionFor(ChunkPos chunkPos, int sectionY) {
        long key = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        RoutedSection section = this.sectionViews.get(key);
        if (section == null) {
            section = new RoutedSection(this, chunkPos, sectionY);
            this.sectionViews.put(key, section);
        }
        return section;
    }

    private ChunkAccess chunkAt(int chunkX, int chunkZ) {
        if (chunkX == this.targetPos.x && chunkZ == this.targetPos.z) {
            return this.session.targetChunk();
        }

        long key = ChunkPos.asLong(chunkX, chunkZ);
        VanillaSectionFeatureChunkView view = this.neighbourViews.get(key);
        if (view == null) {
            view = new VanillaSectionFeatureChunkView(
                    new ChunkPos(chunkX, chunkZ),
                    this.session.biomes(),
                    LevelHeightAccessor.create(this.targetMinY, 16),
                    this);
            this.neighbourViews.put(key, view);
        }
        return view;
    }

    private boolean isTargetBlock(BlockPos pos) {
        return SectionPos.blockToSectionCoord(pos.getX()) == this.targetPos.x
                && SectionPos.blockToSectionCoord(pos.getZ()) == this.targetPos.z
                && this.reader.isTargetY(pos.getY());
    }

    private BlockState blockAt(int x, int y, int z) {
        if (this.isOutsideBuildHeight(y)) {
            return Blocks.AIR.defaultBlockState();
        }
        // The target section holds its own writes (setBlock writes it directly; a rollback
        // restores it with the overlay), so its reads skip the overlay map.
        if (SectionPos.blockToSectionCoord(y) == this.targetSectionY && SectionPos.blockToSectionCoord(x) == this.targetPos.x
                && SectionPos.blockToSectionCoord(z) == this.targetPos.z) {
            return this.session.targetSection().getBlockState(x & 15, y & 15, z & 15);
        }

        BlockPos pos = new BlockPos(x, y, z);
        BlockState overlayState = this.overlay.get(pos.asLong());
        if (overlayState != null) {
            return overlayState;
        }

        int chunkX = SectionPos.blockToSectionCoord(x);
        int chunkZ = SectionPos.blockToSectionCoord(z);
        if (Math.abs(chunkX - this.targetPos.x) > 1
                || Math.abs(chunkZ - this.targetPos.z) > 1
                || Math.abs(SectionPos.blockToSectionCoord(y) - this.targetSectionY) > 1) {
            // Outside the 3x3x3 dependency window nothing is guaranteed to be generated. Read the
            // column's NOISE-stage profile instead: deterministic, independent of what happens to
            // be generated or loaded, so a section's features do not depend on generation order.
            return this.session.noiseProfileState(x, y, z);
        }
        if (chunkX == this.targetPos.x && chunkZ == this.targetPos.z) {
            if (this.reader.isTargetY(y)) {
                return this.reader.getBlockState(pos);
            }

            BlockState finalState = this.neighbourState(x, y, z);
            if (finalState != null) {
                this.finalStateReads++;
                return finalState;
            }

            throw VanillaSectionFeatureDependencyException.forBlock(
                    pos,
                    "target column final state is unavailable outside the target section");
        }

        BlockState finalState = this.neighbourState(x, y, z);
        if (finalState != null) {
            this.finalStateReads++;
            return finalState;
        }

        throw VanillaSectionFeatureDependencyException.forBlock(
                pos,
                "neighbour column final state is unavailable");
    }

    private void captureOriginalBlockEntity(BlockPos pos, long posKey) {
        if (!this.touchedBlockEntityPositions.add(posKey)) {
            return;
        }
        BlockEntity original = this.session.targetChunk().getBlockEntity(pos);
        if (original != null) {
            this.originalBlockEntities.put(posKey, original);
        }
    }

    private void applyBlockEntityAndPostProcessing(BlockPos pos, @Nullable BlockState replaced, BlockState state) {
        if (state.hasBlockEntity()) {
            // A routed structure/feature write can reach this method while the target facade
            // still reports air (for example when the write was deferred for another section).
            // Never register a block entity against air; that leaves a pending entity that
            // vanilla later rejects with "state air does not allow it".
            BlockState actual = this.session.targetChunk().getBlockState(pos);
            if (!actual.equals(state)) {
                this.session.targetChunk().setBlockState(pos, state, false);
                actual = this.session.targetChunk().getBlockState(pos);
            }
            if (!actual.hasBlockEntity()) {
                this.session.targetChunk().removeBlockEntity(pos);
                return;
            }

            BlockEntity blockEntity = ((EntityBlock) state.getBlock()).newBlockEntity(pos, state);
            if (blockEntity != null) {
                this.session.targetChunk().setBlockEntity(blockEntity);
            } else {
                this.session.targetChunk().removeBlockEntity(pos);
            }
        } else if (replaced != null && replaced.hasBlockEntity()) {
            this.session.targetChunk().removeBlockEntity(pos);
        }

        if (state.hasPostProcess(this, pos)) {
            this.session.targetChunk().markPosForPostprocessing(pos);
        }
    }

    private static final class PlacementSnapshot {
        private final BlockState[] targetStateSnapshot = new BlockState[16 * 16 * 16];
        private final Long2ObjectOpenHashMap<BlockState> overlay;
        private final Long2ObjectLinkedOpenHashMap<BlockState> deferredStates;
        private final Long2ObjectMap<Integer> deferredBySection;
        private final LongSet touchedBlockEntityPositions;
        private final Long2ObjectOpenHashMap<BlockEntity> originalBlockEntities;
        private Long2ObjectOpenHashMap<BlockEntity> deferredBlockEntities = new Long2ObjectOpenHashMap<>();
        private final int postProcessingCount;
        private final int targetWriteCount;
        private final int deferredWriteCount;
        private final int drainedWriteCount;
        private final int rejectedWriteCount;
        private final int duplicateWriteCount;
        private final int finalStateReadCount;
        private final int facadeTargetWrites;
        private final int facadeDiscardedWrites;

        private PlacementSnapshot(
                BlockState[] targetStates,
                Long2ObjectOpenHashMap<BlockState> overlay,
                Long2ObjectLinkedOpenHashMap<BlockState> deferredStates,
                Long2ObjectMap<Integer> deferredBySection,
                LongSet touchedBlockEntityPositions,
                Long2ObjectOpenHashMap<BlockEntity> originalBlockEntities,
                int postProcessingCount,
                int targetWriteCount,
                int deferredWriteCount,
                int drainedWriteCount,
                int rejectedWriteCount,
                int duplicateWriteCount,
                int finalStateReadCount,
                int facadeTargetWrites,
                int facadeDiscardedWrites) {
            System.arraycopy(targetStates, 0, this.targetStateSnapshot, 0, targetStates.length);
            this.overlay = overlay;
            this.deferredStates = deferredStates;
            this.deferredBySection = deferredBySection;
            this.touchedBlockEntityPositions = touchedBlockEntityPositions;
            this.originalBlockEntities = originalBlockEntities;
            this.postProcessingCount = postProcessingCount;
            this.targetWriteCount = targetWriteCount;
            this.deferredWriteCount = deferredWriteCount;
            this.drainedWriteCount = drainedWriteCount;
            this.rejectedWriteCount = rejectedWriteCount;
            this.duplicateWriteCount = duplicateWriteCount;
            this.finalStateReadCount = finalStateReadCount;
            this.facadeTargetWrites = facadeTargetWrites;
            this.facadeDiscardedWrites = facadeDiscardedWrites;
        }

        private static PlacementSnapshot capture(VanillaSectionFeatureRegion region) {
            LevelChunkSection section = region.session.targetSection();
            BlockState[] states = new BlockState[16 * 16 * 16];
            int index = 0;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        states[index++] = section.getBlockState(x, y, z);
                    }
                }
            }

            PlacementSnapshot snapshot = new PlacementSnapshot(
                    states,
                    new Long2ObjectOpenHashMap<>(region.overlay),
                    new Long2ObjectLinkedOpenHashMap<>(region.deferredStates),
                    new Long2ObjectOpenHashMap<>(region.deferredBySection),
                    new LongOpenHashSet(region.touchedBlockEntityPositions),
                    new Long2ObjectOpenHashMap<>(region.originalBlockEntities),
                    region.session.postProcessingCount(),
                    region.targetWrites,
                    region.deferredWrites,
                    region.drainedWrites,
                    region.rejectedWrites,
                    region.duplicateWrites,
                    region.finalStateReads,
                    region.session.targetChunk().targetWrites(),
                    region.session.targetChunk().discardedWrites());
            snapshot.deferredBlockEntities = new Long2ObjectOpenHashMap<>(region.deferredBlockEntities);
            return snapshot;
        }

        private void restore(VanillaSectionFeatureRegion region) {
            LevelChunkSection section = region.session.targetSection();
            int index = 0;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        section.setBlockState(x, y, z, this.targetStateSnapshot[index++], false);
                    }
                }
            }

            region.overlay.clear();
            region.overlay.putAll(this.overlay);
            region.deferredBlockEntities.clear();
            region.deferredBlockEntities.putAll(this.deferredBlockEntities);
            region.deferredStates.clear();
            region.deferredStates.putAll(this.deferredStates);
            region.deferredBySection.clear();
            region.deferredBySection.putAll(this.deferredBySection);

            region.session.truncatePostProcessing(this.postProcessingCount);
            for (long posKey : this.touchedBlockEntityPositions) {
                BlockPos pos = BlockPos.of(posKey);
                region.session.targetChunk().removeBlockEntity(pos);
                BlockEntity original = this.originalBlockEntities.get(posKey);
                if (original != null) {
                    region.session.targetChunk().setBlockEntity(original);
                }
            }

            region.targetWrites = this.targetWriteCount;
            region.deferredWrites = this.deferredWriteCount;
            region.drainedWrites = this.drainedWriteCount;
            region.rejectedWrites = this.rejectedWriteCount;
            region.duplicateWrites = this.duplicateWriteCount;
            region.finalStateReads = this.finalStateReadCount;
            region.session.targetChunk().restoreWriteCounts(
                    this.facadeTargetWrites,
                    this.facadeDiscardedWrites);
        }
    }

    private static final class RoutedSection extends LevelChunkSection {
        private final VanillaSectionFeatureRegion region;
        private final boolean target;
        private final int minX;
        private final int minY;
        private final int minZ;

        private RoutedSection(VanillaSectionFeatureRegion region, ChunkPos chunkPos, int sectionY) {
            super(region.session.biomes());
            this.region = region;
            this.minX = chunkPos.getMinBlockX();
            this.minY = SectionPos.sectionToBlockCoord(sectionY);
            this.minZ = chunkPos.getMinBlockZ();
            this.target = chunkPos.equals(region.targetPos) && sectionY == region.targetSectionY;
        }

        @Override
        public BlockState getBlockState(int x, int y, int z) {
            if (this.target) {
                return this.region.session.targetSection().getBlockState(x, y, z);
            }
            return this.region.blockAt(this.minX + x, this.minY + y, this.minZ + z);
        }

        @Override
        public FluidState getFluidState(int x, int y, int z) {
            return this.getBlockState(x, y, z).getFluidState();
        }

        @Override
        public void acquire() {
        }

        @Override
        public void release() {
        }

        @Override
        public BlockState setBlockState(int x, int y, int z, BlockState state) {
            return this.setBlockState(x, y, z, state, true);
        }

        @Override
        public BlockState setBlockState(int x, int y, int z, BlockState state, boolean useLocks) {
            BlockState previous = this.getBlockState(x, y, z);
            this.region.setBlock(new BlockPos(this.minX + x, this.minY + y, this.minZ + z), state, 2, 512);
            return previous;
        }

        @Override
        public boolean hasOnlyAir() {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (!this.getBlockState(x, y, z).isAir()) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
    }

    private static final class VanillaSectionGenerationChunkHolder extends GenerationChunkHolder {
        private final ChunkAccess chunk;

        private VanillaSectionGenerationChunkHolder(ChunkPos pos, ChunkAccess chunk) {
            super(pos);
            this.chunk = chunk;
        }

        @Override
        public int getTicketLevel() {
            return 0;
        }

        @Override
        public int getQueueLevel() {
            return 0;
        }

        @Override
        public ChunkAccess getChunkIfPresentUnchecked(ChunkStatus status) {
            return this.chunk;
        }
    }

    private static final class VanillaSectionFeatureChunkView extends ProtoChunk {
        private final VanillaSectionFeatureRegion region;

        private VanillaSectionFeatureChunkView(
                ChunkPos pos,
                net.minecraft.core.Registry<Biome> biomes,
                LevelHeightAccessor heightAccessor,
                VanillaSectionFeatureRegion region) {
            super(pos, UpgradeData.EMPTY, heightAccessor, biomes, null);
            this.region = region;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return this.region.blockAt(pos.getX(), pos.getY(), pos.getZ());
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return this.region.blockAt(pos.getX(), pos.getY(), pos.getZ()).getFluidState();
        }

        @Override
        public int getHeight(Heightmap.Types type, int localX, int localZ) {
            int x = this.getPos().getMinBlockX() + localX;
            int z = this.getPos().getMinBlockZ() + localZ;
            return this.region.liveHeight(type, x, z, this.region.reader.height(type, x, z));
        }

        @Override
        public int getMinBuildHeight() {
            return this.region.reader.worldMinY();
        }

        @Override
        public int getMaxBuildHeight() {
            return this.region.reader.worldMaxY();
        }

        @Override
        public int getHeight() {
            return this.region.reader.worldMaxY() - this.region.reader.worldMinY();
        }

        @Override
        public int getSectionsCount() {
            return 1;
        }

        @Override
        public int getSectionIndex(int y) {
            return 0;
        }

        @Override
        public int getSectionIndexFromSectionY(int sectionY) {
            return this.region.targetSectionY == sectionY ? 0 : -1;
        }

        @Override
        public int getSectionYFromSectionIndex(int sectionIndex) {
            return this.region.targetSectionY;
        }

        @Override
        public LevelChunkSection getSection(int index) {
            int sectionY = this.region.reader.worldMinY() / 16 + index;
            return this.region.sectionFor(this.getPos(), sectionY);
        }

        @Override
        public void markPosForPostprocessing(BlockPos pos) {
        }

        @Override
        public void setBlockEntity(BlockEntity blockEntity) {
        }

        @Override
        @Nullable
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public void removeBlockEntity(BlockPos pos) {
        }

        @Override
        public void addEntity(net.minecraft.world.entity.Entity entity) {
        }

        @Override
        public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
            return this.region.getNoiseBiome(quartX, quartY, quartZ);
        }
    }
}
