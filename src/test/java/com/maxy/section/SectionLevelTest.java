package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class SectionLevelTest {
    private static final Map<SectionStatus, Integer> EXPECTED_LEVELS = Map.ofEntries(
            Map.entry(SectionStatus.EMPTY, 44),
            Map.entry(SectionStatus.STRUCTURE_STARTS, 44),
            Map.entry(SectionStatus.STRUCTURE_REFERENCES, 36),
            Map.entry(SectionStatus.BIOMES, 36),
            Map.entry(SectionStatus.NOISE, 35),
            Map.entry(SectionStatus.SURFACE, 35),
            Map.entry(SectionStatus.CARVERS, 35),
            Map.entry(SectionStatus.FEATURES, 34),
            Map.entry(SectionStatus.INITIALIZE_LIGHT, 34),
            Map.entry(SectionStatus.LIGHT, 33),
            Map.entry(SectionStatus.SPAWN, 33),
            Map.entry(SectionStatus.FULL, 33));

    @Test
    void constantsMirrorChunkLevelContract() {
        assertEquals(33, SectionLevel.FULL_SECTION_LEVEL);
        assertEquals(32, SectionLevel.BLOCK_TICKING_LEVEL);
        assertEquals(31, SectionLevel.ENTITY_TICKING_LEVEL);
        assertEquals(11, SectionLevel.RADIUS_AROUND_FULL_SECTION);
        assertEquals(44, SectionLevel.MAX_LEVEL);
        assertTrue(SectionLevel.MAX_LEVEL < 254);
    }

    @Test
    void byStatusLocksTheExpectedLevels() {
        for (SectionStatus status : SectionStatus.getStatusList()) {
            assertEquals(EXPECTED_LEVELS.get(status), SectionLevel.byStatus(status), () -> status.getName());
        }
    }

    @Test
    void generationStatusHandlesBoundaries() {
        assertSame(SectionStatus.FULL, SectionLevel.generationStatus(0));
        assertSame(SectionStatus.FULL, SectionLevel.generationStatus(32));
        assertSame(SectionStatus.FULL, SectionLevel.generationStatus(33));
        assertSame(SectionStatus.INITIALIZE_LIGHT, SectionLevel.generationStatus(34));
        assertSame(SectionStatus.CARVERS, SectionLevel.generationStatus(35));
        assertSame(SectionStatus.BIOMES, SectionLevel.generationStatus(36));
        assertSame(SectionStatus.STRUCTURE_STARTS, SectionLevel.generationStatus(37));
        assertSame(SectionStatus.STRUCTURE_STARTS, SectionLevel.generationStatus(38));
        assertSame(SectionStatus.STRUCTURE_STARTS, SectionLevel.generationStatus(44));
        assertSame(SectionStatus.EMPTY, SectionLevel.generationStatus(45));
        assertSame(SectionStatus.EMPTY, SectionLevel.generationStatus(Integer.MAX_VALUE));
    }

    @Test
    void getStatusAroundFullSectionUsesFallbackBeyondRadius() {
        assertSame(SectionStatus.FULL, SectionLevel.getStatusAroundFullSection(0, SectionStatus.EMPTY));
        assertSame(SectionStatus.FULL, SectionLevel.getStatusAroundFullSection(-5, SectionStatus.EMPTY));
        assertSame(SectionStatus.INITIALIZE_LIGHT, SectionLevel.getStatusAroundFullSection(1, SectionStatus.EMPTY));
        assertSame(SectionStatus.CARVERS, SectionLevel.getStatusAroundFullSection(2, SectionStatus.EMPTY));
        assertSame(SectionStatus.BIOMES, SectionLevel.getStatusAroundFullSection(3, SectionStatus.EMPTY));
        assertSame(SectionStatus.STRUCTURE_STARTS, SectionLevel.getStatusAroundFullSection(4, SectionStatus.EMPTY));
        assertSame(SectionStatus.STRUCTURE_STARTS, SectionLevel.getStatusAroundFullSection(5, SectionStatus.EMPTY));
        assertSame(SectionStatus.STRUCTURE_STARTS, SectionLevel.getStatusAroundFullSection(11, SectionStatus.EMPTY));
        assertSame(SectionStatus.EMPTY, SectionLevel.getStatusAroundFullSection(12, SectionStatus.EMPTY));
        assertSame(SectionStatus.NOISE, SectionLevel.getStatusAroundFullSection(12, SectionStatus.NOISE));
    }

    @Test
    void fullStatusHandlesBoundaries() {
        assertSame(FullSectionStatus.ENTITY_TICKING, SectionLevel.fullStatus(0));
        assertSame(FullSectionStatus.ENTITY_TICKING, SectionLevel.fullStatus(30));
        assertSame(FullSectionStatus.ENTITY_TICKING, SectionLevel.fullStatus(31));
        assertSame(FullSectionStatus.BLOCK_TICKING, SectionLevel.fullStatus(32));
        assertSame(FullSectionStatus.FULL, SectionLevel.fullStatus(33));
        assertSame(FullSectionStatus.INACCESSIBLE, SectionLevel.fullStatus(34));
        assertSame(FullSectionStatus.INACCESSIBLE, SectionLevel.fullStatus(44));
        assertSame(FullSectionStatus.INACCESSIBLE, SectionLevel.fullStatus(45));
    }

    @Test
    void byFullStatusMapsToLevels() {
        assertEquals(44, SectionLevel.byStatus(FullSectionStatus.INACCESSIBLE));
        assertEquals(33, SectionLevel.byStatus(FullSectionStatus.FULL));
        assertEquals(32, SectionLevel.byStatus(FullSectionStatus.BLOCK_TICKING));
        assertEquals(31, SectionLevel.byStatus(FullSectionStatus.ENTITY_TICKING));
    }

    @Test
    void tickingAndLoadedPredicatesHandleBoundaries() {
        assertTrue(SectionLevel.isEntityTicking(0));
        assertTrue(SectionLevel.isEntityTicking(31));
        assertFalse(SectionLevel.isEntityTicking(32));

        assertTrue(SectionLevel.isBlockTicking(31));
        assertTrue(SectionLevel.isBlockTicking(32));
        assertFalse(SectionLevel.isBlockTicking(33));

        assertTrue(SectionLevel.isLoaded(33));
        assertTrue(SectionLevel.isLoaded(44));
        assertFalse(SectionLevel.isLoaded(45));
    }
}
