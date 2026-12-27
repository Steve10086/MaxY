package com.maxy.section;

import java.util.function.LongPredicate;

import javax.annotation.Nullable;

import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

public interface SectionLightLifecycle {
    void onSectionUnloading(long pos, LevelChunk chunk, LevelChunkSection section);

    void onSectionUnloaded(long pos, LevelChunk chunk);

    void onSectionLoaded(long pos, LevelChunk chunk, LevelChunkSection section);

    /**
     * Loads a section whose converged block-light payload was just restored from storage.
     * Implementations may skip scanning interior light-emitting blocks and only reconcile
     * face boundaries against already-loaded neighbors.
     */
    default void onSectionLoaded(
            long pos,
            LevelChunk chunk,
            LevelChunkSection section,
            @Nullable byte[] restoredBlockLight,
            @Nullable LongPredicate isNeighborLoaded) {
        this.onSectionLoaded(pos, chunk, section);
    }

    void tick(int budget);

    void clear();
}
