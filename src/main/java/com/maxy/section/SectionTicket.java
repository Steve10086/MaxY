package com.maxy.section;

import java.util.Comparator;
import java.util.Objects;

public final class SectionTicket<T> implements Comparable<SectionTicket<?>> {
    private final SectionTicketType<T> type;
    private final int ticketLevel;
    private final T key;
    private final boolean forceTicks;
    private long createdTick;

    public SectionTicket(SectionTicketType<T> type, int ticketLevel, T key, boolean forceTicks) {
        this.type = Objects.requireNonNull(type, "type");
        this.ticketLevel = ticketLevel;
        this.key = Objects.requireNonNull(key, "key");
        this.forceTicks = forceTicks;
    }

    public SectionTicketType<T> getType() {
        return this.type;
    }

    public int getTicketLevel() {
        return this.ticketLevel;
    }

    public T getKey() {
        return this.key;
    }

    public boolean isForceTicks() {
        return this.forceTicks;
    }

    public long getCreatedTick() {
        return this.createdTick;
    }

    void refreshCreatedTick(long currentTick) {
        this.createdTick = currentTick;
    }

    public boolean timedOut(long currentTick) {
        return this.type.timeout() != 0L
                && currentTick - this.createdTick > this.type.timeout();
    }

    @Override
    public int compareTo(SectionTicket<?> other) {
        int levelComparison = Integer.compare(this.ticketLevel, other.ticketLevel);
        if (levelComparison != 0) {
            return levelComparison;
        }

        int typeComparison = this.type.name().compareTo(other.type.name());
        if (typeComparison != 0) {
            return typeComparison;
        }

        return compareKeys(this.type, this.key, other.key);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static int compareKeys(SectionTicketType<?> type, Object first, Object second) {
        Comparator comparator = type.getComparator();
        return comparator.compare(first, second);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SectionTicket<?> ticket)) {
            return false;
        }

        return this.ticketLevel == ticket.ticketLevel
                && this.forceTicks == ticket.forceTicks
                && Objects.equals(this.type, ticket.type)
                && Objects.equals(this.key, ticket.key);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.type, this.ticketLevel, this.key, this.forceTicks);
    }

    @Override
    public String toString() {
        return "SectionTicket[" + this.type + ", " + this.ticketLevel + ", " + this.key
                + ", forceTicks=" + this.forceTicks + "]";
    }
}
