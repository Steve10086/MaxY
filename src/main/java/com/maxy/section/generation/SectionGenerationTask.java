package com.maxy.section.generation;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

public final class SectionGenerationTask {
    private final SectionPyramid pyramid;

    public SectionGenerationTask(SectionPyramid pyramid) {
        if (pyramid == null) {
            throw new NullPointerException("pyramid");
        }
        this.pyramid = pyramid;
    }

    public GenerationPlan plan(long centerSection, SectionStatus targetStatus) {
        SectionStep targetStep = this.pyramid.getStepTo(targetStatus);
        if (targetStep == null) {
            throw new IllegalArgumentException("No section step for " + targetStatus);
        }

        Set<Long> positions = new LinkedHashSet<>();
        for (SectionDependency dependency : targetStep.accumulatedDependencies()) {
            addWindow(positions, centerSection, dependency.radius());
        }

        return new GenerationPlan(
                centerSection,
                targetStatus,
                this.pyramid.stepsThrough(targetStatus),
                List.copyOf(positions));
    }

    private static void addWindow(Set<Long> result, long center, SectionGenerationRadius radius) {
        int centerX = SectionPosKey.x(center);
        int centerY = SectionPosKey.y(center);
        int centerZ = SectionPosKey.z(center);
        for (int x = centerX - radius.horizontal(); x <= centerX + radius.horizontal(); x++) {
            for (int y = centerY - radius.vertical(); y <= centerY + radius.vertical(); y++) {
                for (int z = centerZ - radius.horizontal(); z <= centerZ + radius.horizontal(); z++) {
                    result.add(SectionPosKey.asLong(x, y, z));
                }
            }
        }
    }

    public record GenerationPlan(
            long centerSection,
            SectionStatus targetStatus,
            List<SectionStep> steps,
            List<Long> dependencyPositions) {
        public int stepCount() {
            return this.steps.size();
        }

        public int dependencyCount() {
            return this.dependencyPositions.size();
        }
    }
}
