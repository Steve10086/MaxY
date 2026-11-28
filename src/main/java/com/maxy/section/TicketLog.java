package com.maxy.section;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.Ticket;
import net.minecraft.util.SortedArraySet;
import net.minecraft.world.level.ChunkPos;

/**
 * TEMP measurement (12.42): the last ticket operations per column (see DistanceManagerTicketLogMixin), and whether the
 * vanilla ticket tracker's level at the column agrees with the level its tickets imply within 8 chunks. Remove after.
 */
public final class TicketLog {
    private static final int KEEP = 12;
    private static final Long2ObjectOpenHashMap<ArrayDeque<String>> OPS = new Long2ObjectOpenHashMap<>();
    private static final LongOpenHashSet DIVERGED = new LongOpenHashSet();
    private static Field trackerField;
    private static Method trackerLevel;
    private static Field ticketsField;

    private TicketLog() {
    }

    private static final java.util.concurrent.atomic.AtomicLong OFF_THREAD = new java.util.concurrent.atomic.AtomicLong();
    private static final ArrayDeque<String> OFF_THREAD_SAMPLES = new ArrayDeque<>();

    /** Ticket operations made off the server thread (vanilla's ticket tracker is not thread-safe). */
    public static synchronized String offThreadReport() {
        return "offThreadOps=" + OFF_THREAD.get() + " samples=" + String.join(" ; ", OFF_THREAD_SAMPLES);
    }

    public static synchronized void record(long column, String operation) {
        StackTraceElement[] stackNow = Thread.currentThread().getStackTrace();
        for (StackTraceElement frame : stackNow) {
            if (frame.getMethodName().equals("runUpdates")) {
                REENTRANT.incrementAndGet();
                if (REENTRANT_SAMPLES.size() < 6) {
                    StringBuilder callers = new StringBuilder();
                    for (int i = 2; i < Math.min(stackNow.length, 14); i++) {
                        callers.append(stackNow[i].getClassName()).append('.').append(stackNow[i].getMethodName()).append(':').append(stackNow[i].getLineNumber()).append(' ');
                    }
                    REENTRANT_SAMPLES.add(operation + " <- " + callers);
                }
                break;
            }
        }
        String thread = Thread.currentThread().getName();
        if (!thread.startsWith("Server thread")) {
            OFF_THREAD.incrementAndGet();
            if (OFF_THREAD_SAMPLES.size() < 6) {
                OFF_THREAD_SAMPLES.add(thread + " " + operation);
            }
        }
        if (operation.startsWith("+") || operation.startsWith("-") || operation.startsWith("EXPIRE")) {
            RING_TIME[ringNext] = System.nanoTime();
            RING_COLUMN[ringNext] = column;
            RING_OP[ringNext] = operation;
            ringNext = (ringNext + 1) % RING_SIZE;
            ringCount = Math.min(ringCount + 1, RING_SIZE);
        }
        ArrayDeque<String> ops = OPS.computeIfAbsent(column, ignored -> new ArrayDeque<>());
        if (ops.size() >= KEEP) {
            ops.pollFirst();
        }
        ops.addLast((System.currentTimeMillis() % 1_000_000L) + " " + operation);
    }

    /** After a ticket operation on {@code column}: records the first point where the tracker's level diverges. */
    private static DistanceManager lastDistance;
    private static final java.util.concurrent.atomic.AtomicLong REENTRANT = new java.util.concurrent.atomic.AtomicLong();
    private static final ArrayDeque<String> REENTRANT_SAMPLES = new ArrayDeque<>();

    public static synchronized String reentrantReport() {
        return "reentrantOps=" + REENTRANT.get() + " samples=" + String.join(" ; ", REENTRANT_SAMPLES);
    }
    private static final Long2ObjectOpenHashMap<String> LAST_ASSIGN = new Long2ObjectOpenHashMap<>();
    private static int assignLogged;

