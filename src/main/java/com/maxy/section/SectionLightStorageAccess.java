package com.maxy.section;

public interface SectionLightStorageAccess {
    void maxy$disableSection(long sectionPos);

    void maxy$enableSection(long sectionPos);

    void maxy$resetSectionData(long sectionPos, boolean keepData);
}
