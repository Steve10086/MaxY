package com.maxy.section;

import java.util.Objects;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class ColumnFacade {
    private final LevelChunk chunk;

    public ColumnFacade(LevelChunk chunk) {
        this.chunk = Objects.requireNonNull(chunk, "chunk");
    }

    public LevelChunk getChunk() {
        return this.chunk;
    }

    public long chunkKey() {
        return this.chunk.getPos().toLong();
    }

    public int getMinSection() {
        return this.chunk.getMinSection();
    }

    public int getMaxSection() {
        return this.chunk.getMaxSection();
    }

    public long sectionKey(int sectionY) {
        return SectionPos.asLong(this.chunk.getPos().x, sectionY, this.chunk.getPos().z);
    }

    public LevelChunkSection getSection(int sectionY) {
        if (sectionY < this.getMinSection() || sectionY >= this.getMaxSection()) {
            return null;
        }

        return ColumnSections.peek(this.chunk, sectionY);
    }

    public VanillaSectionAccess access(int sectionY) {
        LevelChunkSection section = this.getSection(sectionY);
        return section == null ? null : new VanillaSectionAccess(this.sectionKey(sectionY), section);
    }
}
