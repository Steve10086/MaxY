package com.maxy.selftest.bench;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nullable;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.GenerationTimings;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;

/**
 * Universal server-instance CPU & memory profiler open to every benchmark and command in MaxY 1.1.
 *
 * <p>Measures both elapsed/tick latency AND real CPU utilization (process CPU%, per-thread-group
 * CPU time and active cores across {@code server}, {@code worker}, {@code maxyRead}, {@code io},
 * {@code other}, and native/GC unaccounted CPU), plus zero-STW live memory metrics (heap used/peak/
 * committed, exact JVM thread allocation rate via {@code com.sun.management.ThreadMXBean}, GC count
 * and pause time, and MaxY runtime container sizes).</p>
 *
 * <p>Never triggers Full GC during a timed window; post-phase Full-GC histograms are taken outside
 * timed windows by the external harness ({@code scripts/bench-server.sh}) when requested.</p>
 */
public final class ServerBenchProfiler {
    private static final String[] THREAD_GROUPS = {"server", "worker", "maxyRead", "io", "other"};
    private static final int GROUP_SERVER = 0;
    private static final int GROUP_WORKER = 1;
    private static final int GROUP_MAXY_READ = 2;
    private static final int GROUP_IO = 3;
    private static final int GROUP_OTHER = 4;

    private static final ThreadMXBean THREAD_BEAN = ManagementFactory.getThreadMXBean();
    private static final OperatingSystemMXBean OS_BEAN = ManagementFactory.getOperatingSystemMXBean();
    private static final MemoryMXBean MEMORY_BEAN = ManagementFactory.getMemoryMXBean();
    private static final List<GarbageCollectorMXBean> GC_BEANS = ManagementFactory.getGarbageCollectorMXBeans();

    private static final com.sun.management.ThreadMXBean SUN_THREAD_BEAN =
            THREAD_BEAN instanceof com.sun.management.ThreadMXBean sun ? sun : null;
    private static final com.sun.management.OperatingSystemMXBean SUN_OS_BEAN =
            OS_BEAN instanceof com.sun.management.OperatingSystemMXBean sun ? sun : null;

    static {
        if (THREAD_BEAN.isThreadCpuTimeSupported() && !THREAD_BEAN.isThreadCpuTimeEnabled()) {
            try {
                THREAD_BEAN.setThreadCpuTimeEnabled(true);
            } catch (UnsupportedOperationException | SecurityException ignored) {
            }
        }
        if (SUN_THREAD_BEAN != null && SUN_THREAD_BEAN.isThreadAllocatedMemorySupported()
                && !SUN_THREAD_BEAN.isThreadAllocatedMemoryEnabled()) {
            try {
                SUN_THREAD_BEAN.setThreadAllocatedMemoryEnabled(true);
            } catch (UnsupportedOperationException | SecurityException ignored) {
            }
        }
    }

    @Nullable
    private static Session active;
    @Nullable
    private static Session prepareSession;
    private static long tickStartNanos;

    private ServerBenchProfiler() {
    }

    public static synchronized Session begin(MinecraftServer server, @Nullable ServerLevel level, String label) {
        Session session = new Session(server, level, label);
        active = session;
        MaxYMod.LOGGER.info("MAXYBENCH_PROFILE_START label={} cpus={} heapStartMb={}",
                label, session.availableProcessors, format1(bytesToMb(session.heapStartBytes)));
        return session;
    }

    @Nullable
    public static synchronized Session active() {
        return active;
    }

    @Nullable
    public static synchronized Summary stop(Map<String, Object> extraMetrics) {
        Session current = active;
        if (current == null) {
            return null;
        }
        active = null;
        return finishSession(current, extraMetrics);
    }

