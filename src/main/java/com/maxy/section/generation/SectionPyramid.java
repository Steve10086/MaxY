package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.maxy.section.SectionStatus;

public final class SectionPyramid {
    private final List<SectionStep> steps;
    private final Map<SectionStatus, SectionStep> stepsByStatus;

    public SectionPyramid(List<SectionStep> steps) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("Section pyramid requires at least one step");
        }

        List<SectionStep> ordered = new ArrayList<>(steps);
        Map<SectionStatus, SectionStep> indexed = new EnumMap<>(SectionStatus.class);
        int previousIndex = SectionStatus.EMPTY.getIndex();
        for (SectionStep step : ordered) {
            Objects.requireNonNull(step, "step");
            if (step.targetStatus().getIndex() <= previousIndex) {
                throw new IllegalArgumentException("Section steps must be in ascending status order");
            }
            if (indexed.put(step.targetStatus(), step) != null) {
                throw new IllegalArgumentException("Duplicate section step: " + step.targetStatus());
            }
            previousIndex = step.targetStatus().getIndex();
        }

        this.steps = List.copyOf(ordered);
        this.stepsByStatus = Map.copyOf(indexed);
    }

    public List<SectionStep> steps() {
        return this.steps;
    }

    public SectionStep getStepTo(SectionStatus target) {
        return this.stepsByStatus.get(target);
    }

    public List<SectionStep> stepsThrough(SectionStatus target) {
        List<SectionStep> result = new ArrayList<>();
        for (SectionStep step : this.steps) {
            if (step.targetStatus().isOrBefore(target)) {
                result.add(step);
            }
        }
        return List.copyOf(result);
    }
}
