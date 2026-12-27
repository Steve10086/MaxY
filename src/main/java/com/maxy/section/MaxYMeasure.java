package com.maxy.section;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** TEMP measurement counters for the vanilla comparison (disabled by default; enable with -Dmaxy.measure=true). */
public final class MaxYMeasure {
    /**
     * Compile-time-optimizable gate for temporary diagnostic probes. Default false so production runs
     * pay zero allocation, synchronization, reflection, or StackWalker overhead; pass -Dmaxy.measure=true
     * when running diagnostic self-tests that inspect these counters.
     */
    public static final boolean ENABLED = Boolean.getBoolean("maxy.measure");

    public static final AtomicLong PREPARES = new AtomicLong();
    public static final AtomicLong READY = new AtomicLong();
    public static final AtomicLong READY_NANOS = new AtomicLong();
    public static final AtomicLong RETRIES = new AtomicLong();

    /** Structure-neighbour data asked for while a column waits (one count per ask, not per column). */
    public static final AtomicLong NEIGHBOUR_ASKS = new AtomicLong();
    /** Neighbour columns whose data was asked for, and the first ask of each (for the wait to arrive). */
    private static final ConcurrentHashMap<Long, Long> FIRST_ASK = new ConcurrentHashMap<>();
    public static final AtomicLong NEIGHBOUR_ARRIVED = new AtomicLong();
    public static final AtomicLong NEIGHBOUR_ARRIVED_NANOS = new AtomicLong();
    public static final AtomicLong NEIGHBOUR_ARRIVED_MAX_NANOS = new AtomicLong();
    /** Structure requests that completed without the chunk (the ticket stays, the request is asked again). */
    public static final AtomicLong STRUCTURE_MISSING = new AtomicLong();

    /** Stage split: first ask -> the request is started (holder present); request start -> completion. */
    private static final ConcurrentHashMap<Long, Long> REQUEST_START = new ConcurrentHashMap<>();
    public static final AtomicLong REQUEST_STARTS = new AtomicLong();
    public static final AtomicLong ASK_TO_START_NANOS = new AtomicLong();
    public static final AtomicLong ASK_TO_START_COUNT = new AtomicLong();
    public static final AtomicLong HOLDER_MISSING = new AtomicLong();
    public static final AtomicLong TASK_DONE = new AtomicLong();
    public static final AtomicLong TASK_DONE_NANOS = new AtomicLong();
    public static final AtomicLong TASK_DONE_NANOS_MAX = new AtomicLong();
    public static final AtomicLong TASK_NULL = new AtomicLong();
    public static final AtomicLong TASK_NULL_NANOS = new AtomicLong();

    /** Cold: the neighbour had not reached structure_starts when its request started (TEMP cold-start check). */
    private static final ConcurrentHashMap<Long, Boolean> REQUEST_COLD = new ConcurrentHashMap<>();
    public static final AtomicLong COLD_DONE = new AtomicLong();
    public static final AtomicLong COLD_NANOS = new AtomicLong();
    public static final AtomicLong WARM_DONE = new AtomicLong();
    public static final AtomicLong WARM_NANOS = new AtomicLong();

    /** Absolute main-thread time: vanilla chunk saves (unloads and autosave) with MaxY's section flush, and visibility searches. */
    public static final AtomicLong SAVE_NANOS = new AtomicLong();

    // TEMP measurement: real elapsed time measured at the code boundaries (not sampled). Remove after.
    /** The FULL body: from the LevelChunk constructor of a FULL conversion to the end of its registration. */
    public static final AtomicLong FULL_BODY_NS = new AtomicLong();
    public static final AtomicLong FULL_BODY_N = new AtomicLong();
    private static final ThreadLocal<long[]> FULL_START = ThreadLocal.withInitial(() -> new long[1]);

    public static void beginFullBody() {
        FULL_START.get()[0] = System.nanoTime();
    }

    public static void endFullBody() {
        long[] start = FULL_START.get();
        if (start[0] == 0L) {
            return;
        }
        FULL_BODY_NS.addAndGet(System.nanoTime() - start[0]);
        FULL_BODY_N.incrementAndGet();
        start[0] = 0L;
    }

    // TEMP measurement: timestamps along the path of one FULL conversion, keyed by chunk position. Remove after.
    private static final ConcurrentHashMap<Long, long[]> FULL_TRACE = new ConcurrentHashMap<>();
    /** Per segment: [count, total nanoseconds]. 0 start to sorter arrival, 1 arrival to sorter pop, 2 pop to main start, 3 start to main start. */
    private static final long[][] FULL_SEGMENTS = new long[4][2];

    public static void fullStart(long pos) {
        FULL_TRACE.put(pos, new long[] {System.nanoTime(), 0L, 0L});
    }

    public static void sorterArrive(long pos, int level, Object queue) {
        long[] trace = FULL_TRACE.get(pos);
        if (trace != null) {
            synchronized (trace) {
                if (trace[1] == 0L) {
                    trace[1] = System.nanoTime();
                }
            }
            // TEMP measurement: the priority level this FULL arrives at, the queue it waits in, and the pops of that queue
            // that happen while it waits.
            long[] waiting = new long[65];
            waiting[0] = level;
            FULL_WAIT_POPS.put(pos, waiting);
            FULL_WAIT_QUEUE.put(pos, queue);
        }
    }

    /** The queue each waiting FULL is in (compared by identity). */
    private static final ConcurrentHashMap<Long, Object> FULL_WAIT_QUEUE = new ConcurrentHashMap<>();

