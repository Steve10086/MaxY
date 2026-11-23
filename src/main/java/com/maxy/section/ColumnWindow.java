package com.maxy.section;

import com.maxy.mixin.ChunkAccessAccessor;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Lazy column sections (A2 spike). A windowed server chunk keeps its full-height section array, so
 * every section index is the same as in vanilla and stays valid for the chunk's life. What changes
 * is the cost: a slot holds no section object until something uses it. A null slot reads as air
 * (ChunkAccessMixin and LevelChunkBlockAccessMixin answer those reads without allocating), and a
 * write or a section access allocates the slot ({@link #cover}, {@link #sectionAt}).
 *
 * <p>On by default. -Dmaxy.columnWindow=false (-PmaxyColumnWindow=false) gives the full-array behaviour.</p>
 */
public final class ColumnWindow {
    /** A chunk whose slots may be unallocated. Implemented by ChunkAccessMixin. */
    public interface Host {
        boolean maxy$windowed();

        void maxy$setWindowed(boolean windowed);
    }

    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("maxy.columnWindow", "true"));

    private ColumnWindow() {
    }

    public static boolean isWindowed(ChunkAccess chunk) {
        return chunk instanceof Host host && host.maxy$windowed();
    }

    /**
     * Turns on lazy slots for a server chunk. Air-only sections are released: they only carry biomes,
     * which an unallocated slot answers from the biome source, as a placeholder does.
     */
    public static void enable(ChunkAccess chunk) {
        if (!ENABLED || !(chunk instanceof Host host) || host.maxy$windowed()) {
            return;
        }

        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        for (int index = 0; index < sections.length; index++) {
            if (sections[index] != null && sections[index].hasOnlyAir()) {
                sections[index] = null;
            }
        }
        host.maxy$setWindowed(true);
    }

    /** True when a windowed chunk has no section object at sectionY: a read there is air. */
    public static boolean isAbsent(ChunkAccess chunk, int sectionY) {
        if (!isWindowed(chunk) || sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
            return false;
        }
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray()[chunk.getSectionIndexFromSectionY(sectionY)] == null;
    }

    /**
     * The section at an index for a caller that only reads it. An unallocated slot of a windowed chunk
     * reads as the shared air section, so the slot stays unallocated. Never write into the result.
     */
    public static LevelChunkSection readOnlySection(ChunkAccess chunk, int index) {
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        if (isWindowed(chunk) && index >= 0 && index < sections.length && sections[index] == null) {
            if (sharedAir == null) {
                sharedAir = newSection(chunk);
            }
            return sharedAir;
        }
        return chunk.getSection(index);
    }

    /** Read-only air for readOnlySection; created once, never stored in a chunk. */
    private static LevelChunkSection sharedAir;

    /** Allocates the slot at sectionY if it has none (a write is about to land there). No-op otherwise. */
    public static void cover(ChunkAccess chunk, int sectionY) {
        if (!isWindowed(chunk) || sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
            return;
        }
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        if (sections[index] == null) {
            sections[index] = newSection(chunk);
        }
    }

    /** The section at a full-height index, allocating its slot in a windowed chunk. */
    public static LevelChunkSection sectionAt(ChunkAccess chunk, int index) {
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        if (index < 0 || index >= sections.length) {
            return newSection(chunk);
        }
        if (sections[index] == null) {
            sections[index] = newSection(chunk);
        }
        return sections[index];
    }

    private static LevelChunkSection newSection(ChunkAccess chunk) {
        return new LevelChunkSection(((LevelChunk) chunk).getLevel().registryAccess().registryOrThrow(Registries.BIOME));
    }
}
