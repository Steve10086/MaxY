package com.maxy.section;

import java.util.ArrayList;
import java.util.List;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntRBTreeSet;

/**
 * One block column of a distant view, built from what the column declares to the far ring (see
 * {@code com.maxy.api.FarSections}): a section in {@code surface} holds what the generator makes there, one in
 * {@code air} is open air, and one in neither is solid. Used for distant terrain generation (Distant Horizons). Its cost
 * follows what is declared, not the world's height.
 *
 * <p>Pure logic with no Minecraft dependency: the caller supplies what is at a block.</p>
 */
public final class FarColumns {
    /** Blocks between two samples; something thinner than this can be missed. */
    private static final int STEP = 8;

    private FarColumns() {
    }

    public enum Kind { SOLID, FLUID, AIR }

    /** A run of one kind, {@code [bottom, top)} in blocks. */
    public record Segment(int bottom, int top, Kind kind) {
    }

    /** What is at a block Y of the column. */
    public interface Sampler {
        Kind at(int y);
    }

    /**
     * The column's segments from {@code minY} to {@code maxY} (both multiples of 16), bottom up and without gaps.
     *
     * @param surface the section Ys that hold terrain; a section in both sets is one of these
     * @param air the section Ys that are open air
     */
    public static List<Segment> segments(int minY, int maxY, int[] surface, SectionRangeSet air, Sampler sampler) {
        int minSection = minY >> 4;
        int maxSection = maxY >> 4;
        IntOpenHashSet held = new IntOpenHashSet(surface);
        // The sections at which the declaration can change; between two of them it is one thing.
        IntRBTreeSet changes = new IntRBTreeSet();
        changes.add(minSection);
        changes.add(maxSection);
        for (int y : surface) {
            changes.add(y);
            changes.add(y + 1);
        }
        air.boundaries(changes::add);

        List<Segment> segments = new ArrayList<>();
        int section = minSection;
        for (it.unimi.dsi.fastutil.ints.IntBidirectionalIterator each = changes.iterator(minSection); each.hasNext()
                && section < maxSection;) {
            int next = Math.min(maxSection, each.nextInt());
            if (held.contains(section)) {
                sample(section << 4, next << 4, sampler, segments);
            } else {
                add(segments, section << 4, next << 4, air.contains(section) ? Kind.AIR : Kind.SOLID);
            }
            section = next;
        }
        return segments;
    }

    /** Appends the runs of {@code [bottom, top)}: a sample every few blocks, each change located between two. */
    private static void sample(int bottom, int top, Sampler sampler, List<Segment> out) {
        Kind kind = sampler.at(bottom);
        int start = bottom;
        int previous = bottom;
        while (previous < top - 1) {
            int next = Math.min(previous + STEP, top - 1);
            if (sampler.at(next) == kind) {
                previous = next;
                continue;
            }
            // The first block after previous that is something else.
            int low = previous;
            int high = next;
            while (high - low > 1) {
                int middle = Math.floorDiv(low + high, 2);
                if (sampler.at(middle) == kind) {
                    low = middle;
                } else {
                    high = middle;
                }
            }
            add(out, start, high, kind);
            start = high;
            kind = sampler.at(high);
            previous = high;
        }
        add(out, start, top, kind);
    }

    /**
     * A column's terrain heights within {@code [minY, maxY)}, as {@code {floor, top}}: the first Y above its highest
     * block that is not air, and above its highest solid one (the bed, under a fluid). {@code minY} when it has none.
     * Stepped down from the top, so a thing thinner than the step can be missed.
     */
    public static int[] heights(int minY, int maxY, Sampler sampler) {
        int top = highest(minY, maxY, sampler, false);
        int floor = top > minY && sampler.at(top - 1) == Kind.FLUID ? highest(minY, top, sampler, true) : top;
        return new int[] {floor, top};
    }

    private static int highest(int minY, int maxY, Sampler sampler, boolean solidOnly) {
        for (int y = maxY - 1; ; y -= STEP) {
            int at = Math.max(minY, y);
            if (counts(sampler.at(at), solidOnly)) {
                // The blocks skipped since the last sample, from the top.
                for (int above = Math.min(maxY - 1, at + STEP - 1); above > at; above--) {
                    if (counts(sampler.at(above), solidOnly)) {
                        return above + 1;
                    }
                }
                return at + 1;
            }
            if (at == minY) {
                return minY;
            }
        }
    }

    private static boolean counts(Kind kind, boolean solidOnly) {
        return solidOnly ? kind == Kind.SOLID : kind != Kind.AIR;
    }

    /**
     * The default surface range of each column of a {@code side} by {@code side} grid: the lowest floor and the highest
     * top among it and its neighbours, so that a column under something its neighbours see past still holds what is
     * below. {@code heights} holds {@link #heights} per column, row by row.
     */
    public static int[][] around(int[][] heights, int side) {
        int[][] ranges = new int[heights.length][];
        for (int row = 0; row < side; row++) {
            for (int column = 0; column < side; column++) {
                int lowest = Integer.MAX_VALUE;
                int highest = Integer.MIN_VALUE;
                for (int r = Math.max(0, row - 1); r <= Math.min(side - 1, row + 1); r++) {
                    for (int c = Math.max(0, column - 1); c <= Math.min(side - 1, column + 1); c++) {
                        lowest = Math.min(lowest, heights[r * side + c][0]);
                        highest = Math.max(highest, heights[r * side + c][1]);
                    }
                }
                ranges[row * side + column] = new int[] {lowest, highest};
            }
        }
        return ranges;
    }

    /** Appends a run, joining it to the last one when that is of the same kind; an empty run is dropped. */
    public static void add(List<Segment> segments, int bottom, int top, Kind kind) {
        if (top <= bottom) {
            return;
        }
        int last = segments.size() - 1;
        if (last >= 0 && segments.get(last).kind() == kind) {
            segments.set(last, new Segment(segments.get(last).bottom(), top, kind));
        } else {
            segments.add(new Segment(bottom, top, kind));
        }
    }

    /**
     * The column {@code t} of the way from {@code a} to {@code b}: the boundaries move linearly when both have the same
     * kinds in the same order, else it is the nearer one.
     */
    public static List<Segment> blend(List<Segment> a, List<Segment> b, double t) {
        boolean alike = a.size() == b.size();
        for (int i = 0; alike && i < a.size(); i++) {
            alike = a.get(i).kind() == b.get(i).kind();
        }
        if (!alike) {
            return t < 0.5 ? a : b;
        }
        List<Segment> result = new ArrayList<>(a.size());
        for (int i = 0; i < a.size(); i++) {
            add(result,
                    (int) Math.round(a.get(i).bottom() + (b.get(i).bottom() - a.get(i).bottom()) * t),
                    (int) Math.round(a.get(i).top() + (b.get(i).top() - a.get(i).top()) * t),
                    a.get(i).kind());
        }
        return result;
    }
}
