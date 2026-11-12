package com.maxy.section.generation;

import java.util.function.Supplier;

import com.maxy.section.SectionAccess;

public interface SectionGenerationContext {
    long sectionPos();

    SectionAccess access();

    ColumnGenerationContext column();

    <T> T deferred(long key, Supplier<T> supplier);
}
