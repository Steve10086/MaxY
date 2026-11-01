package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SectionPosKeyTest {
    private static final int[][] ROUND_TRIP_SAMPLES = {
            {0, 0, 0},
            {1, 2, 3},
            {-1, -2, -3},
            {-2097152, -524288, -2097152},
            {2097151, 524287, 2097151},
            {123456, -7890, -654321},
            {-1, 524287, 1}
    };

    @Test
    void roundTripsPositiveAndNegativeCoordinates() {
        for (int[] sample : ROUND_TRIP_SAMPLES) {
            long key = SectionPosKey.asLong(sample[0], sample[1], sample[2]);

            assertEquals(sample[0], SectionPosKey.x(key), () -> "x for " + sample[0] + "," + sample[1] + "," + sample[2]);
            assertEquals(sample[1], SectionPosKey.y(key), () -> "y for " + sample[0] + "," + sample[1] + "," + sample[2]);
            assertEquals(sample[2], SectionPosKey.z(key), () -> "z for " + sample[0] + "," + sample[1] + "," + sample[2]);
        }
    }

    @Test
    void bitLayoutMatchesSectionPos() {
        long key = SectionPosKey.asLong(1, 2, 3);

        assertEquals(4398049656834L, key);
        assertEquals(1L, (key >>> 42) & 0x3FFFFFL);
        assertEquals(2L, key & 0xFFFFFL);
        assertEquals(3L, (key >>> 20) & 0x3FFFFFL);

        long negative = SectionPosKey.asLong(-1, -1, -1);
        assertEquals(0x3FFFFFL, (negative >>> 42) & 0x3FFFFFL);
        assertEquals(0xFFFFFL, negative & 0xFFFFFL);
        assertEquals(0x3FFFFFL, (negative >>> 20) & 0x3FFFFFL);
    }

    @Test
    void sectionKeyDelegatesToAsLong() {
        for (int[] sample : ROUND_TRIP_SAMPLES) {
            assertEquals(
                    SectionPosKey.asLong(sample[0], sample[1], sample[2]),
                    SectionPosKey.sectionKey(sample[0], sample[1], sample[2]));
        }
    }

    @Test
    void offsetPreservesSignsAndCoordinates() {
        long origin = SectionPosKey.asLong(-1, 0, 1);

        long offset = SectionPosKey.offset(origin, 0, -1, -1);
        assertEquals(-1, SectionPosKey.x(offset));
        assertEquals(-1, SectionPosKey.y(offset));
        assertEquals(0, SectionPosKey.z(offset));

        long back = SectionPosKey.offset(offset, 1, 1, 2);
        assertEquals(0, SectionPosKey.x(back));
        assertEquals(0, SectionPosKey.y(back));
        assertEquals(2, SectionPosKey.z(back));

        assertEquals(origin, SectionPosKey.offset(origin, 0, 0, 0));
    }

    @Test
    void chebyshevAndManhattanDistances() {
        long origin = SectionPosKey.asLong(0, 0, 0);
        long target = SectionPosKey.asLong(-3, 4, -2);

        assertEquals(4, SectionPosKey.chebyshevDistance(origin, target));
        assertEquals(4, SectionPosKey.chebyshevDistance(target, origin));
        assertEquals(9, SectionPosKey.manhattanDistance(origin, target));
        assertEquals(9, SectionPosKey.manhattanDistance(target, origin));
        assertEquals(0, SectionPosKey.chebyshevDistance(target, target));
        assertEquals(0, SectionPosKey.manhattanDistance(target, target));
    }

    @Test
    void chunkKeyMatchesChunkPosLayout() {
        long positive = SectionPosKey.chunkKey(SectionPosKey.asLong(3, 4, 7));
        assertEquals(3, (int) positive);
        assertEquals(7, (int) (positive >> 32));
        assertEquals(((long) 7 & 0xFFFFFFFFL) << 32 | (3L & 0xFFFFFFFFL), positive);

        long negative = SectionPosKey.chunkKey(SectionPosKey.asLong(-1, 5, -2));
        assertEquals(-1, (int) negative);
        assertEquals(-2, (int) (negative >> 32));
        assertEquals(((long) -2 & 0xFFFFFFFFL) << 32 | (-1L & 0xFFFFFFFFL), negative);
    }

    @Test
    void chunkKeyIgnoresSectionY() {
        long below = SectionPosKey.chunkKey(SectionPosKey.asLong(-5, -100, 12));
        long above = SectionPosKey.chunkKey(SectionPosKey.asLong(-5, 100, 12));

        assertEquals(below, above);
    }
}
