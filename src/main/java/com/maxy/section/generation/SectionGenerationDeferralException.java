package com.maxy.section.generation;

import java.util.Objects;

import com.maxy.section.SectionStatus;

/**
 * Signals that a section stage cannot run because an external dependency is not available yet.
 *
 * <p>The stage is not completed: {@link SectionGenerationExecutor} stops the plan, preserves the
 * previous status, and reports the deferred stage/reason/dependency count on its result. This is a
 * dependency signal, not a programming error; unrelated runtime failures still propagate.</p>
 */
public final class SectionGenerationDeferralException extends RuntimeException {
    private final SectionStatus deferredStatus;
    private final String reason;
    private final int missingDependencyCount;

    public SectionGenerationDeferralException(
            SectionStatus deferredStatus,
            String reason,
            int missingDependencyCount) {
        super(Objects.requireNonNull(reason, "reason"));
        this.deferredStatus = Objects.requireNonNull(deferredStatus, "deferredStatus");
        if (missingDependencyCount < 0) {
            throw new IllegalArgumentException(
                    "Missing dependency count must not be negative: " + missingDependencyCount);
        }
        this.reason = reason;
        this.missingDependencyCount = missingDependencyCount;
    }

    public SectionStatus deferredStatus() {
        return this.deferredStatus;
    }

    public String reason() {
        return this.reason;
    }

    public int missingDependencyCount() {
        return this.missingDependencyCount;
    }
}