    /**
     * TEMP measurement: per FULL waiting in the sorter, [0] the level it arrived at, [1 + L] how many pops of priority
     * level L happened while it waited. Totals: [count, higher-priority pops, same-level pops, lower-priority pops].
     */
    private static final ConcurrentHashMap<Long, long[]> FULL_WAIT_POPS = new ConcurrentHashMap<>();
    private static final long[] FULL_WAIT_TOTALS = new long[4];

    /** A pop of a batch at the given level index, for the chunk at pos. Lower index is higher priority. */
    public static void sorterPopAt(Object queue, int popLevel, long popPos) {
        if (popLevel >= 0 && popLevel < 64) {
            for (java.util.Map.Entry<Long, long[]> entry : FULL_WAIT_POPS.entrySet()) {
                if (entry.getKey() != popPos && FULL_WAIT_QUEUE.get(entry.getKey()) == queue) {
                    long[] waiting = entry.getValue();
                    synchronized (waiting) {
                        waiting[1 + popLevel]++;
                    }
                }
            }
        }
        long[] own = FULL_WAIT_POPS.remove(popPos);
        FULL_WAIT_QUEUE.remove(popPos);
        if (own != null) {
            synchronized (FULL_WAIT_TOTALS) {
                int arrivedAt = (int) own[0];
                FULL_WAIT_TOTALS[0]++;
                for (int level = 0; level < 64; level++) {
                    long pops = own[1 + level];
                    if (level < arrivedAt) {
                        FULL_WAIT_TOTALS[1] += pops;
                    } else if (level == arrivedAt) {
                        FULL_WAIT_TOTALS[2] += pops;
                    } else {
                        FULL_WAIT_TOTALS[3] += pops;
                    }
                }
            }
        }
        sorterPop(popPos);
    }

    // TEMP measurement: messages entering the main queue, by level, and the origin of those above FULL's level.
    private static final java.util.concurrent.atomic.AtomicLongArray MAIN_SUBMIT_LEVELS = new java.util.concurrent.atomic.AtomicLongArray(64);
    private static final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong> MAIN_HIGH_ORIGINS = new ConcurrentHashMap<>();

    public static void recordMainSubmit(String processorName, int level) {
        if (!"main".equals(processorName) || level < 0 || level >= 64) {
            return;
        }
        MAIN_SUBMIT_LEVELS.incrementAndGet(level);
        if (level < 33) {
            String origin = StackWalker.getInstance().walk(frames -> frames
                    .filter(frame -> (frame.getClassName().startsWith("com.maxy") || frame.getClassName().startsWith("net.minecraft"))
                            && !frame.getClassName().contains("Sorter") && !frame.getClassName().contains("ProcessorHandle")
                            && !frame.getClassName().contains("mixin"))
                    .limit(2)
                    .map(frame -> frame.getClassName().replaceAll("^.*\\.", "") + "." + frame.getMethodName() + ":" + frame.getLineNumber())
                    .collect(java.util.stream.Collectors.joining(" < ")));
            MAIN_HIGH_ORIGINS.computeIfAbsent("L" + level + " " + origin, key -> new java.util.concurrent.atomic.AtomicLong())
                    .incrementAndGet();
        }
    }

