package com.maxy.client;

import com.maxy.network.ReceivedSections;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * The client's sections as the fog measure sees them ({@link FogMeasure.View}). A section that
 * arrived ({@link ReceivedSections}) is arrived, and passes sight through its open faces. A section
 * the server declared air that did not arrive is known air: not missing, and open. Any other
 * section inside the level that did not arrive is missing: a visible frontier that ends the flood fill.
 */
final class FogVisibility implements FogMeasure.View {
    private final ClientLevel level;

    FogVisibility(ClientLevel level) {
        this.level = level;
    }

    @Override
    public FogGrowth.Sight sight(int x, int y, int z) {
        int index = y - this.level.getMinSection();
        if (ReceivedSections.received(x, z, index)) {
            boolean air = this.level.getChunkSource().getChunk(x, z, false) instanceof LevelChunk chunk
                    && com.maxy.section.ColumnSections.readOnlySection(chunk, index).hasOnlyAir();
            return air ? FogGrowth.Sight.AIR : FogGrowth.Sight.ARRIVED;
        }
        // Blocks on the top face of the arrived section below: the column was cut here (a feature truncated at the shell),
        // so what lies above is not known air, whatever was declared.
        boolean cut = (this.blockFaces(x, y - 1, z) & 1 << 1) != 0;
        // Above the level reads as the level's top section.
        return !cut && ReceivedSections.declaredAir(x, z, Math.min(index, this.level.getSectionsCount() - 1))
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
}
