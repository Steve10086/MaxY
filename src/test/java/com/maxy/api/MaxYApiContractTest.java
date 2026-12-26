package com.maxy.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionRangeSet;

/**
 * Pure-Java contract tests for MaxY's public {@code com.maxy.api} surface (1.1 requirement #6).
 * Minecraft-bound registration tests live in {@code MaxYApiContractGameTests}.
 */
final class MaxYApiContractTest {
    @Test
    void maxFullEvaluationNoiseHeightConstantIsUnchanged() {
        assertEquals(2048, MaxYApi.MAX_FULL_EVALUATION_NOISE_HEIGHT);
    }

    @Test
    void columnNoiseWindowRangeRecordPreservesBounds() {
        ColumnNoiseWindow.Range range = new ColumnNoiseWindow.Range(-64, 319);
        assertEquals(-64, range.minY());
        assertEquals(319, range.maxY());
    }

    @Test
    void sectionRangeSetSupportsLazyAirContract() {
        SectionRangeSet air = new SectionRangeSet(10, 100_000);
        assertTrue(air.contains(10));
        assertTrue(air.contains(99_999));
        assertFalse(air.contains(9));
        assertFalse(air.contains(100_000));
        air.remove(500);
        assertFalse(air.contains(500));
        air.add(5);
        assertTrue(air.contains(5));
    }
}
