package com.maxy.section;

public interface SectionLightStorageAccess {
    void maxy$disableSection(long sectionPos);

    void maxy$enableSection(long sectionPos);

    boolean maxy$hasQueuedData(long sectionPos);
}