    public static String mainSubmitsReport() {
        StringBuilder levels = new StringBuilder();
        for (int level = 0; level < 64; level++) {
            long n = MAIN_SUBMIT_LEVELS.get(level);
            if (n > 0) {
                levels.append("L").append(level).append("=").append(n).append(" ");
            }
        }
        StringBuilder origins = new StringBuilder();
        MAIN_HIGH_ORIGINS.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get())).limit(8)
                .forEach(e -> origins.append(e.getValue().get()).append(" ").append(e.getKey()).append(" | "));
        return "levels: " + levels + " || highLevelOrigins: " + origins;
    }

    // TEMP measurement: each poll of the chunk main-thread executor. Index 0 = idle (returned false), 1 = ran (returned true).
    public static final java.util.concurrent.atomic.AtomicLongArray POLL_N = new java.util.concurrent.atomic.AtomicLongArray(2);
    public static final java.util.concurrent.atomic.AtomicLongArray POLL_NS = new java.util.concurrent.atomic.AtomicLongArray(2);
    public static final AtomicLong POLL_DIST_N = new AtomicLong();
    public static final AtomicLong POLL_DIST_TRUE = new AtomicLong();
    public static final AtomicLong POLL_DIST_NS = new AtomicLong();

    public static void recordPoll(boolean ran, long totalNs) {
        int index = ran ? 1 : 0;
        POLL_N.incrementAndGet(index);
        POLL_NS.addAndGet(index, totalNs);
    }

    public static void recordDistance(boolean ran, long nanos) {
        POLL_DIST_N.incrementAndGet();
        if (ran) {
            POLL_DIST_TRUE.incrementAndGet();
        }
        POLL_DIST_NS.addAndGet(nanos);
    }

    // TEMP measurement: the gap between two consecutive polls of the executor (the main thread is not polling then).
    /** Buckets: <1 ms, 1-5 ms, 5-20 ms, 20-50 ms, 50 ms and more. */
    public static final java.util.concurrent.atomic.AtomicLongArray POLL_GAP_BUCKET = new java.util.concurrent.atomic.AtomicLongArray(5);
    public static final AtomicLong POLL_GAP_NS = new AtomicLong();
    public static final AtomicLong POLL_GAP_MAX_NS = new AtomicLong();
    public static volatile long POLL_LAST_END = 0L;

    public static void recordPollGap(long gapNs) {
        int bucket = gapNs < 1_000_000L ? 0 : gapNs < 5_000_000L ? 1 : gapNs < 20_000_000L ? 2 : gapNs < 50_000_000L ? 3 : 4;
        POLL_GAP_BUCKET.incrementAndGet(bucket);
        POLL_GAP_NS.addAndGet(gapNs);
        POLL_GAP_MAX_NS.accumulateAndGet(gapNs, Math::max);
    }

    public static String pollGapReport() {
        return String.format(java.util.Locale.ROOT,
                "gaps <1ms=%d 1-5ms=%d 5-20ms=%d 20-50ms=%d >=50ms=%d | totalGapMs=%.0f maxGapMs=%.1f",
                POLL_GAP_BUCKET.get(0), POLL_GAP_BUCKET.get(1), POLL_GAP_BUCKET.get(2), POLL_GAP_BUCKET.get(3),
                POLL_GAP_BUCKET.get(4), POLL_GAP_NS.get() / 1e6, POLL_GAP_MAX_NS.get() / 1e6);
    }

    public static String pollReport() {
        return String.format(java.util.Locale.ROOT,
                "idle n=%d ms=%.1f | ran n=%d ms=%.1f | distanceUpdate calls=%d true=%d ms=%.1f",
                POLL_N.get(0), POLL_NS.get(0) / 1e6, POLL_N.get(1), POLL_NS.get(1) / 1e6,
                POLL_DIST_N.get(), POLL_DIST_TRUE.get(), POLL_DIST_NS.get() / 1e6);
    }

    public static String fullWaitPopsReport() {
        synchronized (FULL_WAIT_TOTALS) {
            long n = FULL_WAIT_TOTALS[0];
            if (n == 0) {
                return "none yet";
            }
            return "fulls=" + n + " perFull: higherPriorityPops="
                    + String.format(java.util.Locale.ROOT, "%.1f", FULL_WAIT_TOTALS[1] / (double) n)
                    + " samePriorityPops=" + String.format(java.util.Locale.ROOT, "%.1f", FULL_WAIT_TOTALS[2] / (double) n)
                    + " lowerPriorityPops=" + String.format(java.util.Locale.ROOT, "%.1f", FULL_WAIT_TOTALS[3] / (double) n);
        }
    }

    public static void sorterPop(long pos) {
        long[] trace = FULL_TRACE.get(pos);
        if (trace != null) {
            synchronized (trace) {
                if (trace[1] != 0L && trace[2] == 0L) {
                    trace[2] = System.nanoTime();
                }
            }
        }
    }

    public static void fullMainStart(long pos) {
        long[] trace = FULL_TRACE.remove(pos);
        if (trace == null) {
            return;
        }
        long now = System.nanoTime();
        synchronized (trace) {
            if (trace[1] == 0L || trace[2] == 0L) {
                return;
            }
            recordSegment(0, trace[1] - trace[0]);
            recordSegment(1, trace[2] - trace[1]);
            recordSegment(2, now - trace[2]);
            recordSegment(3, now - trace[0]);
        }
    }

    private static void recordSegment(int segment, long nanos) {
        synchronized (FULL_SEGMENTS) {
            FULL_SEGMENTS[segment][0]++;
            FULL_SEGMENTS[segment][1] += nanos;
        }
    }

    // TEMP measurement: each new structure ticket, by the path that asked for the metadata (0 NOISE, 1 section
    // request, 2 chunk load, 3 fresh metadata, 4 unknown/retry), by target (refs/starts), and whether the column's
    // level before the ticket was already at or below the ticket level (no-op) or the ticket raised it. Remove after.
    private static final ConcurrentHashMap<Long, Integer> META_ORIGIN = new ConcurrentHashMap<>();
    private static final String[] ORIGIN_NAMES = {"noise", "section", "chunkLoad", "farRing", "unknown", "sectionNeighbour"};
    /** [origin][refs?1:0][raise?1:0] counts. */
    private static final long[][][] TICKET_CLASS = new long[6][2][2];
    /** Raising tickets by distance to the player: 0-8, 9-11, 12-19, 20+. */
    private static final long[][] RAISE_DISTANCE = new long[2][4];
    /** No-op tickets by distance to the player: 0-8, 9-11, 12-19, 20+. */
    private static final long[][] NOOP_DISTANCE = new long[2][4];
    /** Raising tickets: the column's level before (by bucket: <=33, 34-44, 45+ or no holder). */
    private static final long[][] RAISE_FROM = new long[2][3];

    public static void metaOrigin(long chunkKey, int origin) {
        META_ORIGIN.putIfAbsent(chunkKey, origin);
    }

    public static synchronized void classifyTicket(long metaColumn, boolean refs, int ticketLevel, int levelBefore,
            int playerDistance) {
        Integer origin = metaColumn == -1L ? null : META_ORIGIN.get(metaColumn);
        int o = origin == null ? 4 : origin;
        boolean raise = levelBefore > ticketLevel;
        int r = refs ? 1 : 0;
        TICKET_CLASS[o][r][raise ? 1 : 0]++;
        int d = playerDistance <= 8 ? 0 : playerDistance <= 11 ? 1 : playerDistance <= 19 ? 2 : 3;
        if (raise) {
            RAISE_DISTANCE[r][d]++;
            RAISE_FROM[r][levelBefore <= 33 ? 0 : levelBefore <= 44 ? 1 : 2]++;
        } else {
            NOOP_DISTANCE[r][d]++;
        }
    }

    public static synchronized String ticketClassReport() {
        StringBuilder out = new StringBuilder();
        for (int o = 0; o < 6; o++) {
            out.append(ORIGIN_NAMES[o]).append(": refs noop=").append(TICKET_CLASS[o][1][0])
                    .append(" raise=").append(TICKET_CLASS[o][1][1])
                    .append(" starts noop=").append(TICKET_CLASS[o][0][0])
                    .append(" raise=").append(TICKET_CLASS[o][0][1]).append(" | ");
        }
        for (int r = 1; r >= 0; r--) {
            String name = r == 1 ? "refs" : "starts";
            out.append(name).append(" raiseByPlayerDist[0-8,9-11,12-19,20+]=")
                    .append(java.util.Arrays.toString(RAISE_DISTANCE[r]))
                    .append(" noopByPlayerDist=").append(java.util.Arrays.toString(NOOP_DISTANCE[r]))
                    .append(" raiseFromLevel[<=33,34-44,45+/none]=").append(java.util.Arrays.toString(RAISE_FROM[r]))
                    .append(" | ");
        }
        return out.toString();
    }

    // TEMP measurement: per-window split of the main sorter chain's batch cycle into the main-thread hop (pop to
    // the first task starting on the server thread), the execution (first task to batch done) and the sorter hop
    // (batch done to the next pop on the sorter mailbox), plus the sorter mailbox's other messages that ran during
    // the sorter hop and the worker pool's load when the hop starts. Remove after.
    public static final AtomicLong MAILBOX_EXEC_NS = new AtomicLong();
    public static final AtomicLong MAILBOX_MSGS = new AtomicLong();
    private static final Object HOP_LOCK = new Object();
    /** [kind*2] count, [kind*2+1] nanoseconds; kinds 0 level change, 1 release, 2 submit, 3 poll. */
    private static final long[] HOP_MSG = new long[8];
    // 0 batches, 1 ask->done ns, 2 mainHop n, 3 mainHop ns, 4 mainHop max, 5 exec ns, 6 sorterHop n, 7 sorterHop ns,
    // 8 sorterHop max, 9 hop busy ns, 10 hop msgs, 11 pool active sum, 12 pool active max, 13 pool queued sum,
    // 14 pool queued max
    private static final long[] HOP = new long[15];
    private static volatile long hopT17;
    private static volatile long hopFirst;
    private static volatile long hopT16;
    private static volatile long hopSnapExec;
    private static volatile long hopSnapMsgs;
    private static long hopWindowStart = System.nanoTime();

    public static void sorterMessage(int kind, long nanos) {
        MAILBOX_EXEC_NS.addAndGet(nanos);
        MAILBOX_MSGS.incrementAndGet();
        synchronized (HOP_LOCK) {
            HOP_MSG[kind * 2]++;
            HOP_MSG[kind * 2 + 1] += nanos;
        }
    }

    public static void mainMessageStart() {
        if (hopFirst != 0L || hopT17 == 0L || !"Server thread".equals(Thread.currentThread().getName())) {
            return;
        }
        long now = System.nanoTime();
        hopFirst = now;
        synchronized (HOP_LOCK) {
            HOP[2]++;
            HOP[3] += now - hopT17;
            HOP[4] = Math.max(HOP[4], now - hopT17);
        }
    }

    private static void hopBatchDone(long now) {
        int active = 0;
        long queued = 0;
        if (net.minecraft.Util.backgroundExecutor() instanceof java.util.concurrent.ForkJoinPool pool) {
            active = pool.getActiveThreadCount();
            queued = pool.getQueuedSubmissionCount() + pool.getQueuedTaskCount();
        }
        synchronized (HOP_LOCK) {
            if (hopT17 != 0L) {
                HOP[0]++;
                HOP[1] += now - hopT17;
                if (hopFirst != 0L) {
                    HOP[5] += now - hopFirst;
                }
            }
            HOP[11] += active;
            HOP[12] = Math.max(HOP[12], active);
            HOP[13] += queued;
            HOP[14] = Math.max(HOP[14], queued);
        }
        hopSnapExec = MAILBOX_EXEC_NS.get();
        hopSnapMsgs = MAILBOX_MSGS.get();
        hopT16 = now;
    }

    private static void hopPoll(long now) {
        if (hopT16 != 0L) {
            long hop = now - hopT16;
            synchronized (HOP_LOCK) {
                HOP[6]++;
                HOP[7] += hop;
                HOP[8] = Math.max(HOP[8], hop);
                HOP[9] += MAILBOX_EXEC_NS.get() - hopSnapExec;
                HOP[10] += MAILBOX_MSGS.get() - hopSnapMsgs;
            }
            hopT16 = 0L;
        }
        hopT17 = now;
        hopFirst = 0L;
    }

    /** One line for the last window; resets the window. */
    public static String hopWindowReport() {
        synchronized (HOP_LOCK) {
            long now = System.nanoTime();
            double wallMs = (now - hopWindowStart) / 1e6;
            hopWindowStart = now;
            long b = HOP[0];
            long s = HOP[6];
            String out = String.format(java.util.Locale.ROOT,
                    "wallMs=%.0f batches=%d askToDoneAvg=%.2f mainHop n=%d avg=%.2f max=%.1f execAvg=%.2f"
                            + " | sorterHop n=%d avg=%.2f max=%.1f totalMs=%.0f busyOthersMs=%.0f othersPerHop=%.1f"
                            + " | mailbox levelChange n=%d ms=%.0f release n=%d ms=%.0f submit n=%d ms=%.0f poll n=%d ms=%.0f"
                            + " | pool active avg=%.1f max=%d queued avg=%.0f max=%d",
                    wallMs, b, b == 0 ? 0.0 : HOP[1] / 1e6 / b,
                    HOP[2], HOP[2] == 0 ? 0.0 : HOP[3] / 1e6 / HOP[2], HOP[4] / 1e6, b == 0 ? 0.0 : HOP[5] / 1e6 / b,
                    s, s == 0 ? 0.0 : HOP[7] / 1e6 / s, HOP[8] / 1e6, HOP[7] / 1e6, HOP[9] / 1e6,
                    s == 0 ? 0.0 : (double) HOP[10] / s,
                    HOP_MSG[0], HOP_MSG[1] / 1e6, HOP_MSG[2], HOP_MSG[3] / 1e6, HOP_MSG[4], HOP_MSG[5] / 1e6,
                    HOP_MSG[6], HOP_MSG[7] / 1e6,
                    b == 0 ? 0.0 : (double) HOP[11] / b, HOP[12], b == 0 ? 0.0 : (double) HOP[13] / b, HOP[14]);
            java.util.Arrays.fill(HOP, 0L);
            java.util.Arrays.fill(HOP_MSG, 0L);
            return out;
        }
    }

    // TEMP measurement: the gaps of the sorter's serial chain per processor. Remove after.
    private static final ConcurrentHashMap<String, Long> CHAIN_DONE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> CHAIN_STEP16 = new ConcurrentHashMap<>();
    /** Per processor: [0] batch done to the chain's next step, [1] next step to the pop; each as [count, total nanoseconds]. */
    private static final ConcurrentHashMap<String, long[]> CHAIN_GAPS = new ConcurrentHashMap<>();

    public static void chainBatchDone(String name) {
        CHAIN_DONE.put(name, System.nanoTime());
    }

    public static void chainStep16(String name) {
        long now = System.nanoTime();
        Long done = CHAIN_DONE.get(name);
        CHAIN_STEP16.put(name, now);
        if ("main".equals(name)) {
            hopBatchDone(now);
        }
        if (done != null) {
            recordChainGap(name, 0, now - done);
        }
    }

    public static void chainStep17(String name) {
        long now = System.nanoTime();
        Long step16 = CHAIN_STEP16.get(name);
        if ("main".equals(name)) {
            hopPoll(now);
        }
        if (step16 != null) {
            recordChainGap(name, 1, now - step16);
        }
    }

    private static void recordChainGap(String name, int gap, long nanos) {
        long[] totals = CHAIN_GAPS.computeIfAbsent(name, key -> new long[4]);
        synchronized (totals) {
            totals[gap * 2]++;
            totals[gap * 2 + 1] += nanos;
        }
    }

    public static String chainGapsReport() {
        StringBuilder out = new StringBuilder();
        CHAIN_GAPS.forEach((name, totals) -> {
            synchronized (totals) {
                out.append(name).append(": done->step n=").append(totals[0]).append(" avgMs=")
                        .append(String.format(java.util.Locale.ROOT, "%.2f", totals[0] == 0 ? 0.0 : totals[1] / 1e6 / totals[0]))
                        .append(" | step->step n=").append(totals[2]).append(" avgMs=")
                        .append(String.format(java.util.Locale.ROOT, "%.2f", totals[2] == 0 ? 0.0 : totals[3] / 1e6 / totals[2]))
                        .append(" | ");
            }
        });
        return out.toString();
    }

    public static String fullSegmentsReport() {
        String[] names = {"start->arrive", "arrive->pop", "pop->main", "start->main"};
        StringBuilder out = new StringBuilder();
        synchronized (FULL_SEGMENTS) {
            for (int s = 0; s < names.length; s++) {
                long n = FULL_SEGMENTS[s][0];
                out.append(names[s]).append(" n=").append(n).append(" avgMs=")
                        .append(String.format(java.util.Locale.ROOT, "%.2f", n == 0 ? 0.0 : FULL_SEGMENTS[s][1] / 1e6 / n))
                        .append(" totalMs=").append(String.format(java.util.Locale.ROOT, "%.0f", FULL_SEGMENTS[s][1] / 1e6))
                        .append(" | ");
            }
        }
        return out.toString();
    }

    /** Outermost main-thread task runs by task class: [count, total nanoseconds]. */
    public static final ConcurrentHashMap<String, long[]> TASK_RUN = new ConcurrentHashMap<>();

    public static void recordTask(String name, long nanos) {
        long[] totals = TASK_RUN.computeIfAbsent(name, key -> new long[2]);
        synchronized (totals) {
            totals[0]++;
            totals[1] += nanos;
        }
    }

    /** Structure precheck (mayHaveStructureStarts) by where it ran: [count, total nanoseconds]. */
    public static final ConcurrentHashMap<String, long[]> PRECHECK = new ConcurrentHashMap<>();

    public static void recordPrecheck(String where, long nanos) {
        long[] totals = PRECHECK.computeIfAbsent(where, key -> new long[2]);
        synchronized (totals) {
            totals[0]++;
            totals[1] += nanos;
        }
    }
    public static final AtomicLong SAVE_COUNT = new AtomicLong();
    public static final AtomicLong SEARCH_NANOS = new AtomicLong();
    /** TEMP: MinecraftServer.tickServer (tick body) and waitUntilNextTick (queued tasks, then the wait). */
    public static final AtomicLong TICK_SERVER_NANOS = new AtomicLong();
    public static final AtomicLong WAIT_NANOS = new AtomicLong();
    /** TEMP: MaxY's tick (LevelTickEvent.Post), ServerLevel.tick and ServerChunkCache.tick, absolute. */
    public static final AtomicLong MAXY_TICK_NANOS = new AtomicLong();
    public static final AtomicLong LEVEL_TICK_NANOS = new AtomicLong();
    public static final AtomicLong CHUNK_TICK_NANOS = new AtomicLong();
    /** TEMP: tickChunks, runDistanceManagerUpdates and ChunkMap.tick inside ServerChunkCache.tick. */
    public static final AtomicLong TICK_CHUNKS_NANOS = new AtomicLong();
    public static final AtomicLong DISTANCE_UPDATE_NANOS = new AtomicLong();
    public static final AtomicLong CHUNK_MAP_TICK_NANOS = new AtomicLong();
    /** TEMP: MaxY's SectionRuntime.onChunkUnload (ChunkEvent.Unload), absolute time and count. */
    public static final AtomicLong UNLOAD_NANOS = new AtomicLong();
    public static final AtomicLong UNLOAD_COUNT = new AtomicLong();
    /** TEMP: ChunkMap.processUnloads, ChunkMap.saveChunkIfNeeded and ServerLevel.unload, absolute. */
    public static final AtomicLong PROCESS_UNLOADS_NANOS = new AtomicLong();
    public static final AtomicLong SAVE_IF_NEEDED_NANOS = new AtomicLong();
    public static final AtomicLong LEVEL_UNLOAD_NANOS = new AtomicLong();
    /** TEMP: runnables processUnloads runs from unloadQueue. */
    public static final AtomicLong UNLOAD_RUNNABLE_NANOS = new AtomicLong();
    public static final AtomicLong UNLOAD_RUNNABLE_COUNT = new AtomicLong();
    /** TEMP: scheduleUnload calls, and those for holders that were not ready to save; samples logged. */
    public static final AtomicLong SCHEDULE_UNLOAD_CALLS = new AtomicLong();
    public static final AtomicLong NOT_READY_CALLS = new AtomicLong();
    public static final AtomicLong SPIN_SAMPLES = new AtomicLong();
    /** TEMP: who takes generation references (sampled 1 in 40 acquisitions), as the first non-mixin frames. */
    public static final ConcurrentHashMap<String, AtomicLong> ACQUIRE_CALLERS = new ConcurrentHashMap<>();
    public static final AtomicLong ACQUIRE_SEEN = new AtomicLong();
    /** TEMP: generation tasks created, and their claims released (ChunkGenerationTask.releaseClaim). */
    public static final AtomicLong GEN_TASKS_CREATED = new AtomicLong();
    public static final AtomicLong GEN_TASKS_RELEASED = new AtomicLong();
    public static final ConcurrentHashMap<String, AtomicLong> TASK_TARGETS = new ConcurrentHashMap<>();
    public static final ConcurrentHashMap<String, AtomicLong> TASK_CALLERS = new ConcurrentHashMap<>();
    public static final AtomicLong TASK_SEEN = new AtomicLong();

    /** TEMP: chunk main-thread polls that ran a task, and polls that found none. */
    public static final AtomicLong CHUNK_POLL_WORK = new AtomicLong();
    public static final AtomicLong CHUNK_POLL_IDLE = new AtomicLong();
    /** TEMP: this tick's deadline, and the slack left when processUnloads ends (sum, count, and the count with no slack). */
    public static final AtomicLong TICK_DEADLINE_NANOS = new AtomicLong();
    public static final AtomicLong SLACK_SUM = new AtomicLong();
    public static final AtomicLong SLACK_N = new AtomicLong();
    public static final AtomicLong NO_SLACK_N = new AtomicLong();

    /** TEMP: light-change notifications posted to the chunk main-thread executor. */
    public static final AtomicLong LIGHT_UPDATES = new AtomicLong();

    /** TEMP: chunk keys of light-change notifications since the last drain, recorded on the light thread. */
    public static final ConcurrentHashMap<Long, AtomicLong> LIGHT_KEYS = new ConcurrentHashMap<>();

    /** TEMP: MaxY structure-column tickets added, and those that revive a holder still waiting to unload. */
    public static final AtomicLong TICKET_ADDED = new AtomicLong();
    public static final AtomicLong TICKET_REVIVES = new AtomicLong();
    /** TEMP: unload re-entries on a holder that was revived (back in the updating map) vs one still pending. */
    public static final AtomicLong SPIN_REVIVED = new AtomicLong();
    public static final AtomicLong SPIN_PENDING = new AtomicLong();
    /** TEMP: pending unloads revived by a distance update (updateChunkScheduling), total and by the new level. */
    public static final AtomicLong REVIVE_TOTAL = new AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLongArray REVIVE_BY_LEVEL = new java.util.concurrent.atomic.AtomicLongArray(64);
    /** TEMP: sorter batches per processor name: [count, total nanoseconds from handed over to done]. */
    public static final ConcurrentHashMap<String, long[]> SORTER_BATCHES = new ConcurrentHashMap<>();

    private static final java.lang.reflect.Method PROCESSOR_NAME = findProcessorName();

    private static java.lang.reflect.Method findProcessorName() {
        try {
            return net.minecraft.util.thread.ProcessorHandle.class.getMethod("name");
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    public static String processorName(Object processor) {
        try {
            return PROCESSOR_NAME == null ? "?" : String.valueOf(PROCESSOR_NAME.invoke(processor));
        } catch (ReflectiveOperationException e) {
            return "?";
        }
    }

    public static void recordBatch(String name, long nanos) {
        long[] totals = SORTER_BATCHES.computeIfAbsent(name, key -> new long[2]);
        synchronized (totals) {
            totals[0]++;
            totals[1] += nanos;
        }
    }

    /** TEMP: MaxY light operations posted to the light engine (section enable, section disable, block check). */
    public static final AtomicLong LIGHT_OPS_ENABLE = new AtomicLong();
    public static final AtomicLong LIGHT_OPS_DISABLE = new AtomicLong();
    public static final AtomicLong LIGHT_OPS_CHECK = new AtomicLong();
    /** TEMP experiment: unload re-entries cancelled because the holder was back in the updating map. */
    public static final AtomicLong SUPERSEDED_CANCELLED = new AtomicLong();
    /** TEMP: revivals by what the MaxY tickets alone give: 0 no MaxY tickets, 1 equal to the revival level, 2 MaxY higher (another source is lower), 3 MaxY lower (impossible). */
    public static final java.util.concurrent.atomic.AtomicLongArray REVIVE_MAXY = new java.util.concurrent.atomic.AtomicLongArray(4);
    /** TEMP: revivals whose level the structure-reference tickets give exactly, by chessboard distance (8 means 8 or more). */
    public static final java.util.concurrent.atomic.AtomicLongArray REVIVE_BIND_REF = new java.util.concurrent.atomic.AtomicLongArray(9);
    /** TEMP: the same for the starts tickets. */
    public static final java.util.concurrent.atomic.AtomicLongArray REVIVE_BIND_START = new java.util.concurrent.atomic.AtomicLongArray(9);
    /** TEMP: MaxY level minus the revival level (0 to 7, 8 means 8 or more), only where MaxY tickets exist. */
    public static final java.util.concurrent.atomic.AtomicLongArray REVIVE_MAXY_DELTA = new java.util.concurrent.atomic.AtomicLongArray(9);
    /** TEMP: revivals by the MaxY ticket relation (0 own, 1 neighbour, 2 none, 3 no runtime). */
    public static final java.util.concurrent.atomic.AtomicLongArray REVIVE_RELATION = new java.util.concurrent.atomic.AtomicLongArray(4);

    public static void recordLight(long chunkKey) {
        LIGHT_KEYS.computeIfAbsent(chunkKey, k -> new AtomicLong()).incrementAndGet();
    }

    /** TEMP: takes the light keys recorded so far (chunk key to count) and clears them. */
    public static java.util.Map<Long, Long> drainLight() {
        java.util.Map<Long, Long> out = new java.util.HashMap<>();
        for (Long key : new java.util.ArrayList<>(LIGHT_KEYS.keySet())) {
            AtomicLong n = LIGHT_KEYS.remove(key);
            if (n != null) {
                out.merge(key, n.get(), Long::sum);
            }
        }
        return out;
    }

    /** TEMP: generation tasks created and not yet released: "created-nanos|target pos". */
    public static final ConcurrentHashMap<Object, String> LIVE_TASKS = new ConcurrentHashMap<>();

    /** TEMP: how many generation tasks are live, and the five oldest. */
    public static String describeLive() {
        long now = System.nanoTime();
        return LIVE_TASKS.size() + " live; oldest: " + LIVE_TASKS.values().stream()
                .sorted(java.util.Comparator.comparingLong(text -> Long.parseLong(text.substring(0, text.indexOf('|')))))
                .limit(5)
                .map(text -> (now - Long.parseLong(text.substring(0, text.indexOf('|')))) / 1_000_000L + "ms "
                        + text.substring(text.indexOf('|') + 1))
                .collect(java.util.stream.Collectors.joining(" ; "));
    }

    public static void recordTaskTarget(String status) {
        TASK_TARGETS.computeIfAbsent(status, key -> new AtomicLong()).incrementAndGet();
    }

    public static void recordTaskCaller(String caller) {
        TASK_CALLERS.computeIfAbsent(caller, key -> new AtomicLong()).incrementAndGet();
    }

    /** TEMP: why structure requests came back empty, by reason and holder state. */
    public static final ConcurrentHashMap<String, AtomicLong> EMPTY_REASONS = new ConcurrentHashMap<>();

    public static void recordEmpty(String reason) {
        EMPTY_REASONS.computeIfAbsent(reason, key -> new AtomicLong()).incrementAndGet();
    }

    public static void recordAcquire(String caller) {
        ACQUIRE_CALLERS.computeIfAbsent(caller, key -> new AtomicLong()).incrementAndGet();
    }

    private MaxYMeasure() {
    }

    public static void reset() {
        PREPARES.set(0);
        READY.set(0);
        READY_NANOS.set(0);
        RETRIES.set(0);
        NEIGHBOUR_ASKS.set(0);
        FIRST_ASK.clear();
        NEIGHBOUR_ARRIVED.set(0);
        NEIGHBOUR_ARRIVED_NANOS.set(0);
        NEIGHBOUR_ARRIVED_MAX_NANOS.set(0);
        STRUCTURE_MISSING.set(0);
        REQUEST_START.clear();
        REQUEST_STARTS.set(0);
        ASK_TO_START_NANOS.set(0);
        ASK_TO_START_COUNT.set(0);
        HOLDER_MISSING.set(0);
        TASK_DONE.set(0);
        TASK_DONE_NANOS.set(0);
        TASK_DONE_NANOS_MAX.set(0);
        TASK_NULL.set(0);
        TASK_NULL_NANOS.set(0);
        REQUEST_COLD.clear();
        COLD_DONE.set(0);
        COLD_NANOS.set(0);
        WARM_DONE.set(0);
        WARM_NANOS.set(0);
        SAVE_NANOS.set(0);
        SAVE_COUNT.set(0);
        SEARCH_NANOS.set(0);
        TICK_SERVER_NANOS.set(0);
        WAIT_NANOS.set(0);
        MAXY_TICK_NANOS.set(0);
        LEVEL_TICK_NANOS.set(0);
        CHUNK_TICK_NANOS.set(0);
        TICK_CHUNKS_NANOS.set(0);
        DISTANCE_UPDATE_NANOS.set(0);
        CHUNK_MAP_TICK_NANOS.set(0);
        UNLOAD_NANOS.set(0);
        UNLOAD_COUNT.set(0);
        PROCESS_UNLOADS_NANOS.set(0);
        SAVE_IF_NEEDED_NANOS.set(0);
        LEVEL_UNLOAD_NANOS.set(0);
        UNLOAD_RUNNABLE_NANOS.set(0);
        UNLOAD_RUNNABLE_COUNT.set(0);
    }

    public static void neighbourMiss(long chunkKey) {
        NEIGHBOUR_ASKS.incrementAndGet();
        FIRST_ASK.putIfAbsent(chunkKey, System.nanoTime());
    }

    public static void neighbourArrived(long chunkKey) {
        Long first = FIRST_ASK.remove(chunkKey);
        if (first == null) {
            return;
        }
        long waited = System.nanoTime() - first;
        NEIGHBOUR_ARRIVED.incrementAndGet();
        NEIGHBOUR_ARRIVED_NANOS.addAndGet(waited);
        NEIGHBOUR_ARRIVED_MAX_NANOS.accumulateAndGet(waited, Math::max);
    }

    public static void structureMissing() {
        STRUCTURE_MISSING.incrementAndGet();
    }

    /** The request reached a holder and the STRUCTURE_REFERENCES task was scheduled. */
    public static void requestStarted(long chunkKey, boolean cold) {
        long now = System.nanoTime();
        REQUEST_STARTS.incrementAndGet();
        REQUEST_START.put(chunkKey, now);
        REQUEST_COLD.put(chunkKey, cold);
        Long first = FIRST_ASK.get(chunkKey);
        if (first != null) {
            ASK_TO_START_NANOS.addAndGet(now - first);
            ASK_TO_START_COUNT.incrementAndGet();
        }
    }

    public static void holderMissing() {
        HOLDER_MISSING.incrementAndGet();
    }

    /** The STRUCTURE_REFERENCES task completed; {@code hasChunk} tells whether it produced the chunk. */
    public static void requestDone(long chunkKey, boolean hasChunk) {
        Long start = REQUEST_START.remove(chunkKey);
        if (start == null) {
            return;
        }
        long taken = System.nanoTime() - start;
        Boolean cold = REQUEST_COLD.remove(chunkKey);
        if (hasChunk) {
            if (Boolean.TRUE.equals(cold)) {
                COLD_DONE.incrementAndGet();
                COLD_NANOS.addAndGet(taken);
            } else {
                WARM_DONE.incrementAndGet();
                WARM_NANOS.addAndGet(taken);
            }
            TASK_DONE.incrementAndGet();
            TASK_DONE_NANOS.addAndGet(taken);
            TASK_DONE_NANOS_MAX.accumulateAndGet(taken, Math::max);
        } else {
            TASK_NULL.incrementAndGet();
            TASK_NULL_NANOS.addAndGet(taken);
        }
    }

    public static String summary() {
        long ready = READY.get();
        double avgMs = ready == 0 ? 0.0 : READY_NANOS.get() / 1e6 / ready;
        long arrived = NEIGHBOUR_ARRIVED.get();
        double neighbourAvgMs = arrived == 0 ? 0.0 : NEIGHBOUR_ARRIVED_NANOS.get() / 1e6 / arrived;
        long starts = ASK_TO_START_COUNT.get();
        double askToStartMs = starts == 0 ? 0.0 : ASK_TO_START_NANOS.get() / 1e6 / starts;
        long done = TASK_DONE.get();
        double doneAvgMs = done == 0 ? 0.0 : TASK_DONE_NANOS.get() / 1e6 / done;
        long nulls = TASK_NULL.get();
        double nullAvgMs = nulls == 0 ? 0.0 : TASK_NULL_NANOS.get() / 1e6 / nulls;
        return String.format(
                "MAXYNOISE prepares=%d ready=%d avgWaitMsToReady=%.2f retries=%d | neighbourAsks=%d arrived=%d "
                        + "pendingAtEnd=%d avgNeighbourWaitMs=%.2f maxNeighbourWaitMs=%.2f structureMissing=%d | "
                        + "requestStarts=%d askToStartMs=%.2f holderMissing=%d taskDone=%d taskDoneAvgMs=%.2f "
                        + "taskDoneMaxMs=%.2f taskNull=%d taskNullAvgMs=%.2f | coldDone=%d coldAvgMs=%.2f "
                        + "warmDone=%d warmAvgMs=%.2f",
                PREPARES.get(), ready, avgMs, RETRIES.get(), NEIGHBOUR_ASKS.get(), arrived, FIRST_ASK.size(),
                neighbourAvgMs, NEIGHBOUR_ARRIVED_MAX_NANOS.get() / 1e6, STRUCTURE_MISSING.get(),
                REQUEST_STARTS.get(), askToStartMs, HOLDER_MISSING.get(), done, doneAvgMs,
                TASK_DONE_NANOS_MAX.get() / 1e6, nulls, nullAvgMs,
                COLD_DONE.get(), COLD_DONE.get() == 0 ? 0.0 : COLD_NANOS.get() / 1e6 / COLD_DONE.get(),
                WARM_DONE.get(), WARM_DONE.get() == 0 ? 0.0 : WARM_NANOS.get() / 1e6 / WARM_DONE.get());
    }
}
