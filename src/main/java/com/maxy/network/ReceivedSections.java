package com.maxy.network;

import java.util.BitSet;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;

/**
 * Client: which sections of each column the server has sent (MaxY sends a section once it is
 * loaded, i.e. generated). A section of the view that has not arrived is a gap the client's fog
 * covers (FrontierFog). A column without an entry was not received at all; a column received
 * through a plain vanilla chunk packet has every section. Client thread only.
 */
public final class ReceivedSections {
    /** Marks a column whose every section arrived (a vanilla chunk packet). */
    private static final BitSet ALL = new BitSet(0);
    private static final Long2ObjectOpenHashMap<BitSet> COLUMNS = new Long2ObjectOpenHashMap<>();

    private ReceivedSections() {
    }

    /** A MaxY chunk packet: section indices with their loaded flag; a full snapshot replaces the column. */
    public static void chunkPacket(ChunkPos pos, boolean full, int[] indices, byte[] flags, byte loadedFlag) {
        long key = pos.toLong();
        BitSet column = full ? null : COLUMNS.get(key);
        if (column == null || column == ALL) {
            column = new BitSet();
            COLUMNS.put(key, column);
        }
        for (int entry = 0; entry < indices.length && entry < flags.length; entry++) {
            column.set(indices[entry], (flags[entry] & loadedFlag) != 0);
        }
    }

    /** A vanilla chunk packet: the whole column. */
    public static void wholeColumn(ChunkPos pos) {
        COLUMNS.put(pos.toLong(), ALL);
    }

    /** One section of a column the client has (SectionBatchPayload). */
    public static void section(int chunkX, int chunkZ, int sectionIndex, boolean loaded) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        BitSet column = COLUMNS.get(key);
        if (column == ALL) {
            if (loaded) {
                return;
            }
            column = null;
        }
        if (column == null) {
            column = new BitSet();
            COLUMNS.put(key, column);
        }
        column.set(sectionIndex, loaded);
    }

    public static void dropColumn(ChunkPos pos) {
        COLUMNS.remove(pos.toLong());
    }

    public static void clear() {
        COLUMNS.clear();
    }

    /**
     * Diagnostics: columns and arrived sections in all, and those more than {@code beyond} columns
     * (Chebyshev) from column (centerX, centerZ). A whole column (vanilla packet) counts no sections.
     */
    public static int[] counts(int centerX, int centerZ, int beyond) {
        int[] counts = new int[4];
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<BitSet> entry : COLUMNS.long2ObjectEntrySet()) {
            int sections = entry.getValue() == ALL ? 0 : entry.getValue().cardinality();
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
        BitSet column = COLUMNS.get(ChunkPos.asLong(chunkX, chunkZ));
        return column != null && (column == ALL || column.get(sectionIndex));
    }
}
