package com.maxy.section.generation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import javax.annotation.Nullable;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Per-level scheduler for section generation requests.
 *
 * <p>The scheduler plans the three-dimensional dependency window through
 * {@link SectionGenerationTask}, records source/dependency ownership in
 * {@link SectionGenerationDependencyIndex}, and runs the injected stage runner only when every
 * planned dependency is available. Concurrent requests for the same section/status share one
 * task and one dependency future. Generated sections and dependent columns are pinned through
 * {@link SectionGenerationPinListener} for the lifetime of the task and its dependents.</p>
 *
 * <p>Work is driven by {@link #tick(int)} / {@link #drain()} rather than recursive callbacks, so a
 * synchronously completing stage runner cannot recurse or deadlock. Deferred runs are retried on a
 * later tick or when {@link #notifyDependencyAvailable(long)} /
 * {@link #notifyColumnAvailable(long)} reports new external state. The scheduler never busy-loops:
 * at most one retry is queued per task per tick and every tick is bounded by a work budget.</p>
 *
 * <p>The scheduler itself does not expose sections as FULL, materialize them, or queue network
 * traffic. The production runner publishes CARVERS/FEATURES into the generated window, and the
 * {@code SectionRuntime} exposure barrier only materializes generated terrain at FEATURES.</p>
 */
public final class SectionGenerationScheduler {
    public static final int DEFAULT_MAX_WORK_PER_TICK = 64;
    public static final int DEFAULT_RETRY_DELAY_TICKS = 1;
    public static final int DEFAULT_MAX_DEPENDENCIES_PER_TASK = 128;
    public static final int DEFAULT_MAX_DRAIN_ITERATIONS = 10_000;

    private final SectionGenerationTask planner;
    private final SectionGenerationDependencyIndex dependencies =
            new SectionGenerationDependencyIndex();
    private final SectionGenerationStageRunner stageRunner;
    private final SectionGenerationPinListener pins;
    private final int maxWorkPerTick;
    private final int retryDelayTicks;
    private final int maxDependenciesPerTask;
    private final int maxDrainIterations;

    private final Long2ObjectOpenHashMap<List<Task>> tasksByPosition = new Long2ObjectOpenHashMap<>();
    private final Map<Long, Task> tasksById = new LinkedHashMap<>();
    private final Long2ObjectOpenHashMap<CompletableFuture<SectionAccess>> dependencyFutures =
            new Long2ObjectOpenHashMap<>();
    private final ArrayDeque<Task> planningQueue = new ArrayDeque<>();
    private final ArrayDeque<Task> readyQueue = new ArrayDeque<>();
    private final ArrayDeque<Completion> completionQueue = new ArrayDeque<>();
    private final Set<Task> deferredTasks = new LinkedHashSet<>();

    private long nextTaskId = Long.MIN_VALUE;
    private long ticks;
    private long completedTasks;
    private long cancelledTasks;
    private long failedTasks;
    private long deferralCount;
    private long retryCount;
    private long tickCalls;
    private long lastTickWork;
    private long totalTickWork;
    private final java.util.Map<String, Long> deferralReasons = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, Long> retryStates = new java.util.LinkedHashMap<>();

    public SectionGenerationScheduler(
            SectionPyramid pyramid,
            SectionGenerationStageRunner stageRunner,
            SectionGenerationPinListener pins) {
        this(
                pyramid,
                stageRunner,
                pins,
                DEFAULT_MAX_WORK_PER_TICK,
                DEFAULT_RETRY_DELAY_TICKS,
                DEFAULT_MAX_DEPENDENCIES_PER_TASK,
                DEFAULT_MAX_DRAIN_ITERATIONS);
    }

    public SectionGenerationScheduler(
            SectionPyramid pyramid,
            SectionGenerationStageRunner stageRunner,
            SectionGenerationPinListener pins,
            int maxWorkPerTick,
            int retryDelayTicks,
            int maxDependenciesPerTask,
            int maxDrainIterations) {
        this.planner = new SectionGenerationTask(Objects.requireNonNull(pyramid, "pyramid"));
        this.stageRunner = Objects.requireNonNull(stageRunner, "stageRunner");
        this.pins = Objects.requireNonNull(pins, "pins");
        if (maxWorkPerTick <= 0) {
            throw new IllegalArgumentException("maxWorkPerTick must be positive");
        }
        if (retryDelayTicks <= 0) {
            throw new IllegalArgumentException("retryDelayTicks must be positive");
        }
        if (maxDependenciesPerTask <= 0) {
            throw new IllegalArgumentException("maxDependenciesPerTask must be positive");
        }
        if (maxDrainIterations <= 0) {
            throw new IllegalArgumentException("maxDrainIterations must be positive");
        }
        this.maxWorkPerTick = maxWorkPerTick;
        this.retryDelayTicks = retryDelayTicks;
        this.maxDependenciesPerTask = maxDependenciesPerTask;
        this.maxDrainIterations = maxDrainIterations;
    }

    /**
     * Requests that a section reach {@code targetStatus}. Concurrent requests for the same section
     * share dependent tasks and dependency futures; the returned future completes when this request
     * is satisfied, or is cancelled/exceptionally completed when the request or a dependency is
     * cancelled.
     */
    public synchronized CompletableFuture<RequestResult> request(
            long sectionPos,
            SectionStatus targetStatus) {
        Objects.requireNonNull(targetStatus, "targetStatus");
        if (targetStatus == SectionStatus.EMPTY) {
            return CompletableFuture.completedFuture(new RequestResult(
                    sectionPos,
                    targetStatus,
                    targetStatus,
                    null,
                    false,
                    null,
                    0));
        }

        Task task = this.ensureTask(sectionPos, targetStatus);
        if (task == null) {
            return CompletableFuture.completedFuture(new RequestResult(
                    sectionPos,
                    targetStatus,
                    targetStatus,
                    null,
                    false,
                    null,
                    0));
        }

        Waiter waiter = new Waiter(targetStatus, new CompletableFuture<>());
        task.waiters.add(waiter);
        this.completeWaiters(task);
        this.queueIfReady(task);
        if (task.waiters.isEmpty() && task.completed && task.dependents.isEmpty()) {
            this.retireCompletedTask(task);
        }
        return waiter.future();
    }

    /**
     * Cancels every task at {@code sectionPos} and any task that depends on it. Pins for removed
     * tasks are released immediately.
     *
     * @return the number of tasks removed
     */
    public synchronized int cancel(long sectionPos) {
        List<Task> tasks = this.tasksAt(sectionPos);
        if (tasks.isEmpty()) {
            return 0;
        }

        int before = this.tasksById.size();
        for (Task task : tasks) {
            if (!task.retired) {
                this.cancelTask(task, null);
            }
        }
        return before - this.tasksById.size();
    }

    /**
     * Cancels every task whose section is in {@code chunkKey} and cascades to dependents outside
     * the column. This is the column-unload hook.
     */
    public synchronized int cancelColumn(long chunkKey) {
        List<Task> tasksInColumn = new ArrayList<>();
        for (Task task : List.copyOf(this.tasksById.values())) {
            if (SectionPosKey.chunkKey(task.pos) == chunkKey) {
                tasksInColumn.add(task);
            }
        }

        int before = this.tasksById.size();
        for (Task task : tasksInColumn) {
            if (!task.retired) {
                this.cancelTask(task, null);
            }
        }
        return before - this.tasksById.size();
    }

    /**
     * Cancels every scheduled task, releases every pin, and clears the dependency index.
     */
    public synchronized void cancelAll() {
        for (Task task : List.copyOf(this.tasksById.values())) {
            if (!task.retired) {
                this.cancelWaiters(task, null);
                this.removeTask(task, true);
                this.cancelledTasks++;
            }
        }

        this.planningQueue.clear();
        this.readyQueue.clear();
        this.completionQueue.clear();
        this.deferredTasks.clear();
        this.tasksByPosition.clear();
        this.dependencyFutures.clear();
        this.dependencies.clear();
    }

    /**
     * Runs at most {@code maxWork} units of planning, completion, or stage-start work.
     *
     * @return the number of work units processed
     */
    public synchronized int tick(int maxWork) {
        if (maxWork < 0) {
            throw new IllegalArgumentException("maxWork must be >= 0");
        }

        this.ticks++;
        this.tickCalls++;
        this.promoteDueDeferredTasks();
        int work = 0;
        while (work < maxWork) {
            if (!this.planningQueue.isEmpty()) {
                Task task = this.planningQueue.poll();
                task.planningQueued = false;
                if (!task.retired && !task.completed && !task.cancelled) {
                    try {
                        this.planTask(task);
                    } catch (RuntimeException exception) {
                        this.failedTasks++;
                        this.cancelTask(task, exception);
                    }
                }
                work++;
                continue;
            }

            if (!this.completionQueue.isEmpty()) {
                this.handleCompletion(this.completionQueue.poll());
                work++;
                continue;
            }

            if (!this.readyQueue.isEmpty()) {
                Task task = this.readyQueue.poll();
                task.readyQueued = false;
                if (!task.retired && !task.running && this.isReady(task)) {
                    this.runTask(task);
                }
                work++;
                continue;
            }

            break;
        }
        this.lastTickWork = work;
        this.totalTickWork += work;
        return work;
    }

    /**
     * Runs bounded ticks until no immediate work remains. Deferred tasks do not make this method
     * spin; they are promoted on a later explicit tick or an external dependency notification.
     */
    public synchronized int drain() {
        int total = 0;
        for (int iteration = 0; iteration < this.maxDrainIterations; iteration++) {
            int work = this.tick(this.maxWorkPerTick);
            total += work;
            if (work == 0 && !this.hasQueuedWork()) {
                break;
            }
        }
        return total;
    }

    public synchronized int tick() {
        return this.tick(this.maxWorkPerTick);
    }

    /**
     * Marks deferred tasks that wait on {@code sectionPos} (directly or through their own position)
     * for a retry on the next tick.
     */
    public synchronized void notifyDependencyAvailable(long sectionPos) {
        this.markDeferredForPosition(sectionPos);
    }

    /**
     * Marks all deferred tasks for a retry after an external column state change. Column
     * availability can affect strict structure/feature reads beyond the planned section window
     * (notably {@code STRUCTURE_REFERENCES}), so the notification is deliberately broad and only
     * fires on a real lifecycle event rather than every tick.
     */
    public synchronized void notifyColumnAvailable(long chunkKey) {
        for (Task task : this.deferredTasks) {
            task.retryAtTick = this.ticks;
        }
    }

    /**
     * Marks every deferred task for a retry after an external state change that is not tied to one
     * section or column (for example a structure data refresh).
     */
    public synchronized void notifyExternalStateChanged() {
        for (Task task : this.deferredTasks) {
            task.retryAtTick = this.ticks;
        }
    }

    public synchronized int taskCount() {
        return this.tasksById.size();
    }

    public synchronized int deferredTaskCount() {
        return this.deferredTasks.size();
    }

    public synchronized int queuedWorkCount() {
        return this.planningQueue.size() + this.readyQueue.size() + this.completionQueue.size();
    }

    public synchronized int planningWorkCount() {
        return this.planningQueue.size();
    }

    public synchronized int readyWorkCount() {
        return this.readyQueue.size();
    }

    public synchronized int completionWorkCount() {
        return this.completionQueue.size();
    }

    public synchronized long tickCalls() {
        return this.tickCalls;
    }

    public synchronized long lastTickWork() {
        return this.lastTickWork;
    }

    public synchronized long totalTickWork() {
        return this.totalTickWork;
    }

    public synchronized String deferralSummary() {
        return summarizeDiagnostics(this.deferralReasons);
    }

    public synchronized String retrySummary() {
        return summarizeDiagnostics(this.retryStates);
    }

    private static void recordDiagnostic(java.util.Map<String, Long> counts, String key) {
        counts.merge(key == null ? "null" : key, 1L, Long::sum);
    }

    private static String summarizeDiagnostics(java.util.Map<String, Long> counts) {
        if (counts.isEmpty()) {
            return "none";
        }
        return counts.entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(5)
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(java.util.stream.Collectors.joining(";"));
    }

    public synchronized int runningTaskCount() {
        int count = 0;
        for (Task task : this.tasksById.values()) {
            if (task.running && !task.retired) {
                count++;
            }
        }
        return count;
    }

    public synchronized int dependencyCount() {
        return this.dependencies.dependencyCount();
    }

    public synchronized int dependencyOwnerCount(long sectionPos) {
        SectionGenerationDependencyIndex.DependencyEntry entry = this.dependencies.dependency(sectionPos);
        return entry == null ? 0 : entry.ownerCount();
    }

    public synchronized boolean hasTask(long sectionPos) {
        return !this.tasksAt(sectionPos).isEmpty();
    }

    public synchronized long completedTaskCount() {
        return this.completedTasks;
    }

    public synchronized long cancelledTaskCount() {
        return this.cancelledTasks;
    }

    public synchronized long failedTaskCount() {
        return this.failedTasks;
    }

    public synchronized long deferralCount() {
        return this.deferralCount;
    }

    public synchronized long retryCount() {
        return this.retryCount;
    }

    private boolean hasQueuedWork() {
        return !this.planningQueue.isEmpty()
                || !this.readyQueue.isEmpty()
                || !this.completionQueue.isEmpty();
    }

    @Nullable
    private Task ensureTask(long sectionPos, SectionStatus requiredStatus) {
        List<Task> tasks = this.tasksByPosition.get(sectionPos);
        Task best = null;
        if (tasks != null) {
            for (Task task : tasks) {
                if (task.retired || task.cancelled) {
                    continue;
                }
                boolean canSatisfy = task.currentStatus.isOrAfter(requiredStatus)
                        || task.targetStatus == requiredStatus;
                if (canSatisfy
                        && (best == null
                                || task.targetStatus.isBefore(best.targetStatus)
                                || (task.targetStatus == best.targetStatus
                                        && task.currentStatus.isAfter(best.currentStatus)))) {
                    best = task;
                }
            }
        }
        if (best != null) {
            return best;
        }

        Task predecessor = this.highestTaskAtOrBefore(sectionPos, requiredStatus);
        return this.createTask(sectionPos, requiredStatus, predecessor);
    }

    @Nullable
    private Task highestTaskAtOrBefore(long sectionPos, SectionStatus requiredStatus) {
        List<Task> tasks = this.tasksByPosition.get(sectionPos);
        if (tasks == null) {
            return null;
        }

        Task highest = null;
        for (Task task : tasks) {
            if (task.retired || task.cancelled) {
                continue;
            }
            if (task.targetStatus.isAfter(requiredStatus)) {
                continue;
            }
            if (highest == null || task.targetStatus.isAfter(highest.targetStatus)) {
                highest = task;
            }
        }
        return highest;
    }

    @Nullable
    private Task highestTask(long sectionPos) {
        List<Task> tasks = this.tasksByPosition.get(sectionPos);
        if (tasks == null) {
            return null;
        }

        Task highest = null;
        for (Task task : tasks) {
            if (task.retired || task.cancelled) {
                continue;
            }
            if (highest == null || task.targetStatus.isAfter(highest.targetStatus)) {
                highest = task;
            }
        }
        return highest;
    }

    @Nullable
    private Task createTask(long sectionPos, SectionStatus targetStatus, @Nullable Task predecessor) {
        SectionStatus fromStatus = predecessor == null
                ? SectionStatus.EMPTY
                : predecessor.targetStatus;
        if (!targetStatus.isAfter(fromStatus)) {
            return predecessor;
        }

        long taskId = this.nextTaskId++;
        Task task = new Task(taskId, sectionPos, targetStatus, fromStatus, predecessor);
        List<Task> tasks = this.tasksByPosition.get(sectionPos);
        if (tasks == null) {
            tasks = new ArrayList<>();
            this.tasksByPosition.put(sectionPos, tasks);
        }
        tasks.add(task);
        tasks.sort((first, second) ->
                Integer.compare(first.targetStatus.getIndex(), second.targetStatus.getIndex()));
        this.tasksById.put(taskId, task);

        this.pins.pinColumn(SectionPosKey.chunkKey(sectionPos));
        task.columnPinned = true;
        if (predecessor != null) {
            predecessor.dependents.add(task);
        }

        this.dependencies.addTaskSource(taskId, targetStatus, task.sourceFuture);
        this.enqueuePlanning(task);
        return task;
    }

    private void enqueuePlanning(Task task) {
        if (task.retired || task.planned || task.planningQueued) {
            return;
        }
        task.planningQueued = true;
        this.planningQueue.add(task);
    }

    private void planTask(Task task) {
        SectionGenerationTask.GenerationPlan plan =
                this.planner.plan(task.pos, task.targetStatus);
        LinkedHashMap<Long, SectionStatus> requirements = new LinkedHashMap<>();
        for (SectionStep step : plan.steps()) {
            if (!step.targetStatus().isAfter(task.planFromStatus)) {
                continue;
            }
            for (SectionDependency dependency : step.accumulatedDependencies()) {
                addWindow(requirements, task.pos, dependency);
            }
        }

        if (requirements.size() > this.maxDependenciesPerTask) {
            throw new DependencyLimitExceededException(task.pos, requirements.size(),
                    this.maxDependenciesPerTask);
        }

        for (Map.Entry<Long, SectionStatus> entry : requirements.entrySet()) {
            long dependencyPos = entry.getKey().longValue();
            SectionStatus requiredStatus = entry.getValue();
            Task dependencyTask = this.ensureTask(dependencyPos, requiredStatus);
            if (dependencyTask == null) {
                continue;
            }
            if (this.wouldCreateCycle(task, dependencyTask)) {
                throw new SchedulingCycleException(task.pos, dependencyPos);
            }

            task.dependencies.put(dependencyPos, requiredStatus);
            task.dependencyTasks.put(dependencyPos, dependencyTask);
            dependencyTask.dependents.add(task);
            this.registerDependency(task, dependencyPos, requiredStatus, dependencyTask);
        }

        task.planned = true;
        this.queueIfReady(task);
    }

    private static void addWindow(
            Map<Long, SectionStatus> result,
            long center,
            SectionDependency dependency) {
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        SectionGenerationRadius radius = dependency.radius();
        for (int x = centerX - radius.horizontal(); x <= centerX + radius.horizontal(); x++) {
            for (int y = centerY - radius.vertical(); y <= centerY + radius.vertical(); y++) {
                for (int z = centerZ - radius.horizontal(); z <= centerZ + radius.horizontal(); z++) {
                    long position = SectionPosKey.asLong(x, y, z);
                    if (position == center) {
                        continue;
                    }

                    SectionStatus existing = result.get(position);
                    if (existing == null || dependency.status().isAfter(existing)) {
                        result.put(position, dependency.status());
                    }
                }
            }
        }
    }

    private void registerDependency(
            Task task,
            long dependencyPos,
            SectionStatus requiredStatus,
            Task dependencyTask) {
        CompletableFuture<SectionAccess> future =
                this.ensureDependencyFuture(dependencyPos, requiredStatus, dependencyTask);
        this.dependencies.addOrUpdateDependency(
                task.id,
                dependencyPos,
                requiredStatus,
                future);
    }

    private CompletableFuture<SectionAccess> ensureDependencyFuture(
            long dependencyPos,
            SectionStatus requiredStatus,
            Task dependencyTask) {
        CompletableFuture<SectionAccess> future = this.dependencyFutures.get(dependencyPos);
        SectionGenerationDependencyIndex.DependencyEntry existing =
                this.dependencies.dependency(dependencyPos);
        if (future == null
                || future.isCancelled()
                || existing == null
                || requiredStatus.isAfter(existing.status())) {
            future = new CompletableFuture<>();
            this.dependencyFutures.put(dependencyPos, future);
        }

        if (dependencyTask.currentStatus.isOrAfter(requiredStatus) && !dependencyTask.cancelled) {
            future.complete(dependencyTask.access);
        }
        return future;
    }

    private boolean wouldCreateCycle(Task task, Task dependencyTask) {
        if (dependencyTask == task) {
            return true;
        }

        ArrayDeque<Task> queue = new ArrayDeque<>();
        Set<Task> seen = new HashSet<>();
        queue.add(dependencyTask);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < this.maxDrainIterations) {
            Task next = queue.poll();
            if (next == task) {
                return true;
            }
            if (!seen.add(next)) {
                continue;
            }
            if (next.predecessor != null) {
                queue.add(next.predecessor);
            }
            queue.addAll(next.dependencyTasks.values());
        }
        return false;
    }

    private void queueIfReady(Task task) {
        if (task.retired
                || task.cancelled
                || task.completed
                || task.running
                || task.readyQueued
                || !task.planned) {
            return;
        }
        if (task.deferred && this.ticks < task.retryAtTick) {
            return;
        }
        if (!this.isReady(task)) {
            return;
        }

        task.readyQueued = true;
        this.readyQueue.add(task);
    }

    private boolean isReady(Task task) {
        if (task.predecessor != null
                && !task.predecessor.currentStatus.isOrAfter(task.predecessor.targetStatus)) {
            return false;
        }

        for (Map.Entry<Long, SectionStatus> entry : task.dependencies.entrySet()) {
            if (!this.positionReaches(entry.getKey().longValue(), entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private boolean positionReaches(long sectionPos, SectionStatus requiredStatus) {
        List<Task> tasks = this.tasksByPosition.get(sectionPos);
        if (tasks == null) {
            return false;
        }

        for (Task task : tasks) {
            if (!task.retired
                    && !task.cancelled
                    && task.currentStatus.isOrAfter(requiredStatus)) {
                return true;
            }
        }
        return false;
    }

    private void runTask(Task task) {
        if (task.predecessor != null) {
            if (task.predecessor.currentStatus.isAfter(task.currentStatus)) {
                task.currentStatus = task.predecessor.currentStatus;
            }
            if (task.access == null) {
                task.access = task.predecessor.access;
            }
        }

        if (task.currentStatus.isOrAfter(task.targetStatus)) {
            this.handleSyntheticSuccess(task);
            return;
        }

        task.running = true;
        SectionGenerationRun run = new SectionGenerationRun(
                task.pos,
                task.currentStatus,
                task.targetStatus,
                task.access);
        CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> future;
        try {
            future = this.stageRunner.run(run);
            if (future == null) {
                throw new IllegalStateException("Stage runner returned a null future");
            }
        } catch (RuntimeException exception) {
            this.failedTasks++;
            this.cancelTask(task, exception);
            return;
        }

        task.runFuture = future;
        future.whenComplete((result, error) -> {
            synchronized (SectionGenerationScheduler.this) {
                if (!task.retired) {
                    SectionGenerationScheduler.this.completionQueue.add(
                            new Completion(task, result, error));
                }
            }
        });
    }

    private void handleSyntheticSuccess(Task task) {
        SectionGenerationExecutor.SectionGenerationResult result =
                new SectionGenerationExecutor.SectionGenerationResult(
                        task.pos,
                        task.currentStatus,
                        task.targetStatus,
                        List.of(),
                        task.access,
                        List.of(),
                        null,
                        null,
                        0);
        this.handleSuccessfulResult(task, result);
    }

    private void handleCompletion(Completion completion) {
        Task task = completion.task;
        if (task.retired) {
            return;
        }

        task.running = false;
        task.runFuture = null;
        if (completion.error != null) {
            this.failedTasks++;
            this.cancelTask(task, unwrap(completion.error));
            return;
        }
        if (completion.result == null) {
            this.failedTasks++;
            this.cancelTask(task, new IllegalStateException("Stage runner completed without a result"));
            return;
        }

        this.handleSuccessfulResult(task, completion.result);
    }

    private void handleSuccessfulResult(
            Task task,
            SectionGenerationExecutor.SectionGenerationResult result) {
        SectionStatus achieved = lastStatus(result);
        if (achieved.isAfter(task.currentStatus)) {
            task.currentStatus = achieved;
        }
        if (result.access() != null) {
            task.access = result.access();
        }
        task.lastResult = result;

        if (result.deferred()) {
            task.deferred = true;
            task.deferredStatus = result.deferredStatus();
            task.deferralReason = result.deferralReason();
            task.missingDependencyCount = result.deferredDependencyCount();
            task.retryAtTick = this.ticks + this.retryDelayTicks;
            this.deferredTasks.add(task);
            this.deferralCount++;
            this.recordDiagnostic(
                    this.deferralReasons,
                    String.valueOf(result.deferredStatus()) + ":" + result.deferralReason());
            return;
        }

        if (!task.currentStatus.isOrAfter(task.targetStatus)) {
            task.retryAtTick = this.ticks + this.retryDelayTicks;
            this.deferredTasks.add(task);
            task.deferred = true;
            this.retryCount++;
            this.recordDiagnostic(
                    this.retryStates,
                    task.currentStatus + "->" + task.targetStatus);
            return;
        }

        task.completed = true;
        task.deferred = false;
        task.deferredStatus = null;
        task.deferralReason = null;
        task.missingDependencyCount = 0;
        this.deferredTasks.remove(task);
        this.completedTasks++;

        if (!task.sourceFuture.isDone()) {
            task.sourceFuture.complete(task.access);
        }
        this.completeDependencyFuture(task.pos, task.access);
        if (!task.sectionPinned) {
            this.pins.pinSection(task.pos);
            task.sectionPinned = true;
        }

        this.completeWaiters(task);
        for (Task dependent : List.copyOf(task.dependents)) {
            this.queueIfReady(dependent);
        }
        this.markDeferredForPosition(task.pos);

        if (task.waiters.isEmpty() && task.dependents.isEmpty()) {
            this.retireCompletedTask(task);
        }
    }

    private void completeWaiters(Task task) {
        List<Waiter> completed = new ArrayList<>();
        for (Waiter waiter : task.waiters) {
            if (task.currentStatus.isOrAfter(waiter.requiredStatus)) {
                completed.add(waiter);
            }
        }
        for (Waiter waiter : completed) {
            task.waiters.remove(waiter);
            waiter.future.complete(new RequestResult(
                    task.pos,
                    waiter.requiredStatus,
                    task.currentStatus,
                    task.lastResult,
                    false,
                    null,
                    0));
        }
    }

    private void completeDependencyFuture(long sectionPos, @Nullable SectionAccess access) {
        CompletableFuture<SectionAccess> future = this.dependencyFutures.get(sectionPos);
        if (future != null && !future.isDone()) {
            future.complete(access);
        }
    }

    private void promoteDueDeferredTasks() {
        if (this.deferredTasks.isEmpty()) {
            return;
        }

        List<Task> due = new ArrayList<>();
        for (Task task : this.deferredTasks) {
            if (task.retryAtTick <= this.ticks) {
                due.add(task);
            }
        }
        for (Task task : due) {
            this.deferredTasks.remove(task);
            task.deferred = false;
            task.deferredStatus = null;
            task.deferralReason = null;
            task.missingDependencyCount = 0;
            this.retryCount++;
            this.queueIfReady(task);
        }
    }

    private static SectionStatus lastStatus(
            SectionGenerationExecutor.SectionGenerationResult result) {
        List<SectionStatus> completedStatuses = result.completedStatuses();
        if (!completedStatuses.isEmpty()) {
            return completedStatuses.get(completedStatuses.size() - 1);
        }
        return result.fromStatus();
    }

    private void markDeferredForPosition(long sectionPos) {
        for (Task task : this.deferredTasks) {
            if (task.pos == sectionPos
                    || task.dependencies.containsKey(sectionPos)
                    || (task.predecessor != null && task.predecessor.pos == sectionPos)) {
                task.retryAtTick = this.ticks;
            }
        }
    }

    private List<Task> tasksAt(long sectionPos) {
        List<Task> tasks = this.tasksByPosition.get(sectionPos);
        return tasks == null ? List.of() : List.copyOf(tasks);
    }

    private void retireCompletedTask(Task root) {
        ArrayDeque<Task> retireQueue = new ArrayDeque<>();
        retireQueue.add(root);
        this.processRemoval(new ArrayDeque<>(), retireQueue, false, null, false);
    }

    private void cancelTask(Task root, @Nullable Throwable cause) {
        ArrayDeque<Task> cancelQueue = new ArrayDeque<>();
        cancelQueue.add(root);
        this.processRemoval(cancelQueue, new ArrayDeque<>(), true, cause, true);
    }

    private void processRemoval(
            ArrayDeque<Task> cancelQueue,
            ArrayDeque<Task> retireQueue,
            boolean cascadeDependents,
            @Nullable Throwable cause,
            boolean discardRetired) {
        while (!cancelQueue.isEmpty() || !retireQueue.isEmpty()) {
            while (!cancelQueue.isEmpty()) {
                Task task = cancelQueue.poll();
                if (task.retired) {
                    continue;
                }

                List<Task> dependents = cascadeDependents
                        ? List.copyOf(task.dependents)
                        : List.of();
                Task predecessor = task.predecessor;
                List<Task> dependencyTasks = List.copyOf(task.dependencyTasks.values());

                this.cancelWaiters(task, cause);
                if (cause != null && !task.sourceFuture.isDone()) {
                    task.sourceFuture.completeExceptionally(cause);
                }
                task.cancelled = true;
                this.removeTask(task, true);
                this.cancelledTasks++;

                cancelQueue.addAll(dependents);
                this.pruneOrphans(dependencyTasks, predecessor, cancelQueue, retireQueue);
            }

            while (!retireQueue.isEmpty()) {
                Task task = retireQueue.poll();
                if (task.retired) {
                    continue;
                }
                if (!task.completed) {
                    cancelQueue.add(task);
                    continue;
                }
                if (!this.isOrphan(task)) {
                    continue;
                }

                Task predecessor = task.predecessor;
                List<Task> dependencyTasks = List.copyOf(task.dependencyTasks.values());
                this.removeTask(task, discardRetired);
                this.pruneOrphans(dependencyTasks, predecessor, cancelQueue, retireQueue);
            }
        }
    }

    private void pruneOrphans(
            List<Task> dependencyTasks,
            @Nullable Task predecessor,
            ArrayDeque<Task> cancelQueue,
            ArrayDeque<Task> retireQueue) {
        for (Task dependencyTask : dependencyTasks) {
            if (!this.isOrphan(dependencyTask)) {
                continue;
            }
            if (dependencyTask.completed) {
                retireQueue.add(dependencyTask);
            } else {
                cancelQueue.add(dependencyTask);
            }
        }
        if (predecessor != null && this.isOrphan(predecessor)) {
            if (predecessor.completed) {
                retireQueue.add(predecessor);
            } else {
                cancelQueue.add(predecessor);
            }
        }
    }

    private boolean isOrphan(Task task) {
        // A running task can also become orphaned when its last dependent is cancelled or retired.
        // Removing it is safe because a late completion callback checks task.retired first.
        return !task.retired
                && task.waiters.isEmpty()
                && task.dependents.isEmpty();
    }

    private void removeTask(Task task, boolean discardGeneratedSection) {
        if (task.retired) {
            return;
        }

        task.retired = true;
        this.tasksById.remove(task.id);
        List<Task> tasks = this.tasksByPosition.get(task.pos);
        if (tasks != null) {
            tasks.remove(task);
            if (tasks.isEmpty()) {
                this.tasksByPosition.remove(task.pos);
            }
        }

        this.planningQueue.remove(task);
        this.readyQueue.remove(task);
        this.deferredTasks.remove(task);
        task.planningQueued = false;
        task.readyQueued = false;
        task.deferred = false;

        if (task.runFuture != null) {
            task.runFuture.cancel(false);
            task.runFuture = null;
        }
        if (task.sectionPinned) {
            this.pins.releaseSection(task.pos);
            task.sectionPinned = false;
        }
        if (task.columnPinned) {
            this.pins.releaseColumn(SectionPosKey.chunkKey(task.pos));
            task.columnPinned = false;
        }

        if (task.predecessor != null) {
            task.predecessor.dependents.remove(task);
        }
        for (Task dependencyTask : task.dependencyTasks.values()) {
            dependencyTask.dependents.remove(task);
        }

        if (!task.sourceFuture.isDone()) {
            task.sourceFuture.cancel(false);
        }
        this.dependencies.cancelSource(task.id);

        for (Long dependencyPos : task.dependencyTasks.keySet()) {
            if (this.dependencies.dependency(dependencyPos) == null) {
                CompletableFuture<SectionAccess> future =
                        this.dependencyFutures.remove(dependencyPos);
                if (future != null && !future.isDone()) {
                    future.cancel(false);
                }
            }
        }

        if (discardGeneratedSection && this.tasksByPosition.get(task.pos) == null) {
            this.pins.discardSection(task.pos);
        }
    }

    private void cancelWaiters(Task task, @Nullable Throwable cause) {
        for (Waiter waiter : task.waiters) {
            if (cause != null) {
                waiter.future.completeExceptionally(cause);
            } else {
                waiter.future.cancel(false);
            }
        }
        task.waiters.clear();
    }

    private static Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    /**
     * Result delivered to a request. {@code execution} is the last stage-runner result that
     * satisfied the request; it may be {@code null} for an EMPTY request.
     */
    public record RequestResult(
            long sectionPos,
            SectionStatus requestedStatus,
            SectionStatus achievedStatus,
            @Nullable SectionGenerationExecutor.SectionGenerationResult execution,
            boolean cancelled,
            @Nullable String deferralReason,
            int missingDependencyCount) {
    }

    private record Waiter(
            SectionStatus requiredStatus,
            CompletableFuture<RequestResult> future) {
    }

    private record Completion(
            Task task,
            @Nullable SectionGenerationExecutor.SectionGenerationResult result,
            @Nullable Throwable error) {
    }

    private static final class Task {
        private final long id;
        private final long pos;
        private final SectionStatus targetStatus;
        private final SectionStatus planFromStatus;
        @Nullable
        private final Task predecessor;
        private final Map<Long, SectionStatus> dependencies = new LinkedHashMap<>();
        private final Map<Long, Task> dependencyTasks = new LinkedHashMap<>();
        private final Set<Task> dependents = new LinkedHashSet<>();
        private final List<Waiter> waiters = new ArrayList<>();
        private final CompletableFuture<SectionAccess> sourceFuture = new CompletableFuture<>();

        private SectionStatus currentStatus = SectionStatus.EMPTY;
        @Nullable
        private SectionAccess access;
        @Nullable
        private SectionGenerationExecutor.SectionGenerationResult lastResult;
        @Nullable
        private CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> runFuture;
        private boolean planningQueued;
        private boolean readyQueued;
        private boolean planned;
        private boolean running;
        private boolean completed;
        private boolean cancelled;
        private boolean retired;
        private boolean deferred;
        @Nullable
        private SectionStatus deferredStatus;
        @Nullable
        private String deferralReason;
        private int missingDependencyCount;
        private long retryAtTick;
        private boolean columnPinned;
        private boolean sectionPinned;

        private Task(
                long id,
                long pos,
                SectionStatus targetStatus,
                SectionStatus planFromStatus,
                @Nullable Task predecessor) {
            this.id = id;
            this.pos = pos;
            this.targetStatus = targetStatus;
            this.planFromStatus = planFromStatus;
            this.predecessor = predecessor;
        }
    }

    public static final class DependencyLimitExceededException extends RuntimeException {
        public DependencyLimitExceededException(long sectionPos, int dependencies, int limit) {
            super("Section " + sectionPos + " requires " + dependencies
                    + " generation dependencies, exceeding the limit of " + limit);
        }
    }

    public static final class SchedulingCycleException extends RuntimeException {
        public SchedulingCycleException(long sectionPos, long dependencyPos) {
            super("Section generation dependency cycle between " + sectionPos
                    + " and " + dependencyPos);
        }
    }
}
