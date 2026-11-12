package com.maxy.section.generation;

import java.util.List;
import java.util.Objects;

import com.maxy.section.SectionStatus;

public record SectionStep(
        SectionStatus targetStatus,
        List<SectionDependency> directDependencies,
        List<SectionDependency> accumulatedDependencies,
        SectionGenerationRadius writeRadius,
        SectionStatusTask task) {
    public SectionStep {
        Objects.requireNonNull(targetStatus, "targetStatus");
        directDependencies = List.copyOf(directDependencies);
        accumulatedDependencies = List.copyOf(accumulatedDependencies);
        Objects.requireNonNull(writeRadius, "writeRadius");
        Objects.requireNonNull(task, "task");
        if (targetStatus == SectionStatus.EMPTY) {
            throw new IllegalArgumentException("EMPTY is not a generation step");
        }
    }

    public int accumulatedRadiusOf(SectionStatus status) {
        for (SectionDependency dependency : this.accumulatedDependencies) {
            if (dependency.status() == status) {
                return Math.max(dependency.radius().horizontal(), dependency.radius().vertical());
            }
        }
        return -1;
    }
}
