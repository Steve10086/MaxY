package com.maxy.section.generation;

import com.maxy.section.SectionAccess;

@FunctionalInterface
public interface SectionGenerationContextFactory {
    SectionGenerationContext create(SectionStep step, long sectionPos, SectionAccess access);
}
