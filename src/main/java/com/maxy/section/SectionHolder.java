package com.maxy.section;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class SectionHolder {
    private static final int STATUS_COUNT = SectionStatus.getStatusList().size();

    private final long pos;
    private volatile int ticketLevel;
    private volatile int queueLevel;
    private volatile AtomicReferenceArray<CompletableFuture<SectionResult<SectionAccess>>> futures;
    private final AtomicReference<SectionStatus> persistedStatus;
    private final AtomicInteger referenceCount;

    public SectionHolder(long pos) {
        this(pos, SectionLevel.MAX_LEVEL + 1);
    }

    public SectionHolder(long pos, int ticketLevel) {
        this.pos = pos;
        this.ticketLevel = ticketLevel;
        this.queueLevel = ticketLevel;
        this.persistedStatus = new AtomicReference<>(SectionStatus.EMPTY);
        this.referenceCount = new AtomicInteger();
    }

    public long getPos() {
        return this.pos;
    }

    public int getTicketLevel() {
        return this.ticketLevel;
    }

    public void setTicketLevel(int ticketLevel) {
        this.ticketLevel = ticketLevel;
    }

    public int getQueueLevel() {
        return this.queueLevel;
    }

    public void setQueueLevel(int queueLevel) {
        this.queueLevel = queueLevel;
    }

    public FullSectionStatus getFullStatus() {
        return SectionLevel.fullStatus(this.ticketLevel);
    }

    public boolean isFullStatusAtLeast(FullSectionStatus status) {
        return this.getFullStatus().isOrAfter(Objects.requireNonNull(status, "status"));
    }

    public SectionStatus getPersistedStatus() {
        return this.persistedStatus.get();
    }

    public void setPersistedStatus(SectionStatus status) {
        this.persistedStatus.set(Objects.requireNonNull(status, "status"));
    }

    public CompletableFuture<SectionResult<SectionAccess>> getFuture(SectionStatus status) {
        int index = Objects.requireNonNull(status, "status").getIndex();
        AtomicReferenceArray<CompletableFuture<SectionResult<SectionAccess>>> array = this.futures;
        return array == null ? null : array.get(index);
    }

    public void setFuture(SectionStatus status, CompletableFuture<SectionResult<SectionAccess>> future) {
        int index = Objects.requireNonNull(status, "status").getIndex();
        this.futuresOrCreate().set(index, future);
    }

    private AtomicReferenceArray<CompletableFuture<SectionResult<SectionAccess>>> futuresOrCreate() {
        AtomicReferenceArray<CompletableFuture<SectionResult<SectionAccess>>> array = this.futures;
        if (array != null) {
            return array;
        }

        synchronized (this) {
            array = this.futures;
            if (array == null) {
                array = new AtomicReferenceArray<>(STATUS_COUNT);
                this.futures = array;
            }

            return array;
        }
    }

    public boolean hasGenerationFuture() {
        AtomicReferenceArray<CompletableFuture<SectionResult<SectionAccess>>> array = this.futures;
        if (array == null) {
            return false;
        }

        for (int index = 0; index < STATUS_COUNT; index++) {
            if (array.get(index) != null) {
                return true;
            }
        }

        return false;
    }

    public SectionAccess getSectionIfPresent() {
        AtomicReferenceArray<CompletableFuture<SectionResult<SectionAccess>>> array = this.futures;
        if (array == null) {
            return null;
        }

        for (int index = STATUS_COUNT - 1; index >= 0; index--) {
            CompletableFuture<SectionResult<SectionAccess>> future = array.get(index);
            if (future != null && future.isDone() && !future.isCompletedExceptionally()) {
                SectionResult<SectionAccess> result = future.getNow(null);
                if (result != null && result.isSuccess()) {
                    return result.orElse(null);
                }
            }
        }

        return null;
    }

    public int acquireReference() {
        return this.referenceCount.incrementAndGet();
    }

    public int releaseReference() {
        int remaining = this.referenceCount.decrementAndGet();
        if (remaining < 0) {
            this.referenceCount.incrementAndGet();
            throw new IllegalStateException("SectionHolder " + this.pos + " released more references than acquired");
        }

        return remaining;
    }

    public int getReferenceCount() {
        return this.referenceCount.get();
    }

    public boolean isInLevelGraph() {
        return this.ticketLevel <= SectionLevel.MAX_LEVEL;
    }

    public boolean isDataLevel() {
        return this.ticketLevel <= SectionLevel.FULL_SECTION_LEVEL;
    }

    public boolean isLoaded() {
        return SectionLevel.isLoaded(this.ticketLevel);
    }
}
