package com.maxy.section.generation;

import javax.annotation.Nullable;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

/**
 * One scheduled attempt to advance a section from {@code fromStatus} to {@code targetStatus}.
 *
 * <p>The scheduler owns dependency ordering, deduplication, pinning, and retry; the injected
 * {@link SectionGenerationStageRunner} owns the actual stage execution.</p>
 */
public record SectionGenerationRun(
        long sectionPos,
        SectionStatus fromStatus,
        SectionStatus targetStatus,
        @Nullable SectionAccess access) {
    public SectionGenerationRun {
        if (fromStatus == null) {
            throw new NullPointerException("fromStatus");
        }
        if (targetStatus == null) {
            throw new NullPointerException("targetStatus");
        }
        if (targetStatus.isBefore(fromStatus)) {
            throw new IllegalArgumentException("Target status is before from status");
        }
    }
}
