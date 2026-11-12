package com.maxy.section.generation;

import com.maxy.section.SectionStatus;

public record SectionDependency(SectionStatus status, SectionGenerationRadius radius) {
    public SectionDependency {
        if (status == null) {
            throw new NullPointerException("status");
        }
        if (radius == null) {
            throw new NullPointerException("radius");
        }
    }
}
