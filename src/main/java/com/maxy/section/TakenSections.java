package com.maxy.section;

import javax.annotation.Nullable;

import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * The sections a sparse chunk held when something took it to read later. Unlike a vanilla chunk, which keeps its blocks
 * for as long as it is referenced, a sparse one drops its sections on unload; the references taken here keep them.
 */
public final class TakenSections {
    private final SectionTable live;
    private final SectionTable taken;

    public TakenSections(SectionTable live) {
        this.live = live;
        this.taken = live.copy();
    }

    /** The chunk's section at {@code sectionY}, or the one it held when taken if it has dropped it; else null. */
    @Nullable
    public LevelChunkSection get(int sectionY) {
        LevelChunkSection current = this.live.get(sectionY);
        return current != null ? current : this.taken.get(sectionY);
    }

    /** Every section held when taken or now. */
    public SectionTable all() {
        if (this.taken.sameSnapshot(this.live) || this.live.size() == 0) {
            return this.taken;
        }
        SectionTable all = this.taken.copy();
        all.putAll(this.live);
        return all;
    }

    /** Visits the sections the chunk has dropped since it was taken. */
    public void forEachDropped(SectionTable.SectionConsumer consumer) {
        if (this.taken.sameSnapshot(this.live)) {
            return;
        }
        this.taken.forEach((sectionY, section) -> {
            if (this.live.get(sectionY) == null) {
                consumer.accept(sectionY, section);
            }
        });
    }
}
