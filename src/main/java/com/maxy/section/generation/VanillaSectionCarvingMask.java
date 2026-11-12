package com.maxy.section.generation;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.CarvingMask;

/**
 * Carving mask bounded to a single section. Positions outside the target section are reported as
 * not carved and are never recorded, so the mask never grows with the column section count.
 */
public final class VanillaSectionCarvingMask extends CarvingMask {
    private final int minY;
    private final int maxY;

    public VanillaSectionCarvingMask(int sectionY) {
        super(0, SectionPos.sectionToBlockCoord(sectionY));
        this.minY = SectionPos.sectionToBlockCoord(sectionY);
        this.maxY = this.minY + 16;
    }

    @Override
    public void set(int x, int y, int z) {
        if (this.contains(y)) {
            super.set(x, y, z);
        }
    }

    @Override
    public boolean get(int x, int y, int z) {
        return this.contains(y) && super.get(x, y, z);
    }

    private boolean contains(int y) {
        return y >= this.minY && y < this.maxY;
    }
}
