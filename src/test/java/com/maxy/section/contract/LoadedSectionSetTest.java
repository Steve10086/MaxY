package com.maxy.section.contract;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.maxy.section.SectionPosKey;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadedSectionSetTest {
    private static final long POS = SectionPosKey.asLong(1, 2, 3);

    @Test
    void copiesSourceSetAndDoesNotExposeColumnWideApi() {
        LongOpenHashSet source = new LongOpenHashSet();
        source.add(POS);
        LoadedSectionSet set = LoadedSectionSet.of(source);
        source.add(SectionPosKey.asLong(4, 5, 6));

        assertEquals(1, set.size());
        assertTrue(set.contains(POS));
        assertFalse(set.contains(SectionPosKey.asLong(4, 5, 6)));

        Set<String> forbidden = Set.of("getSections", "getSectionsCount", "getMinSection", "getMaxSection");
        List<String> found = new ArrayList<>();
        for (var method : LoadedSectionSet.class.getMethods()) {
            if (forbidden.contains(method.getName())) {
                found.add(method.getName());
            }
        }
        assertTrue(found.isEmpty(), "LoadedSectionSet must not expose column-wide methods: " + found);
    }

    @Test
    void iteratesAndFiltersLoadedSections() {
        long second = SectionPosKey.asLong(4, 5, 6);
        LoadedSectionSet set = LoadedSectionSet.builder().add(POS).add(second).build();
        List<Long> visited = new ArrayList<>();
        set.forEach(visited::add);

        assertEquals(2, visited.size());
        assertTrue(visited.contains(POS));
        assertTrue(visited.contains(second));

        LoadedSectionSet filtered = set.filter(pos -> pos == POS);
        assertEquals(1, filtered.size());
        assertTrue(filtered.contains(POS));
    }

    @Test
    void requireLoadedThrowsForUnloadedSection() {
        LoadedSectionSet set = LoadedSectionSet.of(POS);
        SectionContractViolationException exception = assertThrows(
                SectionContractViolationException.class,
                () -> set.requireLoaded(SectionPosKey.asLong(7, 8, 9), "test.requireLoaded"));

        assertTrue(exception.getMessage().contains("test.requireLoaded"));
        assertTrue(exception.getMessage().contains("(7, 8, 9)"));
    }

    @Test
    void emptySetHasNoPositions() {
        assertTrue(LoadedSectionSet.empty().isEmpty());
        assertEquals(0, LoadedSectionSet.empty().size());
    }
}
