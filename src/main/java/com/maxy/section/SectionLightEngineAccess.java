package com.maxy.section;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

public interface SectionLightEngineAccess {
    void maxy$disableSection(SectionPos pos);

    void maxy$enableSection(SectionPos pos);

    void maxy$checkBlock(BlockPos pos);

    void maxy$resetSkySection(SectionPos pos, boolean keepData);

    void maxy$propagateSkyLightSources(ChunkPos chunkPos);
}
