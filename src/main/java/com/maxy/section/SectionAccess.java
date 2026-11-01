package com.maxy.section;

public interface SectionAccess {
    long getPos();

    SectionStatus getStatus();

    boolean isEmpty();
}
