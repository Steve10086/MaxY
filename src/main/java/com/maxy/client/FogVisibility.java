package com.maxy.client;

import com.maxy.network.ReceivedSections;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * The client's sections as the fog measure sees them ({@link FogMeasure.View}). A section that
 * arrived ({@link ReceivedSections}) is arrived, and passes sight through its open faces. A section
 * above its column's surface that did not arrive is known air: not missing, and open. Any other
 * section inside the level that did not arrive is missing: a visible frontier that ends the flood fill.
 */
final class FogVisibility implements FogMeasure.View {
    private final ClientLevel level;
    /** Each column's surface top (the heightmap's first air block), by chunk key; MAX when unknown. */
    private final Long2IntOpenHashMap surfaceTop = new Long2IntOpenHashMap();

    FogVisibility(ClientLevel level) {
        this.level = level;
        this.surfaceTop.defaultReturnValue(Integer.MAX_VALUE);
    }

    @Override
    public FogGrowth.Sight sight(int x, int y, int z) {
        int index = y - this.level.getMinSection();
        if (ReceivedSections.received(x, z, index)) {
            boolean air = this.level.getChunkSource().getChunk(x, z, false) instanceof LevelChunk chunk
                    && com.maxy.section.ColumnSections.readOnlySection(chunk, index).hasOnlyAir();
            return air ? FogGrowth.Sight.AIR : FogGrowth.Sight.ARRIVED;
        }
        int top = this.surfaceTop(x, z);
        // Blocks on the top face of the arrived section below: the column was cut here (a feature truncated at the shell),
        // so what lies above is not known air, whatever the surface map says.
        boolean cut = (this.blockFaces(x, y - 1, z) & 1 << 1) != 0;
        return !cut && top != Integer.MAX_VALUE && FogMeasure.airAbove(SectionPos.sectionToBlockCoord(y), top, FogMeasure.AIR_MARGIN)
                ? FogGrowth.Sight.AIR
                : FogGrowth.Sight.MISSING;
    }

    @Override
    public int openFaces(int x, int y, int z) {
        int index = y - this.level.getMinSection();
        if (!ReceivedSections.received(x, z, index)) {
            return com.maxy.section.VisibilityOrder.ALL_FACES;
        }
        return this.level.getChunkSource().getChunk(x, z, false) instanceof LevelChunk chunk
                ? SectionFaceCache.openFaces(com.maxy.section.ColumnSections.readOnlySection(chunk, index))
                : 0;
    }

    @Override
    public int blockFaces(int x, int y, int z) {
        int index = y - this.level.getMinSection();
        if (index < 0 || index >= this.level.getSectionsCount() || !ReceivedSections.received(x, z, index)) {
            return 0;
        }
        return this.level.getChunkSource().getChunk(x, z, false) instanceof LevelChunk chunk
                ? SectionFaceCache.blockFaces(com.maxy.section.ColumnSections.readOnlySection(chunk, index))
                : 0;
    }

    /** Diagnostics (GapProbe): the column's surface top as the air test reads it. */
    int surfaceTopForDiagnostics(int x, int z) {
        return this.surfaceTop(x, z);
    }

    /** The column's highest surface block (the heightmap's first air above it, over the chunk), or MAX if unknown. */
    private int surfaceTop(int x, int z) {
        long key = net.minecraft.world.level.ChunkPos.asLong(x, z);
        if (this.surfaceTop.containsKey(key)) {
            return this.surfaceTop.get(key);
        }
        int top = Integer.MAX_VALUE;
        if (ReceivedSections.hasColumn(x, z)
                && this.level.getChunkSource().getChunk(x, z, false) instanceof LevelChunk chunk) {
            top = Integer.MIN_VALUE;
            for (int localX = 0; localX < 16; localX++) {
                for (int localZ = 0; localZ < 16; localZ++) {
                    top = Math.max(top, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ));
                }
            }
        }
        this.surfaceTop.put(key, top);
        return top;
    }
}
