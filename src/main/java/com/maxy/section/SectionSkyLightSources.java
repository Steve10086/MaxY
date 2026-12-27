package com.maxy.section;

import java.util.Arrays;
import java.util.BitSet;
import java.util.function.IntConsumer;

import com.maxy.api.SkyLayers;
import com.maxy.section.contract.LoadedSectionSet;
import com.maxy.section.contract.SectionContractViolationException;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Server-side shadow of the vanilla column sky sources built only from loaded sections.
 *
 * <p>The per-column map is updated incrementally when sections load or unload and never reads
 * stored dormant payloads. An unloaded section stands in with its default sky light
 * ({@link #defaultSkyLight}): air where the default is full, opaque where it is 0. So sky light
 * enters from the highest loaded sections, and a cave whose upper sections are not loaded is dark
 * instead of open to the sky.</p>
 */
public final class SectionSkyLightSources extends ChunkSkyLightSources {
    private static final int SECTION_SIZE = 16;
    private static final int COLUMN_COUNT = SECTION_SIZE * SECTION_SIZE;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final ServerLevel level;
    private final SkyLayers layers;
    private final LevelChunk chunk;
    private final int minY;
    private final int minSection;
    private final int maxSection;
    private final int[] sourceYs = new int[COLUMN_COUNT];
    /**
     * The loaded sections' Y values, sorted: a chunk's section slots are a ring and not in Y order, so a bit set
     * indexed by slot cannot give the highest or the next section down. At most the window's length of entries.
     */
    private final it.unimi.dsi.fastutil.ints.IntAVLTreeSet loadedSections = new it.unimi.dsi.fastutil.ints.IntAVLTreeSet();

    /** The loaded Ys from the highest down; a snapshot, so the set can change while it is walked. */
    private int[] loadedDescending() {
        int[] ys = this.loadedSections.toIntArray();
        for (int i = 0, j = ys.length - 1; i < j; i++, j--) {
            int swap = ys[i];
            ys[i] = ys[j];
            ys[j] = swap;
        }
        return ys;
    }
    private final BitSet dirtyColumns = new BitSet(COLUMN_COUNT);
    /**
     * Columns exempt from the dark default (biome tag {@code maxy:open_sky} at the top of the
     * loaded range, e.g. World 2's abysses): unloaded sections over them count as open sky.
     */
    private final BitSet openSky = new BitSet(COLUMN_COUNT);
    private final BlockPos.MutableBlockPos mutablePos1 = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos mutablePos2 = new BlockPos.MutableBlockPos();
    private int highestLoadedSectionY = Integer.MIN_VALUE;
    private int lowestLoadedSectionY = Integer.MAX_VALUE;
    /** Top of the highest unloaded section whose default sky light is 0: no source lies below it. */
    private int darkTop;
    private boolean fullPropagationPending;
    private long version;
    private long scannedBlocks;

    public SectionSkyLightSources(ServerLevel level, LevelChunk chunk) {
        super(level);
        this.level = level;
        this.layers = SkyLayers.forLevel(level);
        this.chunk = chunk;
        this.minY = level.getMinBuildHeight() - 1;
        this.minSection = level.getMinSection();
        this.maxSection = level.getMaxSection();
        Arrays.fill(this.sourceYs, this.minY);
        this.darkTop = this.computeDarkTop();
    }

    /**
     * Sky light of an unloaded section of {@code level}: 0 in one of the world's cave layers
     * ({@link SkyLayers}), full elsewhere (per section, by its bottom).
     */
    public static int defaultSkyLight(net.minecraft.world.level.Level level, int sectionY) {
        return SkyLayers.forLevel(level).defaultLight(sectionY);
    }

    private int computeDarkTop() {
        // Only the cave layers can hold an unloaded dark section, from the highest layer down: the scan
        // never walks the bright gaps between them or the top of the world.
        for (int layer = 0; layer < this.layers.count(); layer++) {
            int top = this.layers.topSection(layer, this.minSection, this.maxSection);
            if (top == Integer.MIN_VALUE) {
                continue;
            }
            int bottom = this.layers.bottomSection(layer, this.minSection, this.maxSection);
            for (int sectionY = top; sectionY >= bottom; sectionY--) {
                if (!this.loadedSections.contains(sectionY)) {
                    return SectionPos.sectionToBlockCoord(sectionY + 1);
                }
            }
        }
        return this.minY;
    }

    /** Recomputes the dark top after the loaded set changed; every column's source may move with it. */
    private void refreshDarkTop() {
        int darkTop = this.computeDarkTop();
        if (darkTop != this.darkTop) {
            // Only columns whose source moves need a light check: one covered above both the old
            // and the new dark top (rock over a cave) keeps its source, and the light under it.
            int previous = this.darkTop;
            this.darkTop = darkTop;
            this.version++;
            for (int index = 0; index < COLUMN_COUNT; index++) {
                if (!this.openSky.get(index)
                        && Math.max(previous, this.sourceYs[index]) != Math.max(darkTop, this.sourceYs[index])) {
                    this.dirtyColumns.set(index);
                }
            }
        }
        this.refreshOpenSky();
    }

    /** Recomputes the open-sky columns from the biomes at the top of the loaded range. */
    private void refreshOpenSky() {
        BitSet open = new BitSet(COLUMN_COUNT);
        // The loaded section's own biomes: a chunk-level biome read could reach unloaded sections.
        LevelChunkSection top = this.highestLoadedSectionY == Integer.MIN_VALUE ? null : this.sectionAt(this.highestLoadedSectionY);
        // A biome alone does not make the sky open: an abyss biome also covers the pit's walls and
        // the caves in them. The column must also have no terrain above the loaded range in its
        // NOISE profile (above the evaluated window it is air by the window contract).
        SectionRuntime runtime = SectionRuntime.get(this.level);
        com.maxy.section.generation.ColumnMetadata metadata = runtime == null ? null
                : runtime.loadColumnMetadata(this.chunk.getPos().toLong());
        com.maxy.section.generation.ColumnNoiseProfile profile = metadata == null ? null : metadata.noiseProfile();
        if (top != null && profile != null) {
            int loadedTop = SectionPos.sectionToBlockCoord(this.highestLoadedSectionY + 1);
            for (int qx = 0; qx < 4; qx++) {
                for (int qz = 0; qz < 4; qz++) {
                    if (top.getNoiseBiome(qx, 2, qz).is(com.maxy.world.TierLight.OPEN_SKY)) {
                        for (int x = qx * 4; x < qx * 4 + 4; x++) {
                            for (int z = qz * 4; z < qz * 4 + 4; z++) {
                                if (profile.highestNonAir(x, z) < loadedTop) {
                                    open.set(index(x, z));
                                }
                            }
                        }
                    }
                }
            }
        }
        BitSet changed = (BitSet) open.clone();
        changed.xor(this.openSky);
        if (!changed.isEmpty()) {
            this.openSky.clear();
            this.openSky.or(open);
            this.version++;
            this.dirtyColumns.or(changed);
        }
    }

    @Override
    public void fillFrom(ChunkAccess chunk) {
        if (chunk != this.chunk) {
            throw SectionContractViolationException.fullColumnAccess("SectionSkyLightSources.fillFrom");
        }

        SectionRuntime runtime = SectionRuntime.get(this.level);
        if (runtime == null) {
            throw SectionContractViolationException.fullColumnAccess("SectionSkyLightSources.fillFrom");
        }

        this.fillFromLoadedSections(chunk, runtime.loadedSectionSet(this.chunk));
    }

    private void fillFromLoadedSections(ChunkAccess chunk, LoadedSectionSet loadedSectionSnapshot) {
        Arrays.fill(this.sourceYs, this.minY);
        this.loadedSections.clear();
        this.highestLoadedSectionY = Integer.MIN_VALUE;
        this.lowestLoadedSectionY = Integer.MAX_VALUE;
        this.scannedBlocks = 0L;
        this.dirtyColumns.clear();
        this.fullPropagationPending = true;

        loadedSectionSnapshot.forEach(pos -> {
            int sectionY = SectionPos.y(pos);
            if (sectionY < this.minSection || sectionY >= this.maxSection) {
                return;
            }

            this.loadedSections.add(sectionY);
            this.highestLoadedSectionY = Math.max(this.highestLoadedSectionY, sectionY);
            this.lowestLoadedSectionY = Math.min(this.lowestLoadedSectionY, sectionY);
        });

        for (int sectionY : this.loadedDescending()) {
            LevelChunkSection section = this.sectionAt(sectionY);
            if (section != null && !section.hasOnlyAir()) {
                this.applyLoadedSection(sectionY, section, false);
            }
        }

        this.darkTop = this.computeDarkTop();
        this.openSky.clear();
        this.refreshOpenSky();
        if (!this.loadedSections.isEmpty()) {
            this.dirtyColumns.set(0, COLUMN_COUNT);
        }
    }

    @Override
    public boolean update(BlockGetter level, int x, int y, int z) {
        int localX = x & (SECTION_SIZE - 1);
        int localZ = z & (SECTION_SIZE - 1);
        int columnIndex = index(localX, localZ);
        int sourceY = this.sourceYs[columnIndex];
        // A change strictly below the source cannot move it. This is the vanilla
        // ChunkSkyLightSources early-out, now used by the loaded-section-only shadow.
        if (y + 1 < sourceY) {
            return false;
        }

        BlockPos abovePos = this.mutablePos1.set(x, y + 1, z);
        BlockState aboveState = level.getBlockState(abovePos);
        BlockPos statePos = this.mutablePos2.set(x, y, z);
        BlockState state = level.getBlockState(statePos);
        boolean changed = this.updateSourceEdge(columnIndex, sourceY, abovePos, aboveState, statePos, state);

        if (!changed) {
            BlockPos belowPos = this.mutablePos1.set(x, y - 1, z);
            BlockState belowState = level.getBlockState(belowPos);
            changed = this.updateSourceEdge(columnIndex, sourceY, statePos, state, belowPos, belowState);
        }

        if (changed) {
            this.markColumnDirty(localX, localZ);
        }
        return changed;
    }

    private boolean updateSourceEdge(
            int columnIndex,
            int sourceY,
            BlockPos upperPos,
            BlockState upperState,
            BlockPos lowerPos,
            BlockState lowerState) {
        int edgeY = upperPos.getY();
        if (isEdgeOccluded(this.level, upperPos, upperState, lowerPos, lowerState)) {
            if (edgeY > sourceY) {
                return this.setSource(columnIndex, edgeY);
            }
        } else if (edgeY == sourceY) {
            return this.setSource(
                    columnIndex,
                    this.recomputeColumn(
                            upperPos.getX() & (SECTION_SIZE - 1),
                            upperPos.getZ() & (SECTION_SIZE - 1),
                            Integer.MIN_VALUE));
        }

        return false;
    }

    @Override
    public int getLowestSourceY(int x, int z) {
        int index = index(x & (SECTION_SIZE - 1), z & (SECTION_SIZE - 1));
        return this.openSky.get(index) ? this.sourceYs[index] : Math.max(this.darkTop, this.sourceYs[index]);
    }

    /** The source from loaded blocks only, before unloaded sections' default sky light applies. */
    public int getRawLowestSourceY(int x, int z) {
        return this.sourceYs[index(x & (SECTION_SIZE - 1), z & (SECTION_SIZE - 1))];
    }

    /** Whether column (x, z) is exempt from the dark default (open sky above the loaded range). */
    public boolean isOpenSky(int x, int z) {
        return this.openSky.get(index(x & (SECTION_SIZE - 1), z & (SECTION_SIZE - 1)));
    }

    public int getDarkTop() {
        return this.darkTop;
    }

    @Override
    public int getHighestLowestSourceY() {
        int highest = this.minY;
        for (int index = 0; index < COLUMN_COUNT; index++) {
            int sourceY = this.openSky.get(index) ? this.sourceYs[index] : Math.max(this.darkTop, this.sourceYs[index]);
            if (sourceY > highest) {
                highest = sourceY;
            }
        }

        return highest;
    }

    public void onSectionLoaded(long pos) {
        int sectionY = SectionPos.y(pos);
        if (sectionY < this.minSection || sectionY >= this.maxSection) {
            return;
        }

        this.loadedSections.add(sectionY);
        this.highestLoadedSectionY = Math.max(this.highestLoadedSectionY, sectionY);
        this.lowestLoadedSectionY = Math.min(this.lowestLoadedSectionY, sectionY);

        LevelChunkSection section = this.sectionAt(sectionY);
        if (section != null && !section.hasOnlyAir()) {
            this.applyLoadedSection(sectionY, section, true);
        }
        this.refreshDarkTop();
    }

    public void onSectionUnloaded(long pos) {
        int sectionY = SectionPos.y(pos);
        if (sectionY < this.minSection || sectionY >= this.maxSection) {
            return;
        }

        if (!this.loadedSections.remove(sectionY)) {
            return;
        }

        if (sectionY == this.highestLoadedSectionY) {
            this.highestLoadedSectionY = this.findHighestLoadedSection();
        }
        if (sectionY == this.lowestLoadedSectionY) {
            this.lowestLoadedSectionY = this.findLowestLoadedSection();
        }

        int sectionMinY = SectionPos.sectionToBlockCoord(sectionY);
        int sectionMaxY = sectionMinY + SECTION_SIZE - 1;
        for (int x = 0; x < SECTION_SIZE; x++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                int index = index(x, z);
                int sourceY = this.sourceYs[index];
                if (sourceY <= sectionMinY || sourceY > sectionMaxY + 1) {
                    continue;
                }

                int newSourceY = this.recomputeColumn(x, z, sectionY);
                if (this.setSource(index, newSourceY)) {
                    this.markColumnDirty(x, z);
                }
            }
        }
        this.refreshDarkTop();
    }

    public void onColumnUnloaded() {
        boolean changed = false;
        for (int index = 0; index < COLUMN_COUNT; index++) {
            if (this.sourceYs[index] != this.minY) {
                this.sourceYs[index] = this.minY;
                changed = true;
            }
        }

        this.loadedSections.clear();
        this.dirtyColumns.clear();
        this.openSky.clear();
        this.highestLoadedSectionY = Integer.MIN_VALUE;
        this.lowestLoadedSectionY = Integer.MAX_VALUE;
        this.darkTop = this.computeDarkTop();
        this.fullPropagationPending = false;
        if (changed) {
            this.version++;
        }
    }

    public void drainDirtyColumns(IntConsumer consumer) {
        if (this.dirtyColumns.isEmpty()) {
            return;
        }

        for (int index = this.dirtyColumns.nextSetBit(0);
                index >= 0;
                index = this.dirtyColumns.nextSetBit(index + 1)) {
            consumer.accept(index);
        }
        this.dirtyColumns.clear();
    }

    public void markAllColumnsDirty() {
        this.dirtyColumns.set(0, COLUMN_COUNT);
    }

    public void clearDirtyColumns() {
        this.dirtyColumns.clear();
    }

    /**
     * Deterministic 64-bit digest of the 256 effective lowest-source Y values (incorporating both
     * loaded-section block sources, {@link #darkTop}, and {@link #openSky}). Two loaded states of
     * a column with the same digest produce identical sky-light sources for every block column.
     */
    public long effectiveDigest() {
        long h = 0xCBF29CE484222325L;
        int dark = this.darkTop;
        for (int index = 0; index < COLUMN_COUNT; index++) {
            int sy = this.openSky.get(index) ? this.sourceYs[index] : Math.max(dark, this.sourceYs[index]);
            h ^= sy;
            h *= 0x100000001B3L;
        }
        return h;
    }

    public int getHighestLoadedSectionY() {
        return this.highestLoadedSectionY;
    }

    public long getVersion() {
        return this.version;
    }

    public long getScannedBlockCount() {
        return this.scannedBlocks;
    }

    public void resetScannedBlockCount() {
        this.scannedBlocks = 0L;
    }

    private void applyLoadedSection(int sectionY, LevelChunkSection section, boolean markDirty) {
        int sectionMinY = SectionPos.sectionToBlockCoord(sectionY);
        int sectionMaxY = sectionMinY + SECTION_SIZE - 1;
        for (int x = 0; x < SECTION_SIZE; x++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                int index = index(x, z);
                int currentSourceY = this.sourceYs[index];
                // Scan while the source is still inside this section. A source equal to
                // sectionMaxY can still rise to sectionMaxY + 1 when the top block occludes,
                // so only a source strictly above the section is guaranteed stale-free.
                if (currentSourceY > sectionMaxY) {
                    continue;
                }

                int sourceY = this.findSourceInSection(section, sectionY, x, z);
                if (sourceY > currentSourceY && this.setSource(index, sourceY) && markDirty) {
                    this.markColumnDirty(x, z);
                }
            }
        }
    }

    private int findSourceInSection(LevelChunkSection section, int sectionY, int x, int z) {
        int baseY = SectionPos.sectionToBlockCoord(sectionY);
        int worldX = this.chunk.getPos().getMinBlockX() + x;
        int worldZ = this.chunk.getPos().getMinBlockZ() + z;
        BlockState aboveState = AIR;

        for (int localY = SECTION_SIZE - 1; localY >= 0; localY--) {
            int y = baseY + localY;
            BlockState state = section.getBlockState(x, localY, z);
            this.scannedBlocks++;
            this.mutablePos1.set(worldX, y + 1, worldZ);
            this.mutablePos2.set(worldX, y, worldZ);
            if (isEdgeOccluded(this.level, this.mutablePos1, aboveState, this.mutablePos2, state)) {
                return y + 1;
            }

            aboveState = state;
        }

        return this.minY;
    }

    private int recomputeColumn(int x, int z, int excludedSectionY) {
        int worldX = this.chunk.getPos().getMinBlockX() + x;
        int worldZ = this.chunk.getPos().getMinBlockZ() + z;
        BlockState aboveState = AIR;
        int previousSectionY = Integer.MIN_VALUE;

        for (int sectionY : this.loadedDescending()) {
            if (previousSectionY != Integer.MIN_VALUE && previousSectionY != sectionY + 1) {
                aboveState = AIR;
            }

            if (sectionY == excludedSectionY) {
                aboveState = AIR;
                previousSectionY = sectionY;
                continue;
            }

            LevelChunkSection section = this.sectionAt(sectionY);
            if (section == null || section.hasOnlyAir()) {
                aboveState = AIR;
                previousSectionY = sectionY;
                continue;
            }

            int baseY = SectionPos.sectionToBlockCoord(sectionY);
            for (int localY = SECTION_SIZE - 1; localY >= 0; localY--) {
                int y = baseY + localY;
                BlockState state = section.getBlockState(x, localY, z);
                this.scannedBlocks++;
                this.mutablePos1.set(worldX, y + 1, worldZ);
                this.mutablePos2.set(worldX, y, worldZ);
                if (isEdgeOccluded(this.level, this.mutablePos1, aboveState, this.mutablePos2, state)) {
                    return y + 1;
                }

                aboveState = state;
            }

            previousSectionY = sectionY;
        }

        return this.minY;
    }

    private int findHighestLoadedSection() {
        return this.loadedSections.isEmpty() ? Integer.MIN_VALUE : this.loadedSections.lastInt();
    }

    private int findLowestLoadedSection() {
        return this.loadedSections.isEmpty() ? Integer.MAX_VALUE : this.loadedSections.firstInt();
    }

    public boolean consumeFullPropagationRequest() {
        if (!this.fullPropagationPending) {
            return false;
        }

        this.fullPropagationPending = false;
        return true;
    }

    public void requestFullPropagation() {
        this.fullPropagationPending = true;
    }

    private LevelChunkSection sectionAt(int sectionY) {
        return ColumnSections.peek(this.chunk, sectionY);
    }

    private boolean setSource(int index, int sourceY) {
        if (this.sourceYs[index] == sourceY) {
            return false;
        }

        this.sourceYs[index] = sourceY;
        this.version++;
        return true;
    }

    private void markColumnDirty(int x, int z) {
        this.dirtyColumns.set(index(x, z));
    }

    private static boolean isEdgeOccluded(
            BlockGetter level,
            BlockPos abovePos,
            BlockState aboveState,
            BlockPos statePos,
            BlockState state) {
        if (state.getLightBlock(level, statePos) != 0) {
            return true;
        }

        VoxelShape aboveShape = LightEngine.getOcclusionShape(level, abovePos, aboveState, Direction.DOWN);
        VoxelShape stateShape = LightEngine.getOcclusionShape(level, statePos, state, Direction.UP);
        return Shapes.faceShapeOccludes(aboveShape, stateShape);
    }

    private static int index(int x, int z) {
        return x + z * SECTION_SIZE;
    }
}
