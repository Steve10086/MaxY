package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class SectionStatusTest {
    private static final SectionStatus[] EXPECTED_ORDER = {
            SectionStatus.EMPTY,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_REFERENCES,
            SectionStatus.BIOMES,
            SectionStatus.NOISE,
            SectionStatus.SURFACE,
            SectionStatus.CARVERS,
            SectionStatus.FEATURES,
            SectionStatus.INITIALIZE_LIGHT,
            SectionStatus.LIGHT,
            SectionStatus.SPAWN,
            SectionStatus.FULL
    };

    @Test
    void indicesAndOrderMatchChunkStatus() {
        assertEquals(12, SectionStatus.values().length);
        assertEquals(List.of(EXPECTED_ORDER), SectionStatus.getStatusList());

        for (int i = 0; i < EXPECTED_ORDER.length; i++) {
            assertEquals(i, EXPECTED_ORDER[i].getIndex());
            assertSame(EXPECTED_ORDER[i], SectionStatus.getStatusList().get(i));
        }
    }

    @Test
    void parentsFormTheVanillaChain() {
        assertSame(SectionStatus.EMPTY, SectionStatus.EMPTY.getParent());
        assertSame(SectionStatus.EMPTY, SectionStatus.STRUCTURE_STARTS.getParent());
        assertSame(SectionStatus.STRUCTURE_STARTS, SectionStatus.STRUCTURE_REFERENCES.getParent());
        assertSame(SectionStatus.STRUCTURE_REFERENCES, SectionStatus.BIOMES.getParent());
        assertSame(SectionStatus.BIOMES, SectionStatus.NOISE.getParent());
        assertSame(SectionStatus.NOISE, SectionStatus.SURFACE.getParent());
        assertSame(SectionStatus.SURFACE, SectionStatus.CARVERS.getParent());
        assertSame(SectionStatus.CARVERS, SectionStatus.FEATURES.getParent());
        assertSame(SectionStatus.FEATURES, SectionStatus.INITIALIZE_LIGHT.getParent());
        assertSame(SectionStatus.INITIALIZE_LIGHT, SectionStatus.LIGHT.getParent());
        assertSame(SectionStatus.LIGHT, SectionStatus.SPAWN.getParent());
        assertSame(SectionStatus.SPAWN, SectionStatus.FULL.getParent());
    }

    @Test
    void isOrAfterAndIsBeforeFollowIndices() {
        for (SectionStatus first : EXPECTED_ORDER) {
            for (SectionStatus second : EXPECTED_ORDER) {
                assertEquals(first.getIndex() >= second.getIndex(), first.isOrAfter(second));
                assertEquals(first.getIndex() < second.getIndex(), first.isBefore(second));
            }
        }

        assertTrue(SectionStatus.FULL.isOrAfter(SectionStatus.FULL));
        assertTrue(SectionStatus.FULL.isOrAfter(SectionStatus.EMPTY));
        assertFalse(SectionStatus.EMPTY.isOrAfter(SectionStatus.FULL));
        assertTrue(SectionStatus.EMPTY.isBefore(SectionStatus.STRUCTURE_STARTS));
        assertFalse(SectionStatus.FULL.isBefore(SectionStatus.SPAWN));
    }

    @Test
    void byNameResolvesBareAndNamespacedNames() {
        for (SectionStatus status : EXPECTED_ORDER) {
            assertSame(status, SectionStatus.byName(status.getName()));
            assertSame(status, SectionStatus.byName("minecraft:" + status.getName()));
        }

        assertSame(SectionStatus.STRUCTURE_STARTS, SectionStatus.byName("structure_starts"));
        assertSame(SectionStatus.FULL, SectionStatus.byName("full"));
        assertNull(SectionStatus.byName("unknown"));
        assertNull(SectionStatus.byName(""));
        assertNull(SectionStatus.byName(null));
    }

    @Test
    void namesMatchChunkStatusIds() {
        assertEquals("empty", SectionStatus.EMPTY.getName());
        assertEquals("structure_starts", SectionStatus.STRUCTURE_STARTS.getName());
        assertEquals("structure_references", SectionStatus.STRUCTURE_REFERENCES.getName());
        assertEquals("biomes", SectionStatus.BIOMES.getName());
        assertEquals("noise", SectionStatus.NOISE.getName());
        assertEquals("surface", SectionStatus.SURFACE.getName());
        assertEquals("carvers", SectionStatus.CARVERS.getName());
        assertEquals("features", SectionStatus.FEATURES.getName());
        assertEquals("initialize_light", SectionStatus.INITIALIZE_LIGHT.getName());
        assertEquals("light", SectionStatus.LIGHT.getName());
        assertEquals("spawn", SectionStatus.SPAWN.getName());
        assertEquals("full", SectionStatus.FULL.getName());
    }

    @Test
    void statusListIsImmutable() {
        List<SectionStatus> statuses = SectionStatus.getStatusList();

        assertThrows(UnsupportedOperationException.class, () -> statuses.add(SectionStatus.EMPTY));
        assertThrows(UnsupportedOperationException.class, () -> statuses.set(0, SectionStatus.FULL));
        assertThrows(UnsupportedOperationException.class, statuses::clear);
    }
}
