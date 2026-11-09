package com.maxy.section;

import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;

public final class SectionTicketType<T> {
    public static final SectionTicketType<UUID> PLAYER =
            new SectionTicketType<>("PLAYER", Comparator.<UUID>naturalOrder(), 0L);
    public static final SectionTicketType<UUID> FORCED =
            new SectionTicketType<>("FORCED", Comparator.<UUID>naturalOrder(), 0L);
    public static final SectionTicketType<UUID> SIMULATION =
            new SectionTicketType<>("SIMULATION", Comparator.<UUID>naturalOrder(), 0L);
    public static final SectionTicketType<UUID> BLOCK_SIMULATION =
            new SectionTicketType<>("BLOCK_SIMULATION", Comparator.<UUID>naturalOrder(), 0L);
    public static final SectionTicketType<Long> ACTIVE =
            new SectionTicketType<>("ACTIVE", Comparator.<Long>naturalOrder(), 0L);
    public static final SectionTicketType<Long> ACCESS =
            new SectionTicketType<>("ACCESS", Comparator.<Long>naturalOrder(), 100L);
    public static final SectionTicketType<Long> UNKNOWN =
            new SectionTicketType<>("UNKNOWN", Comparator.<Long>naturalOrder(), 1L);

    private final String name;
    private final Comparator<T> comparator;
    private final long timeout;

    private SectionTicketType(String name, Comparator<T> comparator, long timeout) {
        this.name = Objects.requireNonNull(name, "name");
        this.comparator = Objects.requireNonNull(comparator, "comparator");
        this.timeout = timeout;
    }

    public static <T> SectionTicketType<T> create(String name, Comparator<T> comparator, long timeout) {
        return new SectionTicketType<>(name, comparator, timeout);
    }

    public String name() {
        return this.name;
    }

    public Comparator<T> getComparator() {
        return this.comparator;
    }

    public long timeout() {
        return this.timeout;
    }

    @Override
    public String toString() {
        return this.name;
    }
}
