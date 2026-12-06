package com.maxy.client;

import com.maxy.section.ColumnSections;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * What Sodium's section reads need from a sparse client chunk (SodiumSparseMixin). Sodium reads a section as
 * {@code chunk.getSections()[level.getSectionIndexFromSectionY(y)]}; a sparse chunk has no array, so the two calls are
 * redirected to a pair: {@link #sections} answers a one-element array and {@link #index} fills it with the section of
 * the Y asked for (the held one, or read-only air) and answers 0. Sodium also creates a render section per Y of every
 * chunk it learns of; here that is the held Ys only, and the render sections of a column are recorded to remove them.
 */
public final class SodiumSections {
    private static final class Pending {
        ChunkAccess chunk;
        final LevelChunkSection[] slot = new LevelChunkSection[1];
    }

    private static final ThreadLocal<Pending> PENDING = ThreadLocal.withInitial(Pending::new);

    /** The Ys that have a render section, by chunk column (render thread only). */
    private static final Long2ObjectOpenHashMap<IntOpenHashSet> RENDERED = new Long2ObjectOpenHashMap<>();

    private SodiumSections() {
    }

    /** Stands for {@code chunk.getSections()}. */
    public static LevelChunkSection[] sections(ChunkAccess chunk) {
        if (!ColumnSections.isSparse(chunk)) {
            return chunk.getSections();
        }
        Pending pending = PENDING.get();
        pending.chunk = chunk;
        return pending.slot;
    }

    /** Stands for {@code level.getSectionIndexFromSectionY(sectionY)}, right after {@link #sections}. */
    public static int index(Level level, int sectionY) {
        Pending pending = PENDING.get();
        ChunkAccess chunk = pending.chunk;
        if (chunk == null) {
            return level.getSectionIndexFromSectionY(sectionY);
        }
        pending.chunk = null;
        pending.slot[0] = ColumnSections.readOnlySection(chunk, level.getSectionIndexFromSectionY(sectionY));
        return 0;
    }

    public static void rendered(int chunkX, int chunkZ, int sectionY) {
        RENDERED.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ), key -> new IntOpenHashSet()).add(sectionY);
    }

    public static void unrendered(int chunkX, int chunkZ, int sectionY) {
        long key = net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ);
        IntOpenHashSet column = RENDERED.get(key);
        if (column != null && column.remove(sectionY) && column.isEmpty()) {
            RENDERED.remove(key);
        }
    }

    /** The Ys that have a render section in the column, or null if none was recorded. */
    public static int[] renderedSections(int chunkX, int chunkZ) {
        IntOpenHashSet column = RENDERED.get(net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ));
        return column == null ? null : column.toIntArray();
    }

    /** After Sodium's walk (OcclusionCuller.findVisible): continue it past the full rings over the held sections. */
    public static void visitUnreached(it.unimi.dsi.fastutil.longs.Long2ReferenceMap<?> sections, Object visitor, Object viewport,
            float searchDistance, int frame) {
        if (!RENDERED.isEmpty()) {
            SparseVisibility.continueWalk(sections, RENDERED, visitor, viewport, searchDistance, frame);
        }
    }
}
