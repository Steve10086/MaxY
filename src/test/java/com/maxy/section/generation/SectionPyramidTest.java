package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

class SectionPyramidTest {
    @Test
    void stepsMustBeInAscendingStatusOrder() {
        SectionStep surface = step(SectionStatus.SURFACE);
        SectionStep noise = step(SectionStatus.NOISE);

        assertThrows(IllegalArgumentException.class, () -> new SectionPyramid(List.of(surface, noise)));
    }

    @Test
    void stepsThroughTargetIsImmutableAndOrdered() {
        SectionPyramid pyramid = new SectionPyramid(List.of(
                step(SectionStatus.NOISE),
                step(SectionStatus.SURFACE),
                step(SectionStatus.CARVERS)));

        List<SectionStep> steps = pyramid.stepsThrough(SectionStatus.SURFACE);

        assertEquals(List.of(SectionStatus.NOISE, SectionStatus.SURFACE),
                steps.stream().map(SectionStep::targetStatus).toList());
        assertEquals(3, pyramid.steps().size());
        assertTrue(pyramid.steps().size() > steps.size());
    }

    @Test
    void emptyStatusCannotBeAStep() {
        assertThrows(IllegalArgumentException.class, () -> step(SectionStatus.EMPTY));
    }

    @Test
    void radiusRejectsNegativeValues() {
        assertThrows(IllegalArgumentException.class, () -> new SectionGenerationRadius(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new SectionGenerationRadius(0, -1));
    }

    @Test
    void radiusVolumeMatchesThreeDimensionalWindow() {
        assertEquals(27, new SectionGenerationRadius(1, 1).volume());
        assertEquals(125, new SectionGenerationRadius(2, 2).volume());
        assertEquals(1, SectionGenerationRadius.NONE.volume());
    }

    private static SectionStep step(SectionStatus status) {
        SectionDependency dependency = new SectionDependency(
                SectionStatus.STRUCTURE_STARTS,
                new SectionGenerationRadius(1, 1));
        return new SectionStep(
                status,
                List.of(dependency),
                List.of(dependency),
                new SectionGenerationRadius(0, 0),
                SectionPyramidTest::noop);
    }

    private static CompletableFuture<SectionAccess> noop(
            SectionGenerationContext context,
            SectionAccess access) {
        return CompletableFuture.completedFuture(access);
    }
}
