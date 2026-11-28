package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.junit.jupiter.api.Test;

class FarShellTest {
    private final LongOpenHashSet held = new LongOpenHashSet();
    private int adds;
    private int removes;
    private final FarShell shell = new FarShell(new FarShell.Tickets() {
        @Override
        public void add(long column) {
            assertTrue(FarShellTest.this.held.add(column), "a column's ticket is added once");
            FarShellTest.this.adds++;
        }

        @Override
        public void remove(long column) {
            assertTrue(FarShellTest.this.held.remove(column), "only a held column's ticket is removed");
            FarShellTest.this.removes++;
        }
    });

    /** The held square is one wider than asked and stays put while the view is within one chunk of its centre. */
    @Test
    void steppingBackAndForthChangesNoTicket() {
        UUID view = UUID.randomUUID();
        this.shell.update(view, 0, 0, 1);
        assertEquals(25, this.held.size(), "radius 1 held as 2");
        this.shell.update(view, 1, 0, 1);
        this.shell.update(view, 0, 0, 1);
        this.shell.update(view, 1, 1, 1);
        assertEquals(25, this.adds);
        assertEquals(0, this.removes);

        this.shell.update(view, 2, 0, 1);
        assertEquals(25, this.held.size());
        assertEquals(10, this.removes, "a move of two chunks drops two edge columns of five");
        assertFalse(this.held.contains(FarShell.column(-2, 0)));
        assertTrue(this.held.contains(FarShell.column(4, 0)));
    }

    /** Two views share a ticket per column: one leaving does not release a column the other still covers. */
    @Test
    void anOverlapIsReleasedOnlyByTheLastView() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        this.shell.update(first, 0, 0, 0);
        this.shell.update(second, 1, 0, 0);
        assertEquals(12, this.held.size(), "two 3x3 squares overlapping in 6 columns");

        this.shell.remove(first);
        assertEquals(9, this.held.size());
        assertTrue(this.held.contains(FarShell.column(0, 0)), "still covered by the second view");
        assertFalse(this.held.contains(FarShell.column(-1, 0)));

        this.shell.remove(second);
        assertEquals(0, this.held.size());
        assertEquals(0, this.shell.heldColumns());
    }

    @Test
    void clearRemovesEveryTicket() {
        this.shell.update(UUID.randomUUID(), 0, 0, 1);
        this.shell.update(UUID.randomUUID(), 5, 5, 1);
        this.shell.clear();
        assertEquals(0, this.held.size());
        assertEquals(0, this.shell.heldColumns());
    }
}
