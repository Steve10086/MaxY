package com.maxy.section.contract;

import java.util.Objects;

import com.maxy.section.SectionAccess;

/**
 * Per-section access guarded by a {@link LoadedSectionSet}.
 *
 * <p>The view has no column-wide enumeration surface; a caller can only request one
 * {@link SectionAccess} at a time, and an unloaded position throws instead of falling back to a
 * stored or empty section.</p>
 */
public final class SectionView {
    private final LoadedSectionSet loadedSections;
    private final LongFunction accessor;

    public SectionView(LoadedSectionSet loadedSections, LongFunction accessor) {
        this.loadedSections = Objects.requireNonNull(loadedSections, "loadedSections");
        this.accessor = Objects.requireNonNull(accessor, "accessor");
    }

    public LoadedSectionSet loadedSections() {
        return this.loadedSections;
    }

    public SectionAccess get(long sectionPos) {
        this.loadedSections.requireLoaded(sectionPos, "SectionView.get");
        SectionAccess access = this.accessor.apply(sectionPos);
        if (access == null || access.getPos() != sectionPos) {
            throw new SectionContractViolationException(
                    "SectionView.get returned no access for loaded section " + sectionPos);
        }

        return access;
    }

    @FunctionalInterface
    public interface LongFunction {
        SectionAccess apply(long sectionPos);
    }
}
