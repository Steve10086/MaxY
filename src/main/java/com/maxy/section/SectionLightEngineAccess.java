package com.maxy.section;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

public interface SectionLightEngineAccess {
    void maxy$disableSection(SectionPos pos);

    void maxy$enableSection(SectionPos pos);

    void maxy$checkBlock(BlockPos pos);

    boolean maxy$hasPendingWork();
}
