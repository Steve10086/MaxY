package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

class SectionGenerationSchedulerTest {
    private static final long FIRST_TARGET = SectionPosKey.asLong(0, 0, 0);
    private static final long SECOND_TARGET = SectionPosKey.asLong(2, 0, 0);
    private static final long SHARED_DEPENDENCY = SectionPosKey.asLong(1, 0, 0);

    @Test
    void dependencyOrderingAndSharedDependencyDedup() {
        TestRunner runner = new TestRunner(run -> CompletableFuture.completedFuture(success(run)));
        RecordingPins pins = new RecordingPins();
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> first =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        CompletableFuture<SectionGenerationScheduler.RequestResult> second =
                scheduler.request(SECOND_TARGET, SectionStatus.FEATURES);

        scheduler.drain();

        assertTrue(first.isDone() && !first.isCompletedExceptionally());
        assertTrue(second.isDone() && !second.isCompletedExceptionally());
        assertEquals(SectionStatus.FEATURES, first.join().achievedStatus());
        assertEquals(SectionStatus.FEATURES, second.join().achievedStatus());

        assertEquals(1, runner.count(SHARED_DEPENDENCY, SectionStatus.CARVERS),
                "A shared dependency must be scheduled and run exactly once");
        assertEquals(1, runner.count(FIRST_TARGET, SectionStatus.FEATURES));
        assertEquals(1, runner.count(SECOND_TARGET, SectionStatus.FEATURES));

        int sharedRun = runner.firstIndex(SHARED_DEPENDENCY, SectionStatus.CARVERS);
        int firstTargetRun = runner.firstIndex(FIRST_TARGET, SectionStatus.FEATURES);
        int secondTargetRun = runner.firstIndex(SECOND_TARGET, SectionStatus.FEATURES);
        assertTrue(sharedRun >= 0 && sharedRun < firstTargetRun,
                "The shared CARVERS dependency must run before the first target");
        assertTrue(sharedRun >= 0 && sharedRun < secondTargetRun,
                "The shared CARVERS dependency must run before the second target");

        assertEquals(scheduler.completedTaskCount(), pins.columnPins,
                "Every completed task must release its column pin");
        assertEquals(pins.columnPins, pins.columnReleases);
        assertEquals(pins.sectionPins, pins.sectionReleases);
        assertEquals(0, scheduler.taskCount());
    }

    @Test
    void adjacentFeatureTargetsDoNotFormADependencyCycle() {
        long left = SectionPosKey.asLong(0, 0, 0);
        long right = SectionPosKey.asLong(1, 0, 0);
        TestRunner runner = new TestRunner(run -> CompletableFuture.completedFuture(success(run)));
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, new RecordingPins(), 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> leftRequest =
                scheduler.request(left, SectionStatus.FEATURES);
        CompletableFuture<SectionGenerationScheduler.RequestResult> rightRequest =
                scheduler.request(right, SectionStatus.FEATURES);
        scheduler.drain();

        assertTrue(leftRequest.isDone() && !leftRequest.isCompletedExceptionally());
        assertTrue(rightRequest.isDone() && !rightRequest.isCompletedExceptionally());
        assertEquals(SectionStatus.FEATURES, leftRequest.join().achievedStatus());
        assertEquals(SectionStatus.FEATURES, rightRequest.join().achievedStatus());
        assertEquals(0, scheduler.failedTaskCount(),
                "Adjacent FEATURES targets must not be cancelled by a dependency cycle");
    }

    @Test
    void targetWaitsForDependenciesBeforeRunning() {
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> held =
                new CompletableFuture<>();
        SectionGenerationRun[] heldRun = new SectionGenerationRun[1];
        Function<SectionGenerationRun, CompletableFuture<SectionGenerationExecutor.SectionGenerationResult>>
                behavior = run -> {
                    if (run.sectionPos() == SHARED_DEPENDENCY
                            && run.targetStatus() == SectionStatus.CARVERS) {
                        heldRun[0] = run;
                        return held;
                    }
                    return CompletableFuture.completedFuture(success(run));
                };
        TestRunner runner = new TestRunner(behavior);
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, new RecordingPins(), 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.drain();

        assertFalse(target.isDone(), "The target must wait for its held dependency");
        assertEquals(0, runner.count(FIRST_TARGET, SectionStatus.FEATURES),
                "The target must not run before its dependency is available");

        held.complete(success(heldRun[0]));
        scheduler.drain();

        assertTrue(target.isDone() && !target.isCompletedExceptionally());
        assertEquals(SectionStatus.FEATURES, target.join().achievedStatus());
        int heldIndex = runner.firstIndex(SHARED_DEPENDENCY, SectionStatus.CARVERS);
        int targetIndex = runner.firstIndex(FIRST_TARGET, SectionStatus.FEATURES);
        assertTrue(heldIndex >= 0 && heldIndex < targetIndex,
                "The held dependency must complete before the target runs");
    }

