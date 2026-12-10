package com.maxy.section;

import java.util.function.IntConsumer;

import it.unimi.dsi.fastutil.ints.AbstractIntSet;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

/**
 * A set of section Ys that is mostly one run: {@code [from, to)} plus and minus single sections. Its size in memory,
 * and the cost of {@code contains}, {@code add} and {@code remove}, do not depend on the length of the run. Iterating it
 * does.
 */
public final class SectionRangeSet extends AbstractIntSet {
    private final int from;
    private int to;
    /** Inside the run, taken out. */
    private final IntOpenHashSet removed = new IntOpenHashSet(0);
    /** Outside the run, put in. */
    private final IntOpenHashSet added = new IntOpenHashSet(0);

    public SectionRangeSet(int from, int to) {
        this.from = from;
        this.to = Math.max(from, to);
    }

    private boolean inRun(int y) {
        return y >= this.from && y < this.to;
    }

    @Override
    public boolean contains(int y) {
        return this.inRun(y) ? !this.removed.contains(y) : this.added.contains(y);
    }

    @Override
    public boolean add(int y) {
        return this.inRun(y) ? this.removed.remove(y) : this.added.add(y);
    }

    @Override
    public boolean remove(int y) {
        return this.inRun(y) ? this.removed.add(y) : this.added.remove(y);
    }

    @Override
    public int size() {
        return this.to - this.from - this.removed.size() + this.added.size();
    }

    @Override
    public void clear() {
        this.to = this.from;
        this.removed.clear();
        this.added.clear();
    }

    @Override
    public IntIterator iterator() {
        return new IntIterator() {
            private int next = SectionRangeSet.this.from;
            private final IntIterator extra = SectionRangeSet.this.added.iterator();
            private int last;
            private boolean lastExtra;

            @Override
            public boolean hasNext() {
                while (this.next < SectionRangeSet.this.to && SectionRangeSet.this.removed.contains(this.next)) {
                    this.next++;
                }
                return this.next < SectionRangeSet.this.to || this.extra.hasNext();
            }

            @Override
            public int nextInt() {
                if (!this.hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                this.lastExtra = this.next >= SectionRangeSet.this.to;
                this.last = this.lastExtra ? this.extra.nextInt() : this.next++;
                return this.last;
            }

            @Override
            public void remove() {
                if (this.lastExtra) {
                    this.extra.remove();
                } else {
                    SectionRangeSet.this.removed.add(this.last);
                }
            }
        };
    }

    /** Every Y at which membership can change, in no order: a few more than twice the changes made. */
    public void boundaries(IntConsumer out) {
        out.accept(this.from);
        out.accept(this.to);
        for (IntIterator each = this.removed.iterator(); each.hasNext();) {
            int y = each.nextInt();
            out.accept(y);
            out.accept(y + 1);
        }
        for (IntIterator each = this.added.iterator(); each.hasNext();) {
            int y = each.nextInt();
            out.accept(y);
            out.accept(y + 1);
        }
    }
}
