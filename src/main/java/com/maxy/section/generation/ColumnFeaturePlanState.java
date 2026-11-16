package com.maxy.section.generation;

/**
 * Per-column FEATURES plan state shared by every section session of a column.
 *
 * <p>Only one section performs the column-wide feature/structure placement. The resulting writes
 * are delivered to the target section immediately and to every other touched section through the
 * deferred-write bus. Other sections only drain their bucket; they never replay the feature
 * algorithm. A failed plan releases the claim so a later section can retry after its final-state
 * dependencies become available.</p>
 */
public final class ColumnFeaturePlanState {
    private boolean running;
    private boolean complete;

    public synchronized boolean isComplete() {
        return this.complete;
    }

    public synchronized boolean tryStart() {
        if (this.complete || this.running) {
            return false;
        }
        this.running = true;
        return true;
    }

    public synchronized void complete() {
        this.running = false;
        this.complete = true;
    }

    public synchronized void release() {
        this.running = false;
    }

    /**
     * Clears both the claim and the completed flag. A section rebuild changes the authoritative
     * content of the column, so the old plan can no longer be reused for a fresh FEATURES run.
     */
    public synchronized void reset() {
        this.running = false;
        this.complete = false;
    }
}
