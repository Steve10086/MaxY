package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * Diagnostics: when each chunk's vanilla status tasks start, so the time a chunk spends between
 * statuses (its own work plus waiting for neighbours, mailboxes and main-thread hops) can be
 * compared between P3-managed columns and vanilla chunks ({@code /maxy gen timing}).
 */
public final class ChunkStatusTimeline {
    public static final String[] STAGES = {
        "structure_starts", "structure_refs", "biomes", "noise", "surface", "carvers",
        "features", "initialize_light", "light", "spawn", "full",
        // FULL task body starts on the main thread (LevelChunk.setFullStatus), MaxY onChunkLoad
        // starts, MaxY onChunkLoad returns.
        "main_start", "loaded", "load_done"
    };
    public static final int MAIN_START = 11;
    public static final int LOADED = 12;
    public static final int LOAD_DONE = 13;
    private static final LongAdder TICKS = new LongAdder();
    private static final LongAdder TICK_NANOS = new LongAdder();
    private static final LongAdder TICK_BUSY_NANOS = new LongAdder();

    private static final ConcurrentHashMap<Long, long[]> STARTS = new ConcurrentHashMap<>();
    /** TEMP measurement: the FULL stage index, the FULL-to-main-thread waits (count, sum, max; nanoseconds). */
    private static final int FULL_STAGE = 10;
    public static final java.util.concurrent.atomic.AtomicLong FULL_WAIT_N = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong FULL_WAIT_SUM = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong FULL_WAIT_MAX = new java.util.concurrent.atomic.AtomicLong();

    /** TEMP measurement: FULL tasks started but whose main-thread body has not started: count and the oldest age (ms). */
    public static String pendingFull() {
        long now = System.nanoTime();
        int count = 0;
        long oldest = 0L;
        for (long[] starts : STARTS.values()) {
            if (starts[FULL_STAGE] != 0 && starts[MAIN_START] == 0) {
                count++;
                oldest = Math.max(oldest, now - starts[FULL_STAGE]);
            }
        }
        return "pendingFull n=" + count + " oldestMs=" + oldest / 1_000_000L;
    }
    // [managed?1:0][stage] -> {total nanos from previous stage, count}
    private static final LongAdder[][][] INTERVALS = new LongAdder[2][STAGES.length][];

    static {
        for (int path = 0; path < 2; path++) {
            for (int stage = 0; stage < STAGES.length; stage++) {
                INTERVALS[path][stage] = new LongAdder[] {new LongAdder(), new LongAdder()};
            }
        }
    }

    private ChunkStatusTimeline() {
    }

    /** TEMP diagnostics: whether the chunk has already entered {@code stage} (the mark is kept until LOAD_DONE). */
    public static boolean reached(ServerLevel level, ChunkPos pos, int stage) {
        long key = pos.toLong() ^ ((long) System.identityHashCode(level) << 40);
        long[] starts = STARTS.get(key);
        return starts != null && starts[stage] != 0;
    }

    /** TEMP diagnostics: the stages a chunk has reached, with how long ago each was reached (ms). */
    public static String marks(ServerLevel level, ChunkPos pos) {
        long key = pos.toLong() ^ ((long) System.identityHashCode(level) << 40);
        long[] starts = STARTS.get(key);
        if (starts == null) {
            return "none";
        }
        long now = System.nanoTime();
        StringBuilder text = new StringBuilder();
        for (int stage = 0; stage < STAGES.length; stage++) {
            if (starts[stage] != 0) {
                text.append(STAGES[stage]).append('@').append((now - starts[stage]) / 1_000_000L).append("ms ");
            }
        }
        return text.toString().trim();
    }

    public static void mark(ServerLevel level, ChunkPos pos, int stage) {
        long key = pos.toLong() ^ ((long) System.identityHashCode(level) << 40);
        long now = System.nanoTime();
        long[] starts = STARTS.computeIfAbsent(key, ignored -> new long[STAGES.length]);
        starts[stage] = now;
        // TEMP measurement: how long a FULL conversion waited between its task start and its main-thread body.
        if (stage == MAIN_START && starts[FULL_STAGE] != 0) {
            long wait = now - starts[FULL_STAGE];
            FULL_WAIT_N.incrementAndGet();
            FULL_WAIT_SUM.addAndGet(wait);
            FULL_WAIT_MAX.accumulateAndGet(wait, Math::max);
        }
        for (int previous = stage - 1; previous >= 0; previous--) {
            if (starts[previous] != 0) {
                int path = SectionWorldgenEntry.isManaged(level) ? 1 : 0;
                INTERVALS[path][stage][0].add(now - starts[previous]);
                INTERVALS[path][stage][1].increment();
                break;
            }
        }
        if (stage == LOAD_DONE) {
            STARTS.remove(key);
        }
    }

    /** Server full-tick interval and its busy part (MinecraftServer.logFullTickTime). */
    public static void recordTick(long nanos, long busyNanos) {
        TICKS.increment();
        TICK_NANOS.add(nanos);
        TICK_BUSY_NANOS.add(Math.max(0L, busyNanos));
    }

    public static void reset() {
        STARTS.clear();
        TICKS.reset();
        TICK_NANOS.reset();
        TICK_BUSY_NANOS.reset();
        for (LongAdder[][] path : INTERVALS) {
            for (LongAdder[] stage : path) {
                stage[0].reset();
                stage[1].reset();
            }
        }
    }

    /** Average ms from the previous recorded status to each status, per path. */
    public static List<String> report() {
        List<String> lines = new ArrayList<>();
        lines.add("Chunk status timeline (avg ms waited since the previous status; vanilla | managed):");
        for (int stage = 1; stage < STAGES.length; stage++) {
            lines.add(String.format("  -> %-16s vanilla %7.1f ms (%6d) | managed %7.1f ms (%6d)",
                    STAGES[stage], avg(INTERVALS[0][stage]), INTERVALS[0][stage][1].sum(),
                    avg(INTERVALS[1][stage]), INTERVALS[1][stage][1].sum()));
        }
        long ticks = TICKS.sum();
        if (ticks > 0) {
            lines.add(String.format("  server ticks %d: avg interval %.1f ms, avg busy %.1f ms",
                    ticks, TICK_NANOS.sum() / 1e6 / ticks, TICK_BUSY_NANOS.sum() / 1e6 / ticks));
        }
        return lines;
    }

    private static double avg(LongAdder[] adders) {
        long count = adders[1].sum();
        return count == 0 ? 0.0 : adders[0].sum() / 1e6 / count;
    }
}
