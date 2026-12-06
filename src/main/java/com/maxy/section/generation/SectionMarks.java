package com.maxy.section.generation;

import java.util.Arrays;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/**
 * What the level knows about each section's generation, two bits per section kept per column: COMPLETED (its FEATURES
 * ran and every write routed to it afterwards is a late write) and EMPTY (it came out of generation, or was left by
 * its players, as only air). An empty section needs none of the generation steps again: it is air whatever the noise,
 * the carvers and the features would say, so a section that is regenerated only to find that out costs nothing.
 * Vanilla has no such mark because a chunk is never only air; sections, above all in a world of great height, are.
 *
 * <p>A column's marks are bit sets over section Y from a base height, so a column dived through costs one bit per
 * section in place of a hash-set entry. Not thread safe: the write bus guards it.</p>
 */
public final class SectionMarks {
    private static final long[] NONE = new long[0];

    private static final class Column {
        /** Section Y of bit 0: a multiple of 64. */
        int base;
        long[] done = NONE;
        /** Always a subset of {@link #done}. */
        long[] empty = NONE;

        Column copy() {
            Column copy = new Column();
            copy.base = this.base;
            copy.done = this.done.clone();
            copy.empty = this.empty.clone();
            return copy;
        }

        void ensure(int y) {
            if (this.done.length == 0) {
                this.base = Math.floorDiv(y, 64) * 64;
                this.done = new long[1];
                this.empty = new long[1];
                return;
            }
            if (y < this.base) {
                int newBase = Math.floorDiv(y, 64) * 64;
                int shift = (this.base - newBase) / 64;
                long[] done = new long[this.done.length + shift];
                long[] empty = new long[done.length];
                System.arraycopy(this.done, 0, done, shift, this.done.length);
                System.arraycopy(this.empty, 0, empty, shift, this.empty.length);
                this.base = newBase;
                this.done = done;
                this.empty = empty;
            } else if (y >= this.base + this.done.length * 64) {
                int words = (y - this.base) / 64 + 1;
                this.done = Arrays.copyOf(this.done, words);
                this.empty = Arrays.copyOf(this.empty, words);
            }
        }

        boolean get(long[] bits, int y) {
            int bit = y - this.base;
            return bit >= 0 && bit < bits.length * 64 && (bits[bit >> 6] >>> (bit & 63) & 1L) != 0L;
        }

        void set(long[] bits, int y, boolean value) {
            int bit = y - this.base;
            if (value) {
                bits[bit >> 6] |= 1L << (bit & 63);
            } else {
                bits[bit >> 6] &= ~(1L << (bit & 63));
            }
        }

        boolean isBlank() {
            for (long word : this.done) {
                if (word != 0L) {
                    return false;
                }
            }
            return true;
        }
    }

    private final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>();

