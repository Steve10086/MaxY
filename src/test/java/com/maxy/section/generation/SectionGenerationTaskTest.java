package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

class SectionGenerationTaskTest {
    @Test
    void dependencyWindowIsBoundedInThreeDimensions() {
        SectionGenerationTask task = new SectionGenerationTask(pyramid());
        long center = 1L;

        SectionGenerationTask.GenerationPlan plan = task.plan(center, SectionStatus.FEATURES);

        assertEquals(4, plan.stepCount());
        assertEquals(27, plan.dependencyCount());
        assertTrue(plan.dependencyCount() < 64 * 64 * 64);
    }

    @Test
    void targetStagePlanContainsOnlyStagesThroughTarget() {
        SectionGenerationTask task = new SectionGenerationTask(pyramid());

        SectionGenerationTask.GenerationPlan plan = task.plan(1L, SectionStatus.SURFACE);

        assertEquals(
                List.of(SectionStatus.NOISE, SectionStatus.SURFACE),
                plan.steps().stream().map(SectionStep::targetStatus).toList());
    }

    @Test
    void dependencyWindowUsesAccumulatedRadius() {
        SectionGenerationTask task = new SectionGenerationTask(pyramid());
        long center = 1L;

        SectionGenerationTask.GenerationPlan near = task.plan(center, SectionStatus.NOISE);
        SectionGenerationTask.GenerationPlan far = task.plan(center, SectionStatus.FEATURES);

        assertEquals(27, near.dependencyCount());
        assertEquals(27, far.dependencyCount());
    }

    @Test
    void planIsDeterministicForTheSameInput() {
        SectionGenerationTask task = new SectionGenerationTask(pyramid());
        long center = 7L;

        SectionGenerationTask.GenerationPlan first = task.plan(center, SectionStatus.FEATURES);
        SectionGenerationTask.GenerationPlan second = task.plan(center, SectionStatus.FEATURES);

        assertEquals(first.steps(), second.steps());
        assertEquals(first.dependencyPositions(), second.dependencyPositions());
    }

    private static SectionPyramid pyramid() {
        SectionGenerationRadius radius = new SectionGenerationRadius(1, 1);
        List<SectionDependency> dependencies = List.of(
                new SectionDependency(SectionStatus.STRUCTURE_STARTS, radius));
        return new SectionPyramid(List.of(
                step(SectionStatus.NOISE, dependencies, radius),
                step(SectionStatus.SURFACE, dependencies, radius),
                step(SectionStatus.CARVERS, dependencies, radius),
                step(SectionStatus.FEATURES, dependencies, radius)));
    }

    private static SectionStep step(
            SectionStatus status,
            List<SectionDependency> dependencies,
            SectionGenerationRadius radius) {
        return new SectionStep(
                status,
                dependencies,
                dependencies,
                radius,
                SectionGenerationTaskTest::noopTask);
    }

    private static CompletableFuture<SectionAccess> noopTask(
            SectionGenerationContext context,
            SectionAccess access) {
        return CompletableFuture.completedFuture(access);
    }
}