    /** Reflection hook called from MinecraftServerMixin around prepareLevels when enabled. */
    public static synchronized void onPrepareLevelsStart(MinecraftServer server, ServerLevel overworld) {
        if (!Boolean.getBoolean("maxy.bench.profileSpawn")) {
            return;
        }
        GenerationTimings.reset();
        String spawnLabel = System.getProperty("maxy.bench.spawnLabel", "prepare_levels");
        prepareSession = new Session(server, overworld, spawnLabel);
        MaxYMod.LOGGER.info("MAXYBENCH_PROFILE_START label={} cpus={} heapStartMb={} spawnRadius={}",
                spawnLabel,
                prepareSession.availableProcessors,
                format1(bytesToMb(prepareSession.heapStartBytes)),
                overworld.getGameRules().getInt(GameRules.RULE_SPAWN_CHUNK_RADIUS));
    }

    /** Reflection hook called from MinecraftServerMixin after prepareLevels completes. */
    public static synchronized void onPrepareLevelsEnd(
            MinecraftServer server, ServerLevel overworld, int spawnLoaded, int spawnTotal, long spawn3dMs) {
        Session session = prepareSession;
        prepareSession = null;
        if (session == null) {
            return;
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("spawnChunkRadius", overworld.getGameRules().getInt(GameRules.RULE_SPAWN_CHUNK_RADIUS));
        extra.put("spawnSectionsLoaded", spawnLoaded);
        extra.put("spawnSectionsTotal", spawnTotal);
        extra.put("spawn3dPrepMs", spawn3dMs);
        extra.put("dimensionHeight", overworld.getHeight());
        finishSession(session, extra);
    }

    /** Periodic sample helper usable inside tight loops like prepareLevels. */
    public static synchronized void sampleIfDue() {
        if (prepareSession != null) {
            prepareSession.sampleIfIntervalElapsed();
        }
        if (active != null) {
            active.sampleIfIntervalElapsed();
        }
    }

    public static void onServerTickPre() {
        if (active != null) {
            tickStartNanos = System.nanoTime();
        }
    }

    public static void onServerTickPost() {
        Session current = active;
        if (current == null) {
            tickStartNanos = 0L;
            return;
        }
        if (tickStartNanos != 0L) {
            current.recordTick(System.nanoTime() - tickStartNanos);
            tickStartNanos = 0L;
        }
        current.sampleIfIntervalElapsed();
    }

    private static Summary finishSession(Session session, Map<String, Object> extraMetrics) {
        Summary summary = session.finish(extraMetrics);
        MaxYMod.LOGGER.info("MAXYBENCH_PROFILE_SUMMARY {}", summary.toLogLine());
        Path outPath = resolveOutputPath(session.server, session.label);
        try {
            Files.createDirectories(outPath.getParent());
            Files.writeString(outPath, summary.toJson(), StandardCharsets.UTF_8);
            MaxYMod.LOGGER.info("MAXYBENCH_PROFILE_JSON label={} path={}", session.label, outPath.toAbsolutePath());
        } catch (IOException exception) {
            MaxYMod.LOGGER.warn("Failed to write MaxY bench profile JSON to {}", outPath, exception);
        }
        return summary;
    }

    private static Path resolveOutputPath(MinecraftServer server, String label) {
        String customDir = System.getProperty("maxy.bench.dir");
        Path dir = customDir != null && !customDir.isBlank()
                ? Path.of(customDir)
                : server.getServerDirectory().resolve("bench");
        String safe = label.replaceAll("[^A-Za-z0-9._-]", "_");
        return dir.resolve(safe + ".json");
    }

    private static int classifyThread(@Nullable String name) {
        if (name == null) {
            return GROUP_OTHER;
        }
        if ("Server thread".equals(name)) {
            return GROUP_SERVER;
        }
        if (name.startsWith("Worker-Main") || name.startsWith("Worker-Bootstrap") || name.startsWith("DH-Worker")) {
            return GROUP_WORKER;
        }
        if (name.startsWith("MaxY-SectionRead")) {
            return GROUP_MAXY_READ;
        }
        if (name.startsWith("IO-Worker") || name.startsWith("maxy-section-io") || name.contains("IO")) {
            return GROUP_IO;
        }
        return GROUP_OTHER;
    }

    private static long currentProcessCpuNanos() {
        return SUN_OS_BEAN != null ? Math.max(0L, SUN_OS_BEAN.getProcessCpuTime()) : 0L;
    }

    private static double currentProcessCpuLoad() {
        if (SUN_OS_BEAN == null) {
            return -1.0D;
        }
        double v = SUN_OS_BEAN.getProcessCpuLoad();
        return v >= 0.0D ? v : -1.0D;
    }

    private static double currentSystemCpuLoad() {
        if (SUN_OS_BEAN == null) {
            return -1.0D;
        }
        double v = SUN_OS_BEAN.getCpuLoad();
        return v >= 0.0D ? v : -1.0D;
    }

    private static long[] currentGcTotals() {
        long count = 0L;
        long timeMs = 0L;
        for (GarbageCollectorMXBean bean : GC_BEANS) {
            long c = bean.getCollectionCount();
            long t = bean.getCollectionTime();
            if (c > 0L) {
                count += c;
            }
            if (t > 0L) {
                timeMs += t;
            }
        }
        return new long[] {count, timeMs};
    }

    public static final class Session {
        private static final long SAMPLE_INTERVAL_NANOS = 1_000_000_000L;

        private final MinecraftServer server;
        @Nullable
        private final ServerLevel level;
        private final String label;
        private final int availableProcessors;
        private final long startNanos;
        private final long startProcessCpuNanos;
        private final long heapStartBytes;
        private final long[] gcStart;
        @Nullable
        private final long[] phaseStartNanos;

        private long lastSampleNanos;
        private long lastProcessCpuNanos;
        private long peakHeapBytes;
        private final Map<Long, Long> lastThreadCpuNanos = new HashMap<>();
        private final Map<Long, Long> lastThreadAllocBytes = new HashMap<>();
        private final Map<Long, Integer> threadGroupCache = new HashMap<>();
        private final long[] totalGroupCpuNanos = new long[THREAD_GROUPS.length];
        private long totalAllocatedBytes;
        private double osProcCpuSum;
        private double osProcCpuPeak;
        private int osProcCpuCount;
        private double osSysCpuSum;
        private int osSysCpuCount;
        private int peakWorkerThreads;

        private long[] tickSamples = new long[256];
        private int tickCount;
        private int over50ms;
        private int over100ms;
        private final List<WindowSample> windows = new ArrayList<>();

        private Session(MinecraftServer server, @Nullable ServerLevel level, String label) {
            this.server = server;
            this.level = level;
            this.label = label;
            this.availableProcessors = Math.max(1, OS_BEAN.getAvailableProcessors());
            this.startNanos = System.nanoTime();
            this.lastSampleNanos = this.startNanos;
            this.startProcessCpuNanos = currentProcessCpuNanos();
            this.lastProcessCpuNanos = this.startProcessCpuNanos;
            MemoryUsage heap = MEMORY_BEAN.getHeapMemoryUsage();
            this.heapStartBytes = heap.getUsed();
            this.peakHeapBytes = this.heapStartBytes;
            this.gcStart = currentGcTotals();
            SectionRuntime runtime = level == null ? null : SectionRuntime.get(level);
            this.phaseStartNanos = runtime == null ? null : runtime.copyTickPhaseNanos();
            this.snapshotThreads(null);
        }

        public String label() {
            return this.label;
        }

        private void recordTick(long elapsedNanos) {
            if (this.tickCount == this.tickSamples.length) {
                this.tickSamples = Arrays.copyOf(this.tickSamples, this.tickSamples.length * 2);
            }
            this.tickSamples[this.tickCount++] = elapsedNanos;
            if (elapsedNanos >= 50_000_000L) {
                this.over50ms++;
            }
            if (elapsedNanos >= 100_000_000L) {
                this.over100ms++;
            }
        }

        public void sampleIfIntervalElapsed() {
            long now = System.nanoTime();
            if (now - this.lastSampleNanos < SAMPLE_INTERVAL_NANOS) {
                return;
            }
            this.takeWindowSample(now);
        }

        private void takeWindowSample(long now) {
            long windowWallNanos = Math.max(1L, now - this.lastSampleNanos);
            this.lastSampleNanos = now;

            long procCpuNow = currentProcessCpuNanos();
            long procCpuDelta = Math.max(0L, procCpuNow - this.lastProcessCpuNanos);
            this.lastProcessCpuNanos = procCpuNow;

            long[] groupDelta = new long[THREAD_GROUPS.length];
            long allocDelta = this.snapshotThreads(groupDelta);

            MemoryUsage heap = MEMORY_BEAN.getHeapMemoryUsage();
            long heapUsed = heap.getUsed();
            if (heapUsed > this.peakHeapBytes) {
                this.peakHeapBytes = heapUsed;
            }

            double osProc = currentProcessCpuLoad();
            if (osProc >= 0.0D) {
                this.osProcCpuSum += osProc;
                this.osProcCpuPeak = Math.max(this.osProcCpuPeak, osProc);
                this.osProcCpuCount++;
            }
            double osSys = currentSystemCpuLoad();
            if (osSys >= 0.0D) {
                this.osSysCpuSum += osSys;
                this.osSysCpuCount++;
            }

            double wallSec = windowWallNanos / 1e9;
            double procCores = procCpuDelta / (double) windowWallNanos;
            double procPct = 100.0D * procCores / this.availableProcessors;
            double serverPct = 100.0D * groupDelta[GROUP_SERVER] / windowWallNanos;
            double workerCores = groupDelta[GROUP_WORKER] / (double) windowWallNanos;
            double allocMbPerSec = bytesToMb(allocDelta) / wallSec;

            WindowSample sample = new WindowSample(
                    (now - this.startNanos) / 1_000_000L,
                    windowWallNanos / 1_000_000.0D,
                    procCores,
                    procPct,
                    serverPct,
                    workerCores,
                    bytesToMb(heapUsed),
                    allocMbPerSec);
            this.windows.add(sample);

            MaxYMod.LOGGER.info(
                    "MAXYBENCH_SAMPLE label={} t={}ms procCores={} procCpuPct={} serverCpuPct={} workerCores={} heapMb={} allocMbPerSec={}",
                    this.label,
                    sample.elapsedMs(),
                    format2(sample.procCores()),
                    format1(sample.procCpuPct()),
                    format1(sample.serverCpuPct()),
                    format2(sample.workerCores()),
                    format1(sample.heapMb()),
                    format1(sample.allocMbPerSec()));
        }

        private long snapshotThreads(@Nullable long[] groupDeltaOut) {
            long[] ids = THREAD_BEAN.getAllThreadIds();
            long[] allocs = SUN_THREAD_BEAN != null && SUN_THREAD_BEAN.isThreadAllocatedMemorySupported()
                    ? SUN_THREAD_BEAN.getThreadAllocatedBytes(ids)
                    : null;
            int workers = 0;
            long allocDeltaTotal = 0L;
            for (int i = 0; i < ids.length; i++) {
                long id = ids[i];
                Integer group = this.threadGroupCache.get(id);
                if (group == null) {
                    ThreadInfo info = THREAD_BEAN.getThreadInfo(id, 0);
                    group = classifyThread(info == null ? null : info.getThreadName());
                    this.threadGroupCache.put(id, group);
                }
                if (group == GROUP_WORKER) {
                    workers++;
                }
                long cpu = THREAD_BEAN.isThreadCpuTimeSupported() ? THREAD_BEAN.getThreadCpuTime(id) : -1L;
                if (cpu >= 0L) {
                    Long prev = this.lastThreadCpuNanos.put(id, cpu);
                    long delta = prev == null ? 0L : Math.max(0L, cpu - prev);
                    this.totalGroupCpuNanos[group] += delta;
                    if (groupDeltaOut != null) {
                        groupDeltaOut[group] += delta;
                    }
                }
                if (allocs != null && allocs[i] >= 0L) {
                    Long prevAlloc = this.lastThreadAllocBytes.put(id, allocs[i]);
                    long deltaAlloc = prevAlloc == null ? 0L : Math.max(0L, allocs[i] - prevAlloc);
                    this.totalAllocatedBytes += deltaAlloc;
                    allocDeltaTotal += deltaAlloc;
                }
            }
            if (workers > this.peakWorkerThreads) {
                this.peakWorkerThreads = workers;
            }
            return allocDeltaTotal;
        }

        private Summary finish(Map<String, Object> extraMetrics) {
            long now = System.nanoTime();
            // Flush final deltas since last window sample.
            long[] finalGroupDelta = new long[THREAD_GROUPS.length];
            this.snapshotThreads(finalGroupDelta);
            long wallNanos = Math.max(1L, now - this.startNanos);
            long procCpuNanos = Math.max(0L, currentProcessCpuNanos() - this.startProcessCpuNanos);

            MemoryUsage heap = MEMORY_BEAN.getHeapMemoryUsage();
            long heapEndBytes = heap.getUsed();
            if (heapEndBytes > this.peakHeapBytes) {
                this.peakHeapBytes = heapEndBytes;
            }
            MemoryUsage nonHeap = MEMORY_BEAN.getNonHeapMemoryUsage();
            long[] gcEnd = currentGcTotals();
            long gcCount = Math.max(0L, gcEnd[0] - this.gcStart[0]);
            long gcTimeMs = Math.max(0L, gcEnd[1] - this.gcStart[1]);

            long[] sortedTicks = Arrays.copyOf(this.tickSamples, this.tickCount);
            Arrays.sort(sortedTicks);

            Map<String, Double> phaseMs = new LinkedHashMap<>();
            SectionRuntime runtime = this.level == null ? null : SectionRuntime.get(this.level);
            if (runtime != null && this.phaseStartNanos != null) {
                long[] phaseEnd = runtime.copyTickPhaseNanos();
                String[] names = SectionRuntime.tickPhaseNames();
                for (int i = 0; i < Math.min(names.length, Math.min(phaseEnd.length, this.phaseStartNanos.length)); i++) {
                    long delta = Math.max(0L, phaseEnd[i] - this.phaseStartNanos[i]);
                    phaseMs.put(names[i], delta / 1_000_000.0D);
                }
            }

            Map<String, Object> runtimeState = new LinkedHashMap<>();
            if (runtime != null) {
                SectionRuntime.SectionStats stats = runtime.snapshot();
                runtimeState.put("columns", stats.columns());
                runtimeState.put("holders", stats.holders());
                runtimeState.put("tickets", stats.tickets());
                runtimeState.put("activeSections", stats.activeSections());
                runtimeState.put("storeSections", stats.storeSections());
                runtimeState.put("storeChunks", stats.storeChunks());
                runtimeState.put("pendingUnloads", stats.pendingUnloads());
                var bus = runtime.deferredWriteBus();
                runtimeState.put("deferredPending", bus.pendingWriteCount());
                runtimeState.put("spilledSections", bus.spilledSectionCount());
                synchronized (bus) {
                    runtimeState.put("marksCompleted", bus.marks().completedCount());
                    runtimeState.put("marksEmpty", bus.marks().emptyCount());
                    runtimeState.put("marksWords", bus.marks().words());
                }
            }

            List<String> genTimings = this.level == null
                    ? List.of()
                    : GenerationTimings.report(this.level.getSectionsCount());

            return new Summary(
                    this.label,
                    this.availableProcessors,
                    wallNanos / 1_000_000.0D,
                    this.tickCount,
                    this.tickCount / (wallNanos / 1e9),
                    averageMs(sortedTicks),
                    percentileMs(sortedTicks, 0.50D),
                    percentileMs(sortedTicks, 0.90D),
                    percentileMs(sortedTicks, 0.95D),
                    percentileMs(sortedTicks, 0.99D),
                    sortedTicks.length == 0 ? 0.0D : sortedTicks[sortedTicks.length - 1] / 1_000_000.0D,
                    this.over50ms,
                    this.over100ms,
                    procCpuNanos / 1_000_000.0D,
                    procCpuNanos / (double) wallNanos,
                    100.0D * (procCpuNanos / (double) wallNanos) / this.availableProcessors,
                    this.osProcCpuCount == 0 ? -1.0D : 100.0D * this.osProcCpuSum / this.osProcCpuCount,
                    this.osProcCpuCount == 0 ? -1.0D : 100.0D * this.osProcCpuPeak,
                    this.osSysCpuCount == 0 ? -1.0D : 100.0D * this.osSysCpuSum / this.osSysCpuCount,
                    this.totalGroupCpuNanos[GROUP_SERVER] / 1_000_000.0D,
                    100.0D * this.totalGroupCpuNanos[GROUP_SERVER] / wallNanos,
                    this.totalGroupCpuNanos[GROUP_WORKER] / 1_000_000.0D,
                    this.totalGroupCpuNanos[GROUP_WORKER] / (double) wallNanos,
                    this.peakWorkerThreads,
                    this.totalGroupCpuNanos[GROUP_MAXY_READ] / 1_000_000.0D,
                    this.totalGroupCpuNanos[GROUP_IO] / 1_000_000.0D,
                    this.totalGroupCpuNanos[GROUP_OTHER] / 1_000_000.0D,
                    bytesToMb(this.heapStartBytes),
                    bytesToMb(heapEndBytes),
                    bytesToMb(this.peakHeapBytes),
                    bytesToMb(heap.getCommitted()),
                    bytesToMb(nonHeap.getUsed()),
                    bytesToMb(this.totalAllocatedBytes),
                    bytesToMb(this.totalAllocatedBytes) / (wallNanos / 1e9),
                    gcCount,
                    gcTimeMs,
                    phaseMs,
                    runtimeState,
                    genTimings,
                    new LinkedHashMap<>(extraMetrics),
                    List.copyOf(this.windows));
        }
    }

    public record WindowSample(
            long elapsedMs,
            double windowWallMs,
            double procCores,
            double procCpuPct,
            double serverCpuPct,
            double workerCores,
            double heapMb,
            double allocMbPerSec) {
    }

    public record Summary(
            String label,
            int availableProcessors,
            double wallMs,
            int ticks,
            double tps,
            double tickAvgMs,
            double tickP50Ms,
            double tickP90Ms,
            double tickP95Ms,
            double tickP99Ms,
            double tickMaxMs,
            int over50ms,
            int over100ms,
            double processCpuMs,
            double processCpuCores,
            double processCpuPct,
            double osProcessCpuAvgPct,
            double osProcessCpuPeakPct,
            double osSystemCpuAvgPct,
            double serverCpuMs,
            double serverCpuPct,
            double workerCpuMs,
            double workerCores,
            int peakWorkerThreads,
            double maxyReadCpuMs,
            double ioCpuMs,
            double otherCpuMs,
            double heapStartMb,
            double heapEndMb,
            double heapPeakMb,
            double heapCommittedMb,
            double nonHeapMb,
            double allocatedMb,
            double allocMbPerSec,
            long gcCount,
            long gcTimeMs,
            Map<String, Double> tickPhasesMs,
            Map<String, Object> runtimeState,
            List<String> generationTimings,
            Map<String, Object> extra,
            List<WindowSample> windows) {

        public String toLogLine() {
            StringBuilder sb = new StringBuilder();
            sb.append("label=").append(this.label)
                    .append(" wallMs=").append(format1(this.wallMs))
                    .append(" ticks=").append(this.ticks)
                    .append(" tps=").append(format1(this.tps))
                    .append(" tickP50=").append(format2(this.tickP50Ms))
                    .append(" tickP95=").append(format2(this.tickP95Ms))
                    .append(" tickP99=").append(format2(this.tickP99Ms))
                    .append(" tickMax=").append(format2(this.tickMaxMs))
                    .append(" over50=").append(this.over50ms)
                    .append(" over100=").append(this.over100ms)
                    .append(" | cpu procMs=").append(format1(this.processCpuMs))
                    .append(" procCores=").append(format2(this.processCpuCores))
                    .append(" procPct=").append(format1(this.processCpuPct))
                    .append(" serverPct=").append(format1(this.serverCpuPct))
                    .append(" workerCores=").append(format2(this.workerCores))
                    .append(" readMs=").append(format1(this.maxyReadCpuMs))
                    .append(" ioMs=").append(format1(this.ioCpuMs))
                    .append(" | mem heapStart=").append(format1(this.heapStartMb))
                    .append(" heapEnd=").append(format1(this.heapEndMb))
                    .append(" heapPeak=").append(format1(this.heapPeakMb))
                    .append(" allocMb=").append(format1(this.allocatedMb))
                    .append(" allocRate=").append(format1(this.allocMbPerSec))
                    .append("MB/s gc=").append(this.gcCount).append('/').append(this.gcTimeMs).append("ms");
            if (!this.extra.isEmpty()) {
                sb.append(" | extra=");
                boolean first = true;
                for (Map.Entry<String, Object> entry : this.extra.entrySet()) {
                    if (!first) {
                        sb.append(' ');
                    }
                    first = false;
                    sb.append(entry.getKey()).append('=').append(entry.getValue());
                }
            }
            return sb.toString();
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder(2048);
            sb.append("{\n");
            jsonField(sb, "label", this.label, true);
            jsonField(sb, "availableProcessors", this.availableProcessors, true);
            jsonRaw(sb, "wallMs", round2(this.wallMs), true);
            jsonField(sb, "ticks", this.ticks, true);
            jsonRaw(sb, "tps", round2(this.tps), true);
            sb.append("  \"tick\": {");
            sb.append("\"avgMs\": ").append(round3(this.tickAvgMs))
                    .append(", \"p50Ms\": ").append(round3(this.tickP50Ms))
                    .append(", \"p90Ms\": ").append(round3(this.tickP90Ms))
                    .append(", \"p95Ms\": ").append(round3(this.tickP95Ms))
                    .append(", \"p99Ms\": ").append(round3(this.tickP99Ms))
                    .append(", \"maxMs\": ").append(round3(this.tickMaxMs))
                    .append(", \"over50ms\": ").append(this.over50ms)
                    .append(", \"over100ms\": ").append(this.over100ms)
                    .append("},\n");
            sb.append("  \"cpu\": {");
            sb.append("\"processCpuMs\": ").append(round2(this.processCpuMs))
                    .append(", \"processCpuCores\": ").append(round3(this.processCpuCores))
                    .append(", \"processCpuPct\": ").append(round2(this.processCpuPct))
                    .append(", \"osProcessCpuAvgPct\": ").append(round2(this.osProcessCpuAvgPct))
                    .append(", \"osProcessCpuPeakPct\": ").append(round2(this.osProcessCpuPeakPct))
                    .append(", \"osSystemCpuAvgPct\": ").append(round2(this.osSystemCpuAvgPct))
                    .append(", \"serverCpuMs\": ").append(round2(this.serverCpuMs))
                    .append(", \"serverCpuPct\": ").append(round2(this.serverCpuPct))
                    .append(", \"workerCpuMs\": ").append(round2(this.workerCpuMs))
                    .append(", \"workerCores\": ").append(round3(this.workerCores))
                    .append(", \"peakWorkerThreads\": ").append(this.peakWorkerThreads)
                    .append(", \"maxyReadCpuMs\": ").append(round2(this.maxyReadCpuMs))
                    .append(", \"ioCpuMs\": ").append(round2(this.ioCpuMs))
                    .append(", \"otherCpuMs\": ").append(round2(this.otherCpuMs))
                    .append("},\n");
            sb.append("  \"memory\": {");
            sb.append("\"heapStartMb\": ").append(round2(this.heapStartMb))
                    .append(", \"heapEndMb\": ").append(round2(this.heapEndMb))
                    .append(", \"heapPeakMb\": ").append(round2(this.heapPeakMb))
                    .append(", \"heapCommittedMb\": ").append(round2(this.heapCommittedMb))
                    .append(", \"nonHeapMb\": ").append(round2(this.nonHeapMb))
                    .append(", \"allocatedMb\": ").append(round2(this.allocatedMb))
                    .append(", \"allocMbPerSec\": ").append(round2(this.allocMbPerSec))
                    .append(", \"gcCount\": ").append(this.gcCount)
                    .append(", \"gcTimeMs\": ").append(this.gcTimeMs)
                    .append("},\n");
            sb.append("  \"tickPhasesMs\": ");
            appendMap(sb, this.tickPhasesMs);
            sb.append(",\n  \"runtimeState\": ");
            appendMap(sb, this.runtimeState);
            sb.append(",\n  \"extra\": ");
            appendMap(sb, this.extra);
            sb.append(",\n  \"generationTimings\": [");
            for (int i = 0; i < this.generationTimings.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append('"').append(escapeJson(this.generationTimings.get(i))).append('"');
            }
            sb.append("],\n  \"windows\": [");
            for (int i = 0; i < this.windows.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                WindowSample w = this.windows.get(i);
                sb.append("{\"tMs\": ").append(w.elapsedMs())
                        .append(", \"procCores\": ").append(round3(w.procCores()))
                        .append(", \"procCpuPct\": ").append(round2(w.procCpuPct()))
                        .append(", \"serverCpuPct\": ").append(round2(w.serverCpuPct()))
                        .append(", \"workerCores\": ").append(round3(w.workerCores()))
                        .append(", \"heapMb\": ").append(round2(w.heapMb()))
                        .append(", \"allocMbPerSec\": ").append(round2(w.allocMbPerSec()))
                        .append('}');
            }
            sb.append("]\n}\n");
            return sb.toString();
        }
    }

    private static void appendMap(StringBuilder sb, Map<String, ?> map) {
        sb.append('{');
        boolean first = true;
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append('"').append(escapeJson(entry.getKey())).append("\": ");
            Object v = entry.getValue();
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Number || v instanceof Boolean) {
                sb.append(v instanceof Double d ? round3(d) : v);
            } else {
                sb.append('"').append(escapeJson(v.toString())).append('"');
            }
        }
        sb.append('}');
    }

    private static void jsonRaw(StringBuilder sb, String key, String rawValue, boolean comma) {
        sb.append("  \"").append(escapeJson(key)).append("\": ").append(rawValue).append(comma ? ",\n" : "\n");
    }

    private static void jsonField(StringBuilder sb, String key, Object value, boolean comma) {
        sb.append("  \"").append(escapeJson(key)).append("\": ");
        if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
        } else {
            sb.append('"').append(escapeJson(String.valueOf(value))).append('"');
        }
        sb.append(comma ? ",\n" : "\n");
    }

    private static String escapeJson(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    private static double bytesToMb(long bytes) {
        return bytes / (1024.0D * 1024.0D);
    }

    private static double averageMs(long[] sorted) {
        if (sorted.length == 0) {
            return 0.0D;
        }
        long sum = 0L;
        for (long v : sorted) {
            sum += v;
        }
        return (sum / (double) sorted.length) / 1_000_000.0D;
    }

    private static double percentileMs(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0.0D;
        }
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, idx))] / 1_000_000.0D;
    }

    private static String format1(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String format2(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String round2(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "0.00";
    }

    private static String round3(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.3f", value) : "0.000";
    }
}