    private static long columnOf(long sectionKey) {
        return ChunkPos.asLong(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
    }

    public boolean completed(long sectionKey) {
        Column column = this.columns.get(columnOf(sectionKey));
        return column != null && column.get(column.done, SectionPos.y(sectionKey));
    }

    public boolean empty(long sectionKey) {
        Column column = this.columns.get(columnOf(sectionKey));
        return column != null && column.get(column.empty, SectionPos.y(sectionKey));
    }

    /** Marks the section completed, and empty or not as it stands now. */
    public void complete(long sectionKey, boolean empty) {
        Column column = this.columns.computeIfAbsent(columnOf(sectionKey), ignored -> new Column());
        int y = SectionPos.y(sectionKey);
        column.ensure(y);
        column.set(column.done, y, true);
        column.set(column.empty, y, empty);
    }

    /** Sets the empty mark of a completed section; a section that is not completed has none. */
    public void setEmpty(long sectionKey, boolean empty) {
        Column column = this.columns.get(columnOf(sectionKey));
        if (column != null && column.get(column.done, SectionPos.y(sectionKey))) {
            column.set(column.empty, SectionPos.y(sectionKey), empty);
        }
    }

    public void remove(long sectionKey) {
        long columnKey = columnOf(sectionKey);
        Column column = this.columns.get(columnKey);
        if (column == null) {
            return;
        }
        int y = SectionPos.y(sectionKey);
        if (column.get(column.done, y)) {
            column.set(column.done, y, false);
            column.set(column.empty, y, false);
            if (column.isBlank()) {
                this.columns.remove(columnKey);
            }
        }
    }

    public void removeColumn(long columnKey) {
        this.columns.remove(columnKey);
    }

    public void clear() {
        this.columns.clear();
    }

    /** Longs held by the bit sets, for the size reports. */
    public long words() {
        long words = 0;
        for (Column column : this.columns.values()) {
            words += column.done.length * 2L;
        }
        return words;
    }

    public int columnCount() {
        return this.columns.size();
    }

    public long completedCount() {
        long count = 0;
        for (Column column : this.columns.values()) {
            for (long word : column.done) {
                count += Long.bitCount(word);
            }
        }
        return count;
    }

    public long emptyCount() {
        long count = 0;
        for (Column column : this.columns.values()) {
            for (long word : column.empty) {
                count += Long.bitCount(word);
            }
        }
        return count;
    }

    /** Takes a copy of every column of {@code other}, replacing this one's columns of the same key. */
    public void addAll(SectionMarks other) {
        for (Long2ObjectMap.Entry<Column> entry : other.columns.long2ObjectEntrySet()) {
            this.columns.put(entry.getLongKey(), entry.getValue().copy());
        }
    }

    public SectionMarks copy() {
        SectionMarks copy = new SectionMarks();
        for (Long2ObjectMap.Entry<Column> entry : this.columns.long2ObjectEntrySet()) {
            copy.columns.put(entry.getLongKey(), entry.getValue().copy());
        }
        return copy;
    }

    /**
     * The save format: per column its key, base, word count and then the two bit sets, with blank words at either end
     * left out.
     */
    public long[] export() {
        int size = 0;
        long[] first = new long[this.columns.size()];
        int[] counts = new int[this.columns.size()];
        int index = 0;
        for (Column column : this.columns.values()) {
            int low = 0;
            int high = column.done.length;
            while (low < high && column.done[low] == 0L) {
                low++;
            }
            while (high > low && column.done[high - 1] == 0L) {
                high--;
            }
            first[index] = low;
            counts[index] = high - low;
            size += 3 + 2 * (high - low);
            index++;
        }
        long[] out = new long[size];
        int at = 0;
        index = 0;
        for (Long2ObjectMap.Entry<Column> entry : this.columns.long2ObjectEntrySet()) {
            Column column = entry.getValue();
            int low = (int) first[index];
            int count = counts[index];
            index++;
            if (count == 0) {
                continue;
            }
            out[at++] = entry.getLongKey();
            out[at++] = column.base + low * 64L;
            out[at++] = count;
            System.arraycopy(column.done, low, out, at, count);
            at += count;
            System.arraycopy(column.empty, low, out, at, count);
            at += count;
        }
        return at == out.length ? out : Arrays.copyOf(out, at);
    }

    /** Reads {@link #export}'s format (a column with no words left is not written). */
    public static SectionMarks fromExport(long[] data) {
        SectionMarks marks = new SectionMarks();
        int at = 0;
        while (at + 3 <= data.length) {
            long columnKey = data[at++];
            int base = (int) data[at++];
            int count = (int) data[at++];
            if (count < 0 || at + 2L * count > data.length) {
                break;
            }
            Column column = new Column();
            column.base = base;
            column.done = Arrays.copyOfRange(data, at, at + count);
            column.empty = Arrays.copyOfRange(data, at + count, at + 2 * count);
            at += 2 * count;
            marks.columns.put(columnKey, column);
        }
        return marks;
    }

    /** Adds the sections of the older save format (a list of completed section keys, none of them known empty). */
    public void addCompleted(long[] sectionKeys) {
        for (long key : sectionKeys) {
            this.complete(key, false);
        }
    }
}