    @Test
    void deferredWorkRetriesAfterDependencyAvailability() {
        boolean[] available = new boolean[1];
        int[] attempts = new int[1];
        TestRunner runner = new TestRunner(run -> {
            attempts[0]++;
            if (!available[0]) {
                return CompletableFuture.completedFuture(deferred(run));
            }
            return CompletableFuture.completedFuture(success(run));
        });
        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                featureOnlyPyramid(),
                runner,
                new RecordingPins(),
                64,
                100,
                128,
                10_000);

        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.tick();

        assertEquals(1, attempts[0]);
        assertFalse(target.isDone(), "Deferred work must not complete the request");
        assertEquals(1, scheduler.deferredTaskCount());

        scheduler.tick();
        assertEquals(1, attempts[0], "The retry delay must prevent a busy retry loop");

        available[0] = true;
        scheduler.notifyDependencyAvailable(FIRST_TARGET);
        scheduler.tick();

        assertEquals(2, attempts[0]);
        assertTrue(target.isDone() && !target.isCompletedExceptionally());
        assertEquals(SectionStatus.FEATURES, target.join().achievedStatus());
        assertTrue(scheduler.deferralCount() >= 1);
        assertTrue(scheduler.retryCount() >= 1);
    }

    @Test
    void columnAvailabilityRetriesDeferredStructureWork() {
        boolean[] available = new boolean[1];
        int[] attempts = new int[1];
        TestRunner runner = new TestRunner(run -> {
            attempts[0]++;
            return CompletableFuture.completedFuture(
                    available[0] ? success(run) : deferred(run));
        });
        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                featureOnlyPyramid(),
                runner,
                new RecordingPins(),
                64,
                100,
                128,
                10_000);

        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.tick();
        assertEquals(1, attempts[0]);
        assertFalse(target.isDone());

        available[0] = true;
        long unrelatedColumn = SectionPosKey.chunkKey(SectionPosKey.asLong(16, 0, 16));
        scheduler.notifyColumnAvailable(unrelatedColumn);
        scheduler.tick();

        assertEquals(2, attempts[0]);
        assertTrue(target.isDone() && !target.isCompletedExceptionally());
    }

    @Test
    void cancellationCancelsPendingDependenciesAndReleasesPins() {
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> held =
                new CompletableFuture<>();
        TestRunner runner = new TestRunner(run ->
                run.targetStatus() == SectionStatus.FEATURES
                        ? held
                        : CompletableFuture.completedFuture(success(run)));
        RecordingPins pins = new RecordingPins();
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.drain();

        assertFalse(target.isDone());
        assertTrue(pins.sectionPins > 0, "Completed dependencies must be pinned while the target runs");
        assertTrue(scheduler.taskCount() > 1);

        assertEquals(scheduler.taskCount(), scheduler.cancel(FIRST_TARGET));
        assertTrue(target.isCancelled(), "Cancelling the source must cancel its request future");
        assertEquals(0, scheduler.taskCount());
        assertEquals(0, scheduler.dependencyCount());
        assertEquals(pins.columnPins, pins.columnReleases);
        assertEquals(pins.sectionPins, pins.sectionReleases);
    }

    @Test
    void cancellationDiscardsCancelledAndOrphanedDependencySections() {
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> held =
                new CompletableFuture<>();
        TestRunner runner = new TestRunner(run ->
                run.targetStatus() == SectionStatus.FEATURES
                        ? held
                        : CompletableFuture.completedFuture(success(run)));
        RecordingPins pins = new RecordingPins();
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.drain();

        assertFalse(target.isDone());
        assertTrue(pins.sectionPins > 0);
        assertTrue(scheduler.taskCount() > 1);

        assertTrue(scheduler.cancel(FIRST_TARGET) > 0);
        assertTrue(target.isCancelled());
        assertEquals(0, scheduler.taskCount());
        assertEquals(0, scheduler.dependencyCount());
        assertTrue(pins.discarded.contains(FIRST_TARGET),
                "Cancelling the target must discard its partial generated section");
        assertTrue(pins.discarded.contains(SHARED_DEPENDENCY),
                "Completed dependencies orphaned by cancellation must be discarded");
        assertEquals(pins.columnPins, pins.columnReleases);
        assertEquals(pins.sectionPins, pins.sectionReleases);
    }

    @Test
    void cancelThenRequestAgainCreatesOneFreshTaskChain() {
        boolean[] hold = new boolean[] {true};
        TestRunner runner = new TestRunner(run -> {
            if (run.targetStatus() == SectionStatus.FEATURES && hold[0]) {
                return new CompletableFuture<>();
            }
            return CompletableFuture.completedFuture(success(run));
        });
        RecordingPins pins = new RecordingPins();
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> first =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.drain();
        assertFalse(first.isDone());
        assertTrue(scheduler.cancel(FIRST_TARGET) > 0);
        assertEquals(0, scheduler.taskCount());
        assertEquals(0, scheduler.dependencyCount());

        hold[0] = false;
        CompletableFuture<SectionGenerationScheduler.RequestResult> second =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.drain();

        assertTrue(second.isDone() && !second.isCompletedExceptionally());
        assertEquals(SectionStatus.FEATURES, second.join().achievedStatus());
        assertEquals(2, runner.count(FIRST_TARGET, SectionStatus.FEATURES),
                "The cancelled run and the fresh run must each execute once");
        assertEquals(0, scheduler.taskCount());
        assertEquals(0, scheduler.dependencyCount());
        assertEquals(2, runner.count(SHARED_DEPENDENCY, SectionStatus.CARVERS),
                "Cancellation must not leave stale dependency completions behind");
        assertEquals(pins.columnPins, pins.columnReleases);
        assertEquals(pins.sectionPins, pins.sectionReleases);
    }

    @Test
    void columnUnloadCancelsDependenciesAndReleasesPins() {
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> held =
                new CompletableFuture<>();
        TestRunner runner = new TestRunner(run ->
                run.targetStatus() == SectionStatus.FEATURES
                        ? held
                        : CompletableFuture.completedFuture(success(run)));
        RecordingPins pins = new RecordingPins();
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.drain();

        assertFalse(target.isDone());
        int cancelled = scheduler.cancelColumn(SectionPosKey.chunkKey(FIRST_TARGET));
        assertTrue(cancelled > 0, "Column unload must cancel scheduled tasks");
        assertTrue(target.isCancelled());
        assertEquals(0, scheduler.taskCount());
        assertEquals(0, scheduler.dependencyCount());
        assertEquals(pins.columnPins, pins.columnReleases);
        assertEquals(pins.sectionPins, pins.sectionReleases);
    }

    @Test
    void schedulingIsBoundedAndDoesNotRecurse() {
        TestRunner runner = new TestRunner(run -> CompletableFuture.completedFuture(success(run)));
        RecordingPins pins = new RecordingPins();
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);
        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);

        int iterations = 0;
        while (!target.isDone() && iterations++ < 2_000) {
            int work = scheduler.tick(1);
            assertTrue(work <= 1, "A tick must not exceed its work budget");
        }

        assertTrue(target.isDone(), "Bounded ticks must eventually finish the request");
        assertTrue(iterations < 2_000, "Scheduling must not recurse or spin indefinitely");
        assertEquals(pins.columnPins, pins.columnReleases);
        assertEquals(pins.sectionPins, pins.sectionReleases);
    }

    @Test
    void oversizedDependencyWindowFailsWithoutSchedulingIt() {
        TestRunner runner = new TestRunner(run -> CompletableFuture.completedFuture(success(run)));
        RecordingPins pins = new RecordingPins();
        SectionGenerationScheduler scheduler = new SectionGenerationScheduler(
                featurePyramid(5),
                runner,
                pins,
                64,
                1,
                32,
                10_000);

        CompletableFuture<SectionGenerationScheduler.RequestResult> target =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.tick();

        ExecutionException exception = assertThrows(
                ExecutionException.class,
                () -> target.get(1, TimeUnit.SECONDS));
        assertInstanceOf(SectionGenerationScheduler.DependencyLimitExceededException.class,
                exception.getCause());
        assertTrue(runner.runs.isEmpty(), "An oversized window must fail before running any stage");
        assertEquals(0, scheduler.taskCount());
        assertEquals(pins.columnPins, pins.columnReleases);
    }

    @Test
    void newlyReadyLaterStageRunsBeforeQueuedEarlierStages() {
        long far = SectionPosKey.asLong(10, 0, 0);
        long farNeighbour = SectionPosKey.asLong(11, 0, 0);
        TestRunner runner = new TestRunner(run -> CompletableFuture.completedFuture(success(run)));
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, new RecordingPins(), 100);

        scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        scheduler.request(far, SectionStatus.FEATURES);
        scheduler.drain();

        // FIFO ran the first target's FEATURES only after the second request's 26 CARVERS.
        assertTrue(runner.firstIndex(FIRST_TARGET, SectionStatus.FEATURES)
                        < runner.firstIndex(farNeighbour, SectionStatus.CARVERS),
                "A request's next stage must run as soon as it is ready, ahead of queued earlier stages");
    }

    @Test
    void requestWaitsForWindowSlotsAndIsAdmittedWhenTheyFree() {
        long far = SectionPosKey.asLong(10, 0, 0);
        TestRunner runner = new TestRunner(run -> CompletableFuture.completedFuture(success(run)));
        // featurePyramid(1): FEATURES at the center plus CARVERS on the 3x3x3 cube = 27 slots.
        SlotPins pins = new SlotPins(27);
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);

        CompletableFuture<SectionGenerationScheduler.RequestResult> first =
                scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        CompletableFuture<SectionGenerationScheduler.RequestResult> second =
                scheduler.request(far, SectionStatus.FEATURES);
        assertEquals(1, scheduler.pendingAdmissionCount(), "The second request must wait for slots");
        assertEquals(0, runner.count(far, SectionStatus.NOISE), "An unadmitted request creates no work");

        scheduler.drain();
        scheduler.drain();

        assertTrue(first.isDone() && !first.isCompletedExceptionally());
        assertTrue(second.isDone() && !second.isCompletedExceptionally());
        assertEquals(SectionStatus.FEATURES, second.join().achievedStatus());
        assertEquals(27, pins.maxProtected, "Reservations must never exceed capacity");
        assertEquals(0, pins.reserved.size(), "Every reservation must be released");
        assertEquals(0, scheduler.pendingAdmissionCount());
    }

    @Test
    void cancelledPendingRequestIsDroppedWithoutWork() {
        long far = SectionPosKey.asLong(10, 0, 0);
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> held = new CompletableFuture<>();
        TestRunner runner = new TestRunner(run -> run.sectionPos() == FIRST_TARGET
                && run.targetStatus() == SectionStatus.FEATURES
                ? held
                : CompletableFuture.completedFuture(success(run)));
        SlotPins pins = new SlotPins(27);
        SectionGenerationScheduler scheduler = scheduler(featurePyramid(1), runner, pins, 100);

        scheduler.request(FIRST_TARGET, SectionStatus.FEATURES);
        CompletableFuture<SectionGenerationScheduler.RequestResult> second =
                scheduler.request(far, SectionStatus.FEATURES);
        scheduler.drain();
        second.cancel(false);
        scheduler.cancel(FIRST_TARGET);
        scheduler.drain();

        assertEquals(0, runner.count(far, SectionStatus.NOISE));
        assertEquals(0, scheduler.pendingAdmissionCount());
        assertEquals(0, pins.reserved.size());
    }

    private static final class SlotPins implements SectionGenerationPinListener {
        private final int capacity;
        private final Map<Long, Integer> reserved = new HashMap<>();
        private int maxProtected;

        private SlotPins(int capacity) {
            this.capacity = capacity;
        }

        @Override
        public void pinColumn(long chunkKey) {
        }

        @Override
        public void releaseColumn(long chunkKey) {
        }

        @Override
        public void pinSection(long sectionPos) {
        }

        @Override
        public void releaseSection(long sectionPos) {
        }

        @Override
        public boolean occupiesWindowSlot(long sectionPos, SectionStatus status) {
            return status.isOrAfter(SectionStatus.CARVERS);
        }

        @Override
        public boolean tryReserveSections(long[] positions) {
            int cost = 0;
            for (long position : positions) {
                if (!this.reserved.containsKey(position)) {
                    cost++;
                }
            }
            if (this.reserved.size() + cost > this.capacity) {
                return false;
            }
            for (long position : positions) {
                this.reserved.merge(position, 1, Integer::sum);
            }
            this.maxProtected = Math.max(this.maxProtected, this.reserved.size());
            return true;
        }

        @Override
        public void releaseReservedSections(long[] positions) {
            for (long position : positions) {
                this.reserved.computeIfPresent(position, (key, count) -> count == 1 ? null : count - 1);
            }
        }
    }

    private static SectionGenerationScheduler scheduler(
            SectionPyramid pyramid,
            SectionGenerationStageRunner runner,
            SectionGenerationPinListener pins,
            int retryDelayTicks) {
        return new SectionGenerationScheduler(
                pyramid,
                runner,
                pins,
                64,
                retryDelayTicks,
                128,
                10_000);
    }

    private static SectionPyramid featurePyramid(int featureRadius) {
        SectionGenerationRadius none = SectionGenerationRadius.NONE;
        List<SectionDependency> noiseDependencies = List.of();
        List<SectionDependency> carverDependencies = List.of(
                new SectionDependency(SectionStatus.NOISE, none));
        SectionGenerationRadius radius = new SectionGenerationRadius(featureRadius, featureRadius);
        List<SectionDependency> featureDependencies = List.of(
                new SectionDependency(SectionStatus.CARVERS, radius));
        return new SectionPyramid(List.of(
                new SectionStep(
                        SectionStatus.NOISE,
                        noiseDependencies,
                        noiseDependencies,
                        none,
                        SectionGenerationSchedulerTest::noopTask),
                new SectionStep(
                        SectionStatus.CARVERS,
                        carverDependencies,
                        carverDependencies,
                        none,
                        SectionGenerationSchedulerTest::noopTask),
                new SectionStep(
                        SectionStatus.FEATURES,
                        featureDependencies,
                        featureDependencies,
                        radius,
                        SectionGenerationSchedulerTest::noopTask)));
    }

    private static SectionPyramid featureOnlyPyramid() {
        SectionGenerationRadius none = SectionGenerationRadius.NONE;
        List<SectionDependency> noneDependencies = List.of();
        return new SectionPyramid(List.of(new SectionStep(
                SectionStatus.FEATURES,
                noneDependencies,
                noneDependencies,
                none,
                SectionGenerationSchedulerTest::noopTask)));
    }

    private static CompletableFuture<SectionAccess> noopTask(
            SectionGenerationContext context,
            SectionAccess access) {
        return CompletableFuture.completedFuture(access);
    }

    private static SectionGenerationExecutor.SectionGenerationResult success(
            SectionGenerationRun run) {
        return new SectionGenerationExecutor.SectionGenerationResult(
                run.sectionPos(),
                run.fromStatus(),
                run.targetStatus(),
                List.of(run.targetStatus()),
                run.access(),
                List.of(),
                null,
                null,
                0);
    }

    private static SectionGenerationExecutor.SectionGenerationResult deferred(SectionGenerationRun run) {
        return new SectionGenerationExecutor.SectionGenerationResult(
                run.sectionPos(),
                run.fromStatus(),
                run.targetStatus(),
                List.of(),
                run.access(),
                List.of(),
                run.targetStatus(),
                "waiting for test dependency",
                1);
    }

    private static final class TestRunner implements SectionGenerationStageRunner {
        private final Function<SectionGenerationRun,
                CompletableFuture<SectionGenerationExecutor.SectionGenerationResult>> behavior;
        private final List<SectionGenerationRun> runs = new ArrayList<>();
        private final Map<String, Integer> counts = new HashMap<>();

        private TestRunner(Function<SectionGenerationRun,
                CompletableFuture<SectionGenerationExecutor.SectionGenerationResult>> behavior) {
            this.behavior = behavior;
        }

        @Override
        public synchronized CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> run(
                SectionGenerationRun run) {
            this.runs.add(run);
            this.counts.merge(key(run.sectionPos(), run.targetStatus()), 1, Integer::sum);
            return this.behavior.apply(run);
        }

        private synchronized int count(long sectionPos, SectionStatus status) {
            return this.counts.getOrDefault(key(sectionPos, status), 0);
        }

        private synchronized int firstIndex(long sectionPos, SectionStatus status) {
            for (int index = 0; index < this.runs.size(); index++) {
                SectionGenerationRun run = this.runs.get(index);
                if (run.sectionPos() == sectionPos && run.targetStatus() == status) {
                    return index;
                }
            }
            return -1;
        }

        private static String key(long sectionPos, SectionStatus status) {
            return sectionPos + ":" + status;
        }
    }

    private static final class RecordingPins implements SectionGenerationPinListener {
        private int columnPins;
        private int columnReleases;
        private int sectionPins;
        private int sectionReleases;
        private final List<Long> discarded = new ArrayList<>();

        @Override
        public void pinColumn(long chunkKey) {
            this.columnPins++;
        }

        @Override
        public void releaseColumn(long chunkKey) {
            this.columnReleases++;
        }

        @Override
        public void pinSection(long sectionPos) {
            this.sectionPins++;
        }

        @Override
        public void releaseSection(long sectionPos) {
            this.sectionReleases++;
        }

        @Override
        public void discardSection(long sectionPos) {
            this.discarded.add(sectionPos);
        }
    }
}
