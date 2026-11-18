package com.maxy.section.generation;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.CarvingMask;

/**
 * Carving mask bounded to a single section. Positions outside the target section are never
 * recorded, so the mask never grows with the column section count.
 *
 * <p>{@link #get} reports positions outside the target section as already carved. Vanilla
 * {@code WorldCarver.carveEllipsoid} only calls {@code carveBlock} for positions whose mask bit is
 * clear, so this keeps carving inside the target section now that the carving context spans the
 * level height. Without it the carver would query the section-bounded aquifer for out-of-range Y
 * (its grid cache is sized for the target section) and then discard the write anyway.</p>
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
        return !this.contains(y) || super.get(x, y, z);
    }

    private boolean contains(int y) {
        return y >= this.minY && y < this.maxY;
    }
}
