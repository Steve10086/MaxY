package com.maxy.section;

/**
 * Pure vertical-window math shared by the runtime and the code-level scaling tests.
 *
 * <p>This class deliberately has no Minecraft dependency so the height-independence formula can be
 * tested without booting a level. It does not grant access to a column; it only bounds the active
 * set that a view may create.</p>
 */
public final class SectionVerticalWindow {
    /**
     * The vertical view-distance cap: the most sections one view keeps active in a column, whatever the dimension's
     * height. It bounds a view's work, not storage: a chunk holds a section table by Y (ColumnSections) of any
     * span, so views at different heights of one column do not need to fit one window. Pure so it can be tested
     * without a level.
     */
    public static final int CAP = Math.max(4, Integer.getInteger("maxy.windowCap", 64));

    private SectionVerticalWindow() {
    }

    /**
     * Upper bound for a single view's vertical radius. One section is always left inactive so a
     * single view can never claim the whole configured column.
     */
    public static int maxVerticalRadius(int sectionsCount) {
        return Math.max(0, (Math.min(sectionsCount, CAP) - 2) / 2);
    }

    public static int radiusY(int sectionsCount, int requestedRadius) {
        return Math.min(Math.max(0, requestedRadius), maxVerticalRadius(sectionsCount));
    }
}
