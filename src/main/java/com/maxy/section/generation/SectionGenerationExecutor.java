package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionException;

import javax.annotation.Nullable;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

public final class SectionGenerationExecutor {
    private final SectionGenerationTask task;

    public SectionGenerationExecutor(SectionPyramid pyramid) {
        this.task = new SectionGenerationTask(Objects.requireNonNull(pyramid, "pyramid"));
    }

    public SectionGenerationResult execute(
            long centerSection,
            SectionStatus currentStatus,
            SectionStatus targetStatus,
            SectionAccess access,
            SectionGenerationContextFactory contextFactory) {
        Objects.requireNonNull(currentStatus, "currentStatus");
        Objects.requireNonNull(targetStatus, "targetStatus");
        Objects.requireNonNull(contextFactory, "contextFactory");
        if (targetStatus.isBefore(currentStatus)) {
            throw new IllegalArgumentException("Target status is before current status");
        }

        SectionGenerationTask.GenerationPlan plan = this.task.plan(centerSection, targetStatus);
        List<SectionStatus> completed = new ArrayList<>();
        SectionAccess currentAccess = access;

        for (SectionStep step : plan.steps()) {
            if (!step.targetStatus().isAfter(currentStatus)) {
                continue;
            }

            SectionGenerationContext context =
                    contextFactory.create(step, centerSection, currentAccess);
            try {
                currentAccess = step.task().apply(context, currentAccess).join();
            } catch (SectionGenerationDeferralException exception) {
                return deferredResult(
                        exception,
                        centerSection,
                        currentStatus,
                        targetStatus,
                        completed,
                        currentAccess,
                        plan.dependencyPositions());
            } catch (CompletionException exception) {
                Throwable cause = exception.getCause();
                if (cause instanceof SectionGenerationDeferralException deferralException) {
                    return deferredResult(
                            deferralException,
                            centerSection,
                            currentStatus,
                            targetStatus,
                            completed,
                            currentAccess,
                            plan.dependencyPositions());
                }
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw exception;
            }
            completed.add(step.targetStatus());
        }

        return new SectionGenerationResult(
                centerSection,
                currentStatus,
                targetStatus,
                List.copyOf(completed),
                currentAccess,
                plan.dependencyPositions(),
                null,
                null,
                0);
    }

    private static SectionGenerationResult deferredResult(
            SectionGenerationDeferralException exception,
            long centerSection,
            SectionStatus currentStatus,
            SectionStatus targetStatus,
            List<SectionStatus> completed,
            SectionAccess access,
            List<Long> dependencyPositions) {
        return new SectionGenerationResult(
                centerSection,
                currentStatus,
                targetStatus,
                List.copyOf(completed),
                access,
                dependencyPositions,
                exception.deferredStatus(),
                exception.reason(),
                exception.missingDependencyCount());
    }

    public record SectionGenerationResult(
            long centerSection,
            SectionStatus fromStatus,
            SectionStatus targetStatus,
            List<SectionStatus> completedStatuses,
            SectionAccess access,
            List<Long> dependencyPositions,
            @Nullable SectionStatus deferredStatus,
            @Nullable String deferralReason,
            int deferredDependencyCount) {
        public boolean completedTarget() {
            return this.completedStatuses.isEmpty()
                    ? this.fromStatus == this.targetStatus
                    : this.completedStatuses.get(this.completedStatuses.size() - 1) == this.targetStatus;
        }

        public boolean deferred() {
            return this.deferredStatus != null;
        }
    }
}
