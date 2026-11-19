package com.maxy.section.generation;

import net.minecraft.server.level.ServerLevel;

/**
 * Duck interface on {@code ChunkAccess} (ChunkAccessMixin). A managed column skips vanilla's
 * BIOMES step, so its ProtoChunk sections hold no biomes; marked with this, the chunk answers biome
 * queries from {@code level}'s biome source instead, the values section generation will produce.
 */
public interface NoiseBiomeChunk {
    void maxy$useNoiseBiomes(ServerLevel level);
}
