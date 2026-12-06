package com.maxy.section;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * The columns each view's far ring reads metadata for: a square of chunks around the view, held by one ticket per
 * column the way vanilla holds its view distance. The squares move with their views, so a column is held while any
 * view covers it, and released once, by the last view that leaves it.
 *
 * <p>Without it each column's metadata request held its own 17x17 neighbourhood with a short-lived ticket: one
 * request's ticket dropped chunks the next request's ticket raised again, and the revived chunks re-queued their
 * pending unload every tick (audit 12.26).</p>
 *
 * <p>Pure bookkeeping: the caller supplies the ticket operations. Server thread only.</p>
 */
public final class FarShell {
    /** Adds or removes the ticket of one column (packed as vanilla's {@code ChunkPos.asLong}: {@link #column}). */
    public interface Tickets {
        void add(long column);

        void remove(long column);
    }

    private record Square(int x, int z, int radius) {
        boolean contains(int columnX, int columnZ) {
            return Math.abs(columnX - this.x) <= this.radius && Math.abs(columnZ - this.z) <= this.radius;
        }
    }

    /** A column's key, packed as vanilla's {@code ChunkPos.asLong} (no Minecraft dependency here). */
    public static long column(int x, int z) {
        return x & 0xFFFFFFFFL | (z & 0xFFFFFFFFL) << 32;
    }

    private final Tickets tickets;
    /** The number of views whose square covers each held column. */
    private final Long2IntOpenHashMap views = new Long2IntOpenHashMap();
    private final Map<UUID, Square> squares = new HashMap<>();

    public FarShell(Tickets tickets) {
        this.tickets = tickets;
    }

    /**
     * The view at chunk ({@code x}, {@code z}) needs the columns within Chebyshev {@code radius}. The held square is
     * one chunk wider and moves only once the view is more than one chunk from its centre, so a view stepping back
     * and forth over a chunk edge changes no ticket.
     */
    public void update(UUID view, int x, int z, int radius) {
        Square previous = this.squares.get(view);
        int held = Math.max(0, radius) + 1;
        if (previous != null && previous.radius == held
                && Math.abs(x - previous.x) <= 1 && Math.abs(z - previous.z) <= 1) {
            return;
        }
        Square next = new Square(x, z, held);
        this.squares.put(view, next);
        // Acquire before releasing: a column in both squares never drops to zero views on the way.
        this.forEach(next, previous, true);
        if (previous != null) {
            this.forEach(previous, next, false);
        }
    }

    /** The view is gone: its columns are released. */
    public void remove(UUID view) {
        Square previous = this.squares.remove(view);
        if (previous != null) {
            this.forEach(previous, null, false);
        }
    }

    /** Every ticket is removed (the level is closing). */
    public void clear() {
        for (long column : this.views.keySet().toLongArray()) {
            this.tickets.remove(column);
        }
        this.views.clear();
        this.squares.clear();
    }

    /** Whether at least one view holds the column. */
    public boolean holds(long column) {
        return this.views.containsKey(column);
    }

    /** The number of columns held by at least one view. */
    public int heldColumns() {
        return this.views.size();
    }

    /** Acquires ({@code acquire}) or releases each column of {@code square} that is not in {@code except}. */
    private void forEach(Square square, Square except, boolean acquire) {
        for (int z = square.z - square.radius; z <= square.z + square.radius; z++) {
            for (int x = square.x - square.radius; x <= square.x + square.radius; x++) {
                if (except != null && except.contains(x, z)) {
                    continue;
                }
                long column = column(x, z);
                if (acquire) {
                    if (this.views.addTo(column, 1) == 0) {
                        this.tickets.add(column);
                    }
                } else if (this.views.addTo(column, -1) == 1) {
                    this.views.remove(column);
                    this.tickets.remove(column);
                }
            }
        }
    }
}
