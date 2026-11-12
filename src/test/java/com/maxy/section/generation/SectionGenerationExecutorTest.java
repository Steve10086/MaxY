package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

class SectionGenerationExecutorTest {
    @Test
    void executesOnlyStagesAfterCurrentStatusInOrder() {
        List<SectionStatus> called = new ArrayList<>();
        SectionGenerationExecutor executor = new SectionGenerationExecutor(pyramid(called));

        SectionGenerationExecutor.SectionGenerationResult result = executor.execute(
                1L,
                SectionStatus.NOISE,
                SectionStatus.FEATURES,
                null,
                (step, section, access) -> new TestContext(section));

        assertEquals(List.of(SectionStatus.SURFACE, SectionStatus.CARVERS, SectionStatus.FEATURES), called);
        assertEquals(List.of(SectionStatus.SURFACE, SectionStatus.CARVERS, SectionStatus.FEATURES),
                result.completedStatuses());
        assertTrue(result.completedTarget());
        assertEquals(27, result.dependencyPositions().size());
    }

    @Test
    void currentStatusAtTargetDoesNotExecuteStages() {
        List<SectionStatus> called = new ArrayList<>();
        SectionGenerationExecutor executor = new SectionGenerationExecutor(pyramid(called));

        SectionGenerationExecutor.SectionGenerationResult result = executor.execute(
                1L,
                SectionStatus.CARVERS,
                SectionStatus.CARVERS,
                null,
                (step, section, access) -> new TestContext(section));

        assertTrue(called.isEmpty());
        assertTrue(result.completedStatuses().isEmpty());
        assertTrue(result.completedTarget());
    }

    @Test
    void emptyAccessStillRunsEveryStage() {
        List<SectionStatus> called = new ArrayList<>();
        SectionGenerationExecutor executor = new SectionGenerationExecutor(pyramid(called));

        SectionGenerationExecutor.SectionGenerationResult result = executor.execute(
                1L,
                SectionStatus.EMPTY,
                SectionStatus.FEATURES,
                null,
                (step, section, access) -> new TestContext(section));

        assertEquals(List.of(
                SectionStatus.NOISE,
                SectionStatus.SURFACE,
                SectionStatus.CARVERS,
                SectionStatus.FEATURES), called);
        assertTrue(result.access() == null);
        assertTrue(result.completedTarget());
    }

    @Test
    void targetBeforeCurrentStatusIsRejected() {
        SectionGenerationExecutor executor = new SectionGenerationExecutor(pyramid(new ArrayList<>()));

        assertThrows(IllegalArgumentException.class, () -> executor.execute(
                1L,
                SectionStatus.FEATURES,
                SectionStatus.NOISE,
                null,
                (step, section, access) -> new TestContext(section)));
    }

    @Test
    void deferralStopsThePlanWithoutCompletingTheStage() {
        List<SectionStatus> called = new ArrayList<>();
        SectionGenerationRadius radius = new SectionGenerationRadius(1, 1);
        List<SectionDependency> dependencies = List.of(
                new SectionDependency(SectionStatus.STRUCTURE_STARTS, radius));
        SectionPyramid pyramid = new SectionPyramid(List.of(
                step(SectionStatus.NOISE, dependencies, called),
                new SectionStep(
                        SectionStatus.SURFACE,
                        dependencies,
                        dependencies,
                        new SectionGenerationRadius(0, 0),
                        (context, access) -> {
                            called.add(SectionStatus.SURFACE);
                            throw new SectionGenerationDeferralException(
                                    SectionStatus.SURFACE,
                                    "waiting for test data",
                                    2);
                        }),
                step(SectionStatus.CARVERS, dependencies, called)));
        SectionGenerationExecutor executor = new SectionGenerationExecutor(pyramid);

        SectionGenerationExecutor.SectionGenerationResult result = executor.execute(
                1L,
                SectionStatus.EMPTY,
                SectionStatus.CARVERS,
                null,
                (step, section, access) -> new TestContext(section));

        assertEquals(List.of(SectionStatus.NOISE, SectionStatus.SURFACE), called);
        assertEquals(List.of(SectionStatus.NOISE), result.completedStatuses());
        assertFalse(result.completedTarget());
        assertTrue(result.deferred());
        assertEquals(SectionStatus.SURFACE, result.deferredStatus());
        assertEquals("waiting for test data", result.deferralReason());
        assertEquals(2, result.deferredDependencyCount());
    }

    @Test
    void successfulExecutionReportsNoDeferral() {
        SectionGenerationExecutor executor = new SectionGenerationExecutor(pyramid(new ArrayList<>()));

        SectionGenerationExecutor.SectionGenerationResult result = executor.execute(
                1L,
                SectionStatus.EMPTY,
                SectionStatus.FEATURES,
                null,
                (step, section, access) -> new TestContext(section));

        assertFalse(result.deferred());
        assertNull(result.deferredStatus());
        assertNull(result.deferralReason());
        assertEquals(0, result.deferredDependencyCount());
    }

    private static SectionPyramid pyramid(List<SectionStatus> called) {
        SectionGenerationRadius radius = new SectionGenerationRadius(1, 1);
        List<SectionDependency> dependencies = List.of(
                new SectionDependency(SectionStatus.STRUCTURE_STARTS, radius));
        return new SectionPyramid(List.of(
                step(SectionStatus.NOISE, dependencies, called),
                step(SectionStatus.SURFACE, dependencies, called),
                step(SectionStatus.CARVERS, dependencies, called),
                step(SectionStatus.FEATURES, dependencies, called)));
    }

    private static SectionStep step(
            SectionStatus status,
            List<SectionDependency> dependencies,
            List<SectionStatus> called) {
        return new SectionStep(
                status,
                dependencies,
                dependencies,
                new SectionGenerationRadius(0, 0),
                (context, access) -> {
                    called.add(status);
                    return CompletableFuture.completedFuture(access);
                });
    }

    private static final class TestContext implements SectionGenerationContext {
        private final ColumnGenerationContext column = new ColumnGenerationContext(1L);
        private final long sectionPos;

        private TestContext(long sectionPos) {
            this.sectionPos = sectionPos;
        }

        @Override
        public long sectionPos() {
            return this.sectionPos;
        }

        @Override
        public SectionAccess access() {
            return null;
        }

        @Override
        public ColumnGenerationContext column() {
            return this.column;
        }

        @Override
        public <T> T deferred(long key, java.util.function.Supplier<T> supplier) {
            return supplier.get();
        }
    }
}
