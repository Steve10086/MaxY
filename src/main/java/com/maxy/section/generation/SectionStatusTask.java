package com.maxy.section.generation;

import java.util.concurrent.CompletableFuture;

import com.maxy.section.SectionAccess;

@FunctionalInterface
public interface SectionStatusTask {
    CompletableFuture<SectionAccess> apply(SectionGenerationContext context, SectionAccess access);
}