    public static synchronized void check(DistanceManager distance, long column, String operation) {
        lastDistance = distance;
        ChunkPos center = new ChunkPos(column);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                checkOne(distance, ChunkPos.asLong(center.x + dx, center.z + dz), operation);
            }
        }
    }

    private static synchronized void checkOne(DistanceManager distance, long column, String operation) {
        try {
            if (trackerField == null) {
                trackerField = DistanceManager.class.getDeclaredField("ticketTracker");
                trackerField.setAccessible(true);
                ticketsField = DistanceManager.class.getDeclaredField("tickets");
                ticketsField.setAccessible(true);
            }
            Object tracker = trackerField.get(distance);
            if (trackerLevel == null) {
                trackerLevel = tracker.getClass().getDeclaredMethod("getLevel", long.class);
                trackerLevel.setAccessible(true);
            }
            Long2ObjectOpenHashMap<?> tickets = (Long2ObjectOpenHashMap<?>) ticketsField.get(distance);
            int tracked = (int) trackerLevel.invoke(tracker, column);
            int implied = impliedLevel(tickets, column);
            boolean diverged = tracked != implied;
            if (diverged && DIVERGED.add(column)) {
                record(column, "DIVERGED after " + operation + " tracker=" + tracked + " implied=" + implied);
            } else if (!diverged) {
                DIVERGED.remove(column);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            record(column, "check failed: " + failure);
        }
    }

    private static int impliedLevel(Long2ObjectOpenHashMap<?> tickets, long column) {
        ChunkPos at = new ChunkPos(column);
        int best = 46;
        for (int ring = 0; ring <= 8; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    Object set = tickets.get(ChunkPos.asLong(at.x + dx, at.z + dz));
                    if (set instanceof SortedArraySet<?> sorted && !sorted.isEmpty()) {
                        int level = ((Ticket<?>) sorted.first()).getTicketLevel();
                        best = Math.min(best, level + ring);
                    }
                }
            }
        }
        return Math.min(best, 46);
    }

    public static synchronized String describe(long column) {
        ArrayDeque<String> ops = OPS.get(column);
        return ops == null ? "no ticket operation recorded" : String.join(" ; ", ops);
    }

    private static final java.util.List<Long> EXPIRED = new java.util.ArrayList<>();

    /** Before vanilla's purge: records each timed-out ticket (the purge removes them without removeTicket). */
    public static synchronized void beforePurge(DistanceManager distance) {
        EXPIRED.clear();
        try {
            Field counterField = DistanceManager.class.getDeclaredField("ticketTickCounter");
            counterField.setAccessible(true);
            long counter = counterField.getLong(distance);
            Field ticketsField2 = DistanceManager.class.getDeclaredField("tickets");
            ticketsField2.setAccessible(true);
            Long2ObjectOpenHashMap<?> tickets = (Long2ObjectOpenHashMap<?>) ticketsField2.get(distance);
            for (var entry : tickets.long2ObjectEntrySet()) {
                for (Object ticketObject : (SortedArraySet<?>) entry.getValue()) {
                    Ticket<?> ticket = (Ticket<?>) ticketObject;
                    if (timedOut(ticket, counter)) {
                        record(entry.getLongKey(), "EXPIRE " + ticket.getType() + "@" + ticket.getTicketLevel());
                        EXPIRED.add(entry.getLongKey());
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            record(0L, "beforePurge failed: " + failure);
        }
    }

    /** After vanilla's purge: checks the tracker around each expired column. */
    public static synchronized void afterPurge(DistanceManager distance) {
        for (long column : EXPIRED) {
            checkOne(distance, column, "expiry");
        }
        EXPIRED.clear();
    }

    private static Method timedOutMethod;

    private static boolean timedOut(Ticket<?> ticket, long counter) throws ReflectiveOperationException {
        if (timedOutMethod == null) {
            timedOutMethod = Ticket.class.getDeclaredMethod("timedOut", long.class);
            timedOutMethod.setAccessible(true);
        }
        return (boolean) timedOutMethod.invoke(ticket, counter);
    }

    // ---- Ring of every ticket operation (add, remove, expiry), for the audit below. ----
    private static final int RING_SIZE = 400_000;
    private static final long[] RING_TIME = new long[RING_SIZE];
    private static final long[] RING_COLUMN = new long[RING_SIZE];
    private static final String[] RING_OP = new String[RING_SIZE];
    private static int ringNext;
    private static int ringCount;

    private static final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap FIRST_SEEN = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private static int auditCalls;
    private static Field computedLevelsField;

    /**
     * The audit: every 100 ticks (a census call every 20), with the ticket queue empty, every column whose tracker
     * level is 44 or lower must be implied by a ticket within 8 chunks. A column that is not is reported once, with the
     * ticket operations within 8 chunks of it in the last 60 seconds, most recent last.
     */
    public static synchronized String audit(DistanceManager distance, int queueSize,
            net.minecraft.server.level.ChunkMap chunkMap) {
        auditCalls++;
        if (auditCalls % 5 != 0) {
            return "";
        }
        if (queueSize != 0) {
            return " | audit skipped: tracker queue " + queueSize;
        }
        try {
            if (trackerField == null) {
                checkOne(distance, 0L, "init");
            }
            Object tracker = trackerField.get(distance);
            Long2ObjectOpenHashMap<?> tickets = (Long2ObjectOpenHashMap<?>) ticketsField.get(distance);
            long[] keys = ((com.maxy.mixin.ChunkMapStopAccessor) (Object) chunkMap).maxy$updatingChunkMap()
                    .keySet().toLongArray();
            long now = System.nanoTime();
            int checked = 0;
            int diverged = 0;
            int reported = 0;
            StringBuilder report = new StringBuilder();
            LongOpenHashSet present = new LongOpenHashSet();
            for (long column : keys) {
                int tracked = (int) trackerLevel.invoke(tracker, column);
                if (tracked > 44) {
                    continue;
                }
                checked++;
                int implied = impliedLevel(tickets, column);
                if (tracked == implied) {
                    continue;
                }
                present.add(column);
                diverged++;
                if (!FIRST_SEEN.containsKey(column)) {
                    FIRST_SEEN.put(column, now);
                    if (reported < 2) {
                        reported++;
                        report.append(" | FIRST ").append(new ChunkPos(column)).append(" tracker=").append(tracked)
                                .append(" tickets=").append(ticketsAround(tickets, column)).append(" near3: ").append(opsWithin(column, now, 3))
                                .append(" implied=").append(implied).append(" lastTo40: ").append(LAST_ASSIGN.get(column)).append(" levelHistory: ").append(levelHistory(column));
                    }
                }
            }
            FIRST_SEEN.keySet().retainAll(present);
            return " | audit holdersChecked=" + checked + " diverged=" + diverged + " firstSeenTotal=" + FIRST_SEEN.size() + report;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return " | audit failed: " + failure;
        }
    }


    private static final Long2ObjectOpenHashMap<ArrayDeque<String>> LEVELS = new Long2ObjectOpenHashMap<>();

    /** Every change of a holder's ticket level (old to new), with the method that made it, for the audit's report. */
    /** At each change to or from 40: the column's implied level, and each neighbour's tracked level against its implied one. */
    private static int patchLogged;

    /**
     * At each assignment of level 40 or 41: when the column's own implied level differs from the assigned one, and at
     * least three of its neighbours disagree with their implied levels, the event is logged (first 300 only), with
     * the neighbours' tracked and implied levels. Also keeps the last assignment to 40 per column for the audit report.
     */
    private static synchronized void snapshotAssignment(long column, int from, int to) {
        if (lastDistance == null || (to != 40 && to != 41) || trackerField == null) {
            return;
        }
        try {
            Object tracker = trackerField.get(lastDistance);
            Long2ObjectOpenHashMap<?> tickets = (Long2ObjectOpenHashMap<?>) ticketsField.get(lastDistance);
            ChunkPos at = new ChunkPos(column);
            int ownImplied = impliedLevel(tickets, column);
            StringBuilder misaligned = new StringBuilder();
            int count = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    long neighbour = ChunkPos.asLong(at.x + dx, at.z + dz);
                    int tracked = (int) trackerLevel.invoke(tracker, neighbour);
                    int implied = impliedLevel(tickets, neighbour);
                    if (tracked != implied) {
                        count++;
                        misaligned.append(String.format("(%d,%d) tracked=%d implied=%d; ", dx, dz, tracked, implied));
                    }
                }
            }
            String snapshot = String.format("ASSIGN %s %d->%d implied=%d neighboursMisaligned=%d %s", at, from, to,
                    ownImplied, count, misaligned);
            if (to == 40) {
                LAST_ASSIGN.put(column, snapshot);
            }
            if (ownImplied != to && count >= 3 && patchLogged < 300) {
                patchLogged++;
                com.maxy.MaxYMod.LOGGER.info("PATCH {} call={} opsBefore: {}", snapshot, patchLogged, patchLogged <= 2 ? "ringCount=" + ringCount + " " + opsWithin(column, System.nanoTime(), 40) : "-");
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            patchLogged += 0;
        }
    }

    public static synchronized void recordLevel(long column, int from, int to) {
        String levelThread = Thread.currentThread().getName();
        if (!levelThread.startsWith("Server thread")) {
            OFF_THREAD.incrementAndGet();
            if (OFF_THREAD_SAMPLES.size() < 6) {
                OFF_THREAD_SAMPLES.add(levelThread + " levelChange " + column(from, to));
            }
        }
        if (from == to) {
            return;
        }
        if (from == 40 || to == 40) {
            snapshotAssignment(column, from, to);
        }
        ArrayDeque<String> changes = LEVELS.computeIfAbsent(column, ignored -> new ArrayDeque<>());
        if (changes.size() >= 12) {
            changes.pollFirst();
        }
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        StringBuilder caller = new StringBuilder();
        for (int i = 2; i < Math.min(stack.length, 9); i++) {
            String name = stack[i].getClassName();
            if (name.startsWith("net.minecraft") || name.startsWith("com.maxy")) {
                caller.append(name.substring(name.lastIndexOf('.') + 1)).append('.').append(stack[i].getMethodName())
                        .append(':').append(stack[i].getLineNumber()).append(' ');
            }
        }
        changes.addLast((System.nanoTime() / 1_000_000L % 1_000_000L) + " " + from + "->" + to + " " + caller);
    }

    private static String column(int from, int to) {
        return from + "->" + to;
    }

    private static String levelHistory(long column) {
        ArrayDeque<String> changes = LEVELS.get(column);
        return changes == null ? "none" : String.join(" ; ", changes);
    }
    /** The ticket operations within {@code radius} chunks of the column, last 60 seconds, oldest first. */
    private static String opsWithin(long column, long now, int radius) {
        ChunkPos at = new ChunkPos(column);
        StringBuilder text = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < ringCount; i++) {
            int index = (ringNext - ringCount + i + RING_SIZE) % RING_SIZE;
            long time = RING_TIME[index];
            if (now - time > 60_000_000_000L) {
                continue;
            }
            ChunkPos other = new ChunkPos(RING_COLUMN[index]);
            int d = Math.max(Math.abs(other.x - at.x), Math.abs(other.z - at.z));
            if (d > radius) {
                continue;
            }
            shown++;
            if (shown <= 40) {
                text.append(String.format("[%.2fs d=%d (%d,%d) %s] ", (now - time) / 1e9, d,
                        other.x - at.x, other.z - at.z, RING_OP[index]));
            }
        }
        return shown == 0 ? "none" : "n=" + shown + " " + text;
    }

    /** The tickets now held by the column itself and its neighbours within 2 chunks (type@level). */
    private static String ticketsAround(Long2ObjectOpenHashMap<?> tickets, long column) {
        ChunkPos at = new ChunkPos(column);
        StringBuilder text = new StringBuilder();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                Object set = tickets.get(ChunkPos.asLong(at.x + dx, at.z + dz));
                if (set instanceof SortedArraySet<?> sorted) {
                    for (Object ticket : sorted) {
                        text.append(String.format("(%d,%d)%s ", dx, dz, ((Ticket<?>) ticket).getType() + "@"
                                + ((Ticket<?>) ticket).getTicketLevel()));
                    }
                }
            }
        }
        return text.length() == 0 ? "none" : text.toString();
    }

    private static String opsNear(long column, long now) {
        ChunkPos at = new ChunkPos(column);
        StringBuilder text = new StringBuilder();
        int shown = 0;
        // Oldest to newest among the ring's entries within 8 chunks of the column in the last 60 seconds.
        for (int i = 0; i < ringCount; i++) {
            int index = (ringNext - ringCount + i + RING_SIZE) % RING_SIZE;
            long time = RING_TIME[index];
            if (now - time > 60_000_000_000L) {
                continue;
            }
            ChunkPos other = new ChunkPos(RING_COLUMN[index]);
            if (Math.max(Math.abs(other.x - at.x), Math.abs(other.z - at.z)) > 8) {
                continue;
            }
            shown++;
            text.append(String.format("[%.1fs ago d=%d %s] ", (now - time) / 1e9,
                    Math.max(Math.abs(other.x - at.x), Math.abs(other.z - at.z)), RING_OP[index]));
        }
        return shown == 0 ? "none" : text.toString();
    }
}
