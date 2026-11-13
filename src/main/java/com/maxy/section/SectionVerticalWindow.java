package com.maxy.section;

/**
 * Pure vertical-window math shared by the runtime and the code-level scaling tests.
 *
 * <p>This class deliberately has no Minecraft dependency so the height-independence formula can be
 * tested without booting a level. It does not grant access to a column; it only bounds the active
 * set that a view may create.</p>
 */
public final class SectionVerticalWindow {
    private SectionVerticalWindow() {
    }

    /**
     * Upper bound for a single view's vertical radius. One section is always left inactive so a
     * single view can never claim the whole configured column.
     */
    public static int maxVerticalRadius(int sectionsCount) {
        return Math.max(0, (sectionsCount - 2) / 2);
    }

    public static int radiusY(int sectionsCount, int requestedRadius) {
        return Math.min(Math.max(0, requestedRadius), maxVerticalRadius(sectionsCount));
    }
}
