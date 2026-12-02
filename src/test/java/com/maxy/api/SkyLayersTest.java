package com.maxy.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SkyLayersTest {
    @Test
    void defaultIsDarkBelowSixtyFour() {
        SkyLayers layers = SkyLayers.DEFAULT;
        assertTrue(layers.dark(3));
        assertFalse(layers.dark(4));
        assertEquals(0, layers.defaultLight(-20));
        assertEquals(15, layers.defaultLight(4));
        assertEquals(3, layers.topSection(0, -4, 20));
        assertEquals(-4, layers.bottomSection(0, -4, 20));
    }

    @Test
    void layersAreWhateverTheWorldSets() {
        // Dark [-200, 100) and [300, 500), blocks: sections by their bottom block.
        SkyLayers layers = SkyLayers.of(-200, 100, 300, 500);
        assertEquals(2, layers.count());
        assertFalse(layers.dark(-14));
        assertTrue(layers.dark(-12));
        assertTrue(layers.dark(6));
        assertFalse(layers.dark(7));
        assertFalse(layers.dark(18));
        assertTrue(layers.dark(19));
        assertTrue(layers.dark(31));
        assertFalse(layers.dark(32));
        // From the highest layer down, clamped to the level's sections.
        assertEquals(31, layers.topSection(0, -30, 60));
        assertEquals(19, layers.bottomSection(0, -30, 60));
        assertEquals(6, layers.topSection(1, -30, 60));
        assertEquals(-12, layers.bottomSection(1, -30, 60));
        assertEquals(10, layers.topSection(0, -30, 11));
        assertEquals(Integer.MIN_VALUE, layers.topSection(1, 7, 60));
    }

    @Test
    void noneIsAlwaysBright() {
        assertEquals(0, SkyLayers.none().count());
        assertFalse(SkyLayers.none().dark(-100));
    }

    @Test
    void rejectsBadRanges() {
        assertThrows(IllegalArgumentException.class, () -> SkyLayers.of(0));
        assertThrows(IllegalArgumentException.class, () -> SkyLayers.of(10, 10));
        assertThrows(IllegalArgumentException.class, () -> SkyLayers.of(0, 100, 50, 200));
    }
}
