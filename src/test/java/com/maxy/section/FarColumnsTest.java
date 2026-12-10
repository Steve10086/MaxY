package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.maxy.section.FarColumns.Kind;
import com.maxy.section.FarColumns.Segment;

class FarColumnsTest {
    /** Ground to 40, water to 63, an island at 130..150. */
    /** Ground to 40, water to 63, an island at 130..150. */
    private static final FarColumns.Sampler LAYERED = y -> y < 40 || y >= 130 && y < 150 ? Kind.SOLID
            : y < 63 ? Kind.FLUID : Kind.AIR;

    @Test
    void surfaceSectionsHoldTheirContentsAndTheRestFollowTheDeclaration() {
        // Section 2 (32..48) is surface and 3.. are air: everything under it is solid, the water above it is cut.
        assertEquals(List.of(
                new Segment(0, 40, Kind.SOLID),
                new Segment(40, 48, Kind.FLUID),
                new Segment(48, 256, Kind.AIR)),
                FarColumns.segments(0, 256, new int[] {2}, new SectionRangeSet(3, 16), LAYERED));
        // The island's sections are surface and the gap below it air: it floats.
        SectionRangeSet air = new SectionRangeSet(4, 10);
        air.remove(8);
        air.remove(9);
        assertEquals(List.of(
                new Segment(0, 40, Kind.SOLID),
                new Segment(40, 63, Kind.FLUID),
                new Segment(63, 130, Kind.AIR),
                new Segment(130, 150, Kind.SOLID),
                new Segment(150, 160, Kind.AIR)),
                FarColumns.segments(0, 160, new int[] {2, 3, 8, 9}, air, LAYERED));
    }

    @Test
    void aTallWorldCostsNothingExtra() {
        int sections = 1 << 26;
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            SectionRangeSet air = new SectionRangeSet(3, sections);
            assertEquals(3, FarColumns.segments(0, sections << 4, new int[] {2}, air, LAYERED).size());
            assertEquals(sections - 3, air.size());
        });
    }

    @Test
    void heightsFindTheTopAndTheBedBetweenTwoSamples() {
        assertArrayEquals(new int[] {150, 150}, FarColumns.heights(-64, 256, LAYERED));
        assertArrayEquals(new int[] {40, 63}, FarColumns.heights(-64, 128, LAYERED));
        for (int top = -63; top <= 256; top++) {
            int height = top;
            assertArrayEquals(new int[] {height, height},
                    FarColumns.heights(-64, 256, y -> y < height ? Kind.SOLID : Kind.AIR));
        }
        assertArrayEquals(new int[] {-64, -64}, FarColumns.heights(-64, 256, y -> Kind.AIR));
    }

    @Test
    void aColumnSharesItsNeighboursRange() {
        // The middle column is under an island at 230; one corner sees the ground at 70.
        int[][] heights = new int[16][];
        java.util.Arrays.fill(heights, new int[] {230, 230});
        heights[0] = new int[] {60, 70};
        int[][] ranges = FarColumns.around(heights, 4);
        assertArrayEquals(new int[] {60, 230}, ranges[5]);
        assertArrayEquals(new int[] {230, 230}, ranges[10]);
    }

    @Test
    void rangeSetActsAsASet() {
        SectionRangeSet set = new SectionRangeSet(3, 6);
        assertTrue(set.remove(4));
        assertFalse(set.remove(4));
        assertTrue(set.add(-1));
        assertTrue(set.contains(-1) && set.contains(3) && !set.contains(4) && !set.contains(6));
        assertArrayEquals(new int[] {3, 5, -1}, set.toIntArray());
        set.removeIf((int y) -> y != 5);
        assertArrayEquals(new int[] {5}, set.toIntArray());
        set.clear();
        assertTrue(set.isEmpty());
    }

    @Test
    void blendMovesMatchingBoundariesAndKeepsUnlikeColumnsApart() {
        List<Segment> low = List.of(new Segment(0, 10, Kind.SOLID), new Segment(10, 64, Kind.AIR));
        List<Segment> high = List.of(new Segment(0, 20, Kind.SOLID), new Segment(20, 64, Kind.AIR));
        assertEquals(List.of(new Segment(0, 15, Kind.SOLID), new Segment(15, 64, Kind.AIR)),
                FarColumns.blend(low, high, 0.5));
        List<Segment> empty = List.of(new Segment(0, 64, Kind.AIR));
        assertEquals(empty, FarColumns.blend(low, empty, 0.5));
        assertEquals(low, FarColumns.blend(low, empty, 0.25));
    }
}
