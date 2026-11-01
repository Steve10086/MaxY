package com.maxy.section;

import java.util.Objects;

import net.minecraft.world.level.chunk.LevelChunkSection;

public final class VanillaSectionAccess implements SectionAccess {
    private final long pos;
    private final LevelChunkSection section;

    public VanillaSectionAccess(long pos, LevelChunkSection section) {
        this.pos = pos;
        this.section = Objects.requireNonNull(section, "section");
    }

    @Override
    public long getPos() {
        return this.pos;
    }

    @Override
    public SectionStatus getStatus() {
        return SectionStatus.FULL;
    }

    @Override
    public boolean isEmpty() {
        return this.section.hasOnlyAir();
    }

    public LevelChunkSection getSection() {
        return this.section;
    }
}
