package com.maxy.section;

/**
 * Bit-packing helpers for section positions.
 *
 * <p>The layout is identical to {@code net.minecraft.core.SectionPos}: signed {@code x} in the
 * high 22 bits, signed {@code y} in the low 20 bits, and signed {@code z} in bits 20..41.
 * This class deliberately has no Minecraft dependency so it can be unit tested in isolation.</p>
 *
 * <p>Column keys use the vanilla {@code ChunkPos.asLong} layout: {@code x} in the low 32 bits
 * and {@code z} in the high 32 bits.</p>
 */
public final class SectionPosKey {
    private static final int X_BITS = 22;
    private static final int Y_BITS = 20;
    private static final int Z_BITS = 22;
    private static final long X_MASK = (1L << X_BITS) - 1L;
    private static final long Y_MASK = (1L << Y_BITS) - 1L;
    private static final long Z_MASK = (1L << Z_BITS) - 1L;
    private static final int Z_OFFSET = Y_BITS;
    private static final int X_OFFSET = Y_BITS + Z_BITS;
    private static final int Z_LEFT_SHIFT = 64 - X_OFFSET;
    private static final long CHUNK_COORD_MASK = 0xFFFFFFFFL;

    private SectionPosKey() {
    }

    public static long asLong(int x, int y, int z) {
        long packed = 0L;
        packed |= ((long) x & X_MASK) << X_OFFSET;
        packed |= (long) y & Y_MASK;
        packed |= ((long) z & Z_MASK) << Z_OFFSET;
        return packed;
    }

    public static long sectionKey(int chunkX, int chunkY, int chunkZ) {
        return asLong(chunkX, chunkY, chunkZ);
    }

    public static int x(long packed) {
        return (int) (packed << 0 >> X_OFFSET);
    }

    public static int y(long packed) {
        return (int) (packed << (64 - Y_BITS) >> (64 - Y_BITS));
    }

    public static int z(long packed) {
        return (int) (packed << Z_LEFT_SHIFT >> (64 - Z_BITS));
    }

    public static long offset(long packed, int dx, int dy, int dz) {
        return asLong(x(packed) + dx, y(packed) + dy, z(packed) + dz);
    }

    public static int chebyshevDistance(long first, long second) {
        int dx = Math.abs(x(first) - x(second));
        int dy = Math.abs(y(first) - y(second));
        int dz = Math.abs(z(first) - z(second));
        return Math.max(dx, Math.max(dy, dz));
    }

    public static int manhattanDistance(long first, long second) {
        return Math.abs(x(first) - x(second))
                + Math.abs(y(first) - y(second))
                + Math.abs(z(first) - z(second));
    }

    /**
     * Packs the column (chunk) coordinate of a section using {@code ChunkPos.asLong}:
     * {@code x} occupies the low 32 bits and {@code z} the high 32 bits.
     */
    public static long chunkKey(long sectionKey) {
        return ((long) x(sectionKey) & CHUNK_COORD_MASK)
                | (((long) z(sectionKey) & CHUNK_COORD_MASK) << 32);
    }
}
