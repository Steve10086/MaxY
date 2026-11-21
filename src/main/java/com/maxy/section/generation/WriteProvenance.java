package com.maxy.section.generation;

import java.util.BitSet;

import it.unimi.dsi.fastutil.shorts.Short2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Who wrote each block of a section during FEATURES, so the final state does not depend on the
 * order in which neighbouring sections' writes arrive.
 *
 * <p>Rule: a block written by the section's own features always wins; among writes routed in
 * from neighbouring sections the source with the higher {@link #sourceCode} wins, whatever the
 * arrival order. Memory: a 4096-bit mask plus a sparse map of routed-in positions per section.</p>
 */
public final class WriteProvenance {
    /** Unknown source (legacy writes): loses to every known neighbour. */
    public static final int UNKNOWN_SOURCE = -1;
    private static final byte NONE = -2;

    private final BitSet own = new BitSet(4096);
    private final Short2ByteOpenHashMap routedIn = new Short2ByteOpenHashMap();

    public WriteProvenance() {
        this.routedIn.defaultReturnValue(NONE);
    }

    /**
     * Fixed priority of a neighbouring source section relative to the target: the index of the
     * offset in the 3x3x3 window (0..26), or {@link #UNKNOWN_SOURCE} outside it.
     */
    public static int sourceCode(long sourceSection, long targetSection) {
        if (sourceSection == Long.MIN_VALUE) {
            return UNKNOWN_SOURCE;
        }
        int dx = SectionPos.x(sourceSection) - SectionPos.x(targetSection);
        int dy = SectionPos.y(sourceSection) - SectionPos.y(targetSection);
        int dz = SectionPos.z(sourceSection) - SectionPos.z(targetSection);
        if (Math.abs(dx) > 1 || Math.abs(dy) > 1 || Math.abs(dz) > 1) {
            return UNKNOWN_SOURCE;
        }
        return (dx + 1) * 9 + (dy + 1) * 3 + (dz + 1);
    }

    public boolean isOwn(BlockPos pos) {
        return this.own.get(index(pos));
    }

    public void markOwn(BlockPos pos) {
        this.own.set(index(pos));
    }

    /** Whether a routed-in write from {@code sourceCode} may set {@code pos}; records it if so. */
    public boolean accept(BlockPos pos, int sourceCode) {
        int index = index(pos);
        if (this.own.get(index)) {
            return false;
        }
        byte previous = this.routedIn.get((short) index);
        if (sourceCode < previous) {
            return false;
        }
        this.routedIn.put((short) index, (byte) sourceCode);
        return true;
    }

    private static int index(BlockPos pos) {
        return (pos.getY() & 15) << 8 | (pos.getZ() & 15) << 4 | (pos.getX() & 15);
    }
}
