package com.maxy.section.store;

import java.util.Objects;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

public final class SectionData {
    private final long pos;
    private SectionStatus status;
    private SectionAccess access;
    private boolean dirty;
    private long lastAccessTick;

    public SectionData(long pos, SectionStatus status) {
        this(pos, status, null);
    }

    public SectionData(long pos, SectionStatus status, SectionAccess access) {
        this.pos = pos;
        this.status = Objects.requireNonNull(status, "status");
        this.access = access;
    }

    public long getPos() {
        return this.pos;
    }

    public SectionStatus getStatus() {
        return this.status;
    }

    public void setStatus(SectionStatus status) {
        this.status = Objects.requireNonNull(status, "status");
    }

    public SectionAccess getAccess() {
        return this.access;
    }

    public void setAccess(SectionAccess access) {
        this.access = access;
    }

    public boolean isDirty() {
        return this.dirty;
    }

    public void setDirty(boolean dirty) {
        this.dirty = dirty;
    }

    public void markDirty() {
        this.dirty = true;
    }

    public void clearDirty() {
        this.dirty = false;
    }

    public long getLastAccessTick() {
        return this.lastAccessTick;
    }

    public void setLastAccessTick(long lastAccessTick) {
        this.lastAccessTick = lastAccessTick;
    }

    public void touch(long tick) {
        this.lastAccessTick = tick;
    }

    public boolean isEmpty() {
        return this.access == null || this.access.isEmpty();
    }
}
