package com.maxy.section;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

public interface SectionLightLifecycle {
    void onSectionUnloading(long pos, LevelChunk chunk, LevelChunkSection section);

    void onSectionUnloaded(long pos, LevelChunk chunk);

    void onSectionLoaded(long pos, LevelChunk chunk, LevelChunkSection section);

    void resetSkySection(long pos, boolean keepData);

    void rebuildSkyLight(ChunkPos chunkPos);

    void tick(int budget);

    void clear();
}
