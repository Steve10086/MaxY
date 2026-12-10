package com.maxy.network;

import java.util.BitSet;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;

/**
 * Client: which sections of each column the server has sent (MaxY sends a section once it is
 * loaded, i.e. generated). A section of the view that has not arrived is a gap the client's fog
 * covers (FrontierFog). A column without an entry was not received at all; a column received
 * through a plain vanilla chunk packet has every section. Sections are named by their vanilla index
 * (Y - minSection) and kept as a set of the indexes that arrived, so a column costs what it received, not the
 * dimension's height. Client thread only.
 */
public final class ReceivedSections {
    /** Marks a column whose every section arrived (a vanilla chunk packet). */
    private static final IntOpenHashSet ALL = new IntOpenHashSet(0);
    private static final Long2ObjectOpenHashMap<IntOpenHashSet> COLUMNS = new Long2ObjectOpenHashMap<>();

    /** What the server declared for a column beyond the sections it holds, by section index. */
    private record Declared(BitSet surface, BitSet air) {
    }

    private static final Long2ObjectOpenHashMap<Declared> DECLARED = new Long2ObjectOpenHashMap<>();

    private ReceivedSections() {
    }

    /** A MaxY chunk packet's declaration (see {@code com.maxy.api.FarSections}). */
    public static void declare(ChunkPos pos, long[] surface, long[] air) {
        DECLARED.put(pos.toLong(), new Declared(BitSet.valueOf(surface), BitSet.valueOf(air)));
    }

    /** Whether the server declared the section open air. */
    public static boolean declaredAir(int chunkX, int chunkZ, int sectionIndex) {
        Declared declared = DECLARED.get(ChunkPos.asLong(chunkX, chunkZ));
        return declared != null && sectionIndex >= 0 && declared.air().get(sectionIndex);
    }

    /**
     * Whether the section hides what is behind it while not held: declared neither surface nor air. A column
     * without a declaration (a vanilla chunk packet holds all it has) hides nothing.
     */
    public static boolean solidWhenAbsent(int chunkX, int chunkZ, int sectionIndex) {
        Declared declared = DECLARED.get(ChunkPos.asLong(chunkX, chunkZ));
        return declared != null && sectionIndex >= 0
                && !declared.surface().get(sectionIndex) && !declared.air().get(sectionIndex);
    }

    private static void set(IntOpenHashSet column, int index, boolean loaded) {
        if (loaded) {
            column.add(index);
        } else {
            column.remove(index);
        }
    }

    /** A MaxY chunk packet: section indices with their loaded flag; a full snapshot replaces the column. */
    public static void chunkPacket(ChunkPos pos, boolean full, int[] indices, byte[] flags, byte loadedFlag) {
        long key = pos.toLong();
        IntOpenHashSet column = full ? null : COLUMNS.get(key);
        if (column == null || column == ALL) {
            column = new IntOpenHashSet();
            COLUMNS.put(key, column);
        }
        for (int entry = 0; entry < indices.length && entry < flags.length; entry++) {
            set(column, indices[entry], (flags[entry] & loadedFlag) != 0);
        }
    }

    /** A vanilla chunk packet: the whole column. */
    public static void wholeColumn(ChunkPos pos) {
        COLUMNS.put(pos.toLong(), ALL);
        DECLARED.remove(pos.toLong());
    }

    /** One section of a column the client has (SectionBatchPayload). */
    public static void section(int chunkX, int chunkZ, int sectionIndex, boolean loaded) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        IntOpenHashSet column = COLUMNS.get(key);
        if (column == ALL) {
            if (loaded) {
                return;
            }
            column = null;
        }
        if (column == null) {
            column = new IntOpenHashSet();
            COLUMNS.put(key, column);
        }
        set(column, sectionIndex, loaded);
    }

    public static void dropColumn(ChunkPos pos) {
        COLUMNS.remove(pos.toLong());
        DECLARED.remove(pos.toLong());
    }

    public static void clear() {
        COLUMNS.clear();
        DECLARED.clear();
    }

    /**
     * Diagnostics: columns and arrived sections in all, and those more than {@code beyond} columns
     * (Chebyshev) from column (centerX, centerZ). A whole column (vanilla packet) counts no sections.
     */
    public static int[] counts(int centerX, int centerZ, int beyond) {
        int[] counts = new int[4];
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<IntOpenHashSet> entry : COLUMNS.long2ObjectEntrySet()) {
            int sections = entry.getValue() == ALL ? 0 : entry.getValue().size();
            counts[0]++;
            counts[1] += sections;
            int x = ChunkPos.getX(entry.getLongKey());
            int z = ChunkPos.getZ(entry.getLongKey());
            if (Math.max(Math.abs(x - centerX), Math.abs(z - centerZ)) > beyond) {
                counts[2]++;
                counts[3] += sections;
            }
        }
        return counts;
    }

    /** Whether the column has arrived at all. */
    public static boolean hasColumn(int chunkX, int chunkZ) {
        return COLUMNS.containsKey(ChunkPos.asLong(chunkX, chunkZ));
    }

    /** Whether section {@code sectionIndex} of the column has arrived (never for an index below the level). */
    public static boolean received(int chunkX, int chunkZ, int sectionIndex) {
        if (sectionIndex < 0) {
            // The camera can be below the level (falling into the void, a teleport's first frames).
            return false;
        }
        IntOpenHashSet column = COLUMNS.get(ChunkPos.asLong(chunkX, chunkZ));
        return column != null && (column == ALL || column.contains(sectionIndex));
    }
}
