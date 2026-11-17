package com.maxy.debug;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ServerLevel;

/**
 * Test-only collector for the H3b movement benchmark. All entry points are no-ops unless
 * {@code -Dmaxy.benchmark.instrument=true} is set by the benchmark run configuration.
 */
public final class SectionBenchmarkRecorder {
    public static final boolean ENABLED = Boolean.getBoolean("maxy.benchmark.instrument");

    public enum Phase {
        RUN_ALL_UPDATES_INVOKED,
        RUN_ALL_UPDATES_REBUILD,
        TOUCH_SECTION_ACCESS,
        ENSURE_SECTION_ACCESS,
        MATERIALIZE,
        DEMATERIALIZE,
        SEND_CHUNK_IN_MATERIALIZE,
        SEND_CHUNK_IN_DEMATERIALIZE,
        SEND_CHUNK_OTHER,
        STORE_SAVE,
        STORE_LOAD,
        STORE_FLUSH,
        STORE_DELETE,
        ENTITY_RESTORE,
        ENTITY_EXTRACT,
        LIGHT_SECTION_LOAD,
        LIGHT_SECTION_UNLOAD,
        CHUNK_LOAD,
        CHUNK_UNLOAD
    }

    private static final Phase[] PHASES = Phase.values();
    private static final long[] TOTAL_NANOS = new long[PHASES.length];
    private static final long[] TOTAL_CALLS = new long[PHASES.length];
    private static final long[] LAST_NANOS = new long[PHASES.length];
    private static final long[] LAST_CALLS = new long[PHASES.length];
    private static final long[] WINDOW_MAX_NANOS = new long[PHASES.length];

    private static final List<TickSample> SAMPLES = new ArrayList<>();

    private static boolean windowActive;
    private static long windowStartNanos;
    private static String windowLabel = "";
    private static ServerLevel targetLevel;

    private static final Path CSV_PATH = Path.of(System.getProperty(
            "maxy.benchmark.csv",
            "logs/maxy-h3b-ticks.csv"));
    private static boolean csvInitialized;
    private static boolean csvFailureLogged;
    private static int materializeDepth;
    private static int dematerializeDepth;

    private static long totalChunkLoads;
    private static long totalChunkUnloads;
    private static long lastChunkLoads;
    private static long lastChunkUnloads;

    private SectionBenchmarkRecorder() {
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public static void setTargetLevel(ServerLevel level) {
        if (!ENABLED) {
            return;
        }

        targetLevel = level;
    }

    public static void recordCall(Phase phase) {
        if (!ENABLED) {
            return;
        }

        TOTAL_CALLS[phase.ordinal()]++;
    }

    public static void record(Phase phase, long nanos) {
        if (!ENABLED || nanos < 0L) {
            return;
        }

        int index = phase.ordinal();
        TOTAL_NANOS[index] += nanos;
        TOTAL_CALLS[index]++;
        if (windowActive && nanos > WINDOW_MAX_NANOS[index]) {
            WINDOW_MAX_NANOS[index] = nanos;
        }
    }

    public static void enterMaterialize() {
        if (ENABLED) {
            materializeDepth++;
        }
    }

    public static void exitMaterialize() {
        if (ENABLED && materializeDepth > 0) {
            materializeDepth--;
        }
    }

    public static void enterDematerialize() {
        if (ENABLED) {
            dematerializeDepth++;
        }
    }

    public static void exitDematerialize() {
        if (ENABLED && dematerializeDepth > 0) {
            dematerializeDepth--;
        }
    }

    public static Phase sendChunkPhase() {
        if (materializeDepth > 0) {
            return Phase.SEND_CHUNK_IN_MATERIALIZE;
        }
        if (dematerializeDepth > 0) {
            return Phase.SEND_CHUNK_IN_DEMATERIALIZE;
        }
        return Phase.SEND_CHUNK_OTHER;
    }

    public static void recordChunkLoad() {
        if (ENABLED) {
            totalChunkLoads++;
        }
    }

    public static void recordChunkUnload() {
        if (ENABLED) {
            totalChunkUnloads++;
        }
    }

    public static void startWindow(String label) {
        if (!ENABLED) {
            return;
        }

        SAMPLES.clear();
        Arrays.fill(WINDOW_MAX_NANOS, 0L);
        windowLabel = label;
        windowStartNanos = System.nanoTime();
        windowActive = true;
        initializeCsv();
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] WINDOW_START label={} dimension={}",
                label,
                targetLevel == null ? "none" : targetLevel.dimension().location());
    }

    public static void endTick(long tickNanos) {
        if (!ENABLED) {
            return;
        }

        TickSample sample = new TickSample(tickNanos);
        for (int index = 0; index < PHASES.length; index++) {
            sample.phaseNanos[index] = TOTAL_NANOS[index] - LAST_NANOS[index];
            sample.phaseCalls[index] = (int) Math.min(
                    Integer.MAX_VALUE,
                    TOTAL_CALLS[index] - LAST_CALLS[index]);
            LAST_NANOS[index] = TOTAL_NANOS[index];
            LAST_CALLS[index] = TOTAL_CALLS[index];
        }

        sample.chunkLoads = (int) (totalChunkLoads - lastChunkLoads);
        sample.chunkUnloads = (int) (totalChunkUnloads - lastChunkUnloads);
        lastChunkLoads = totalChunkLoads;
        lastChunkUnloads = totalChunkUnloads;

        if (targetLevel != null) {
            SectionRuntime runtime = SectionRuntime.get(targetLevel);
            if (runtime != null) {
                SectionRuntime.SectionStats stats = runtime.snapshot();
                sample.columns = stats.columns();
                sample.activeSections = stats.activeSections();
                sample.holders = stats.holders();
                sample.tickets = stats.tickets();
                sample.storeSections = stats.storeSections();
                sample.storeChunks = stats.storeChunks();
                sample.pendingUnloads = stats.pendingUnloads();
                sample.schedulerQueued = runtime.generationScheduler().queuedWorkCount();
                sample.schedulerTasks = runtime.generationScheduler().taskCount();
                sample.schedulerDeferred = runtime.generationScheduler().deferredTaskCount();
                sample.schedulerDependencies = runtime.generationScheduler().dependencyCount();
                sample.pendingAccess = runtime.pendingGeneratedAccessCount();
                sample.maxyTickNanos = stats.lastTickNanos();
            }
        }

        if (windowActive) {
            SAMPLES.add(sample);
        }
    }

    public static void stopAndReport() {
        if (!ENABLED || !windowActive) {
            return;
        }

        windowActive = false;
        long wallNanos = System.nanoTime() - windowStartNanos;
        int sampleCount = SAMPLES.size();
        if (sampleCount == 0) {
            MaxYMod.LOGGER.info(
                    "[MaxYMovementBenchmark] WINDOW label={} samples=0 wallMs={}",
                    windowLabel,
                    millis(wallNanos));
            return;
        }

        long[] sorted = new long[sampleCount];
        long[] phaseNanos = new long[PHASES.length];
        long[] phaseCalls = new long[PHASES.length];
        long tickSumNanos = 0L;
        int over50 = 0;
        int over100 = 0;
        int over2000 = 0;
        TickSample worst = SAMPLES.get(0);
        for (int index = 0; index < sampleCount; index++) {
            TickSample sample = SAMPLES.get(index);
            sorted[index] = sample.tickNanos;
            tickSumNanos += sample.tickNanos;
            if (sample.tickNanos > worst.tickNanos) {
                worst = sample;
            }
            if (sample.tickNanos >= 50_000_000L) {
                over50++;
            }
            if (sample.tickNanos >= 100_000_000L) {
                over100++;
            }
            if (sample.tickNanos >= 2_000_000_000L) {
                over2000++;
            }
            for (int phase = 0; phase < PHASES.length; phase++) {
                phaseNanos[phase] += sample.phaseNanos[phase];
                phaseCalls[phase] += sample.phaseCalls[phase];
            }
        }

        Arrays.sort(sorted);
        TickSample first = SAMPLES.get(0);
        TickSample last = SAMPLES.get(sampleCount - 1);
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] WINDOW label={} samples={} wallMs={} tickSumMs={} "
                        + "p50Ms={} p90Ms={} p95Ms={} p99Ms={} p99.9Ms={} maxMs={} "
                        + "over50ms={} over100ms={} over2000ms={}",
                windowLabel,
                sampleCount,
                millis(wallNanos),
                millis(tickSumNanos),
                millis(percentile(sorted, 0.50D)),
                millis(percentile(sorted, 0.90D)),
                millis(percentile(sorted, 0.95D)),
                millis(percentile(sorted, 0.99D)),
                millis(percentile(sorted, 0.999D)),
                millis(sorted[sampleCount - 1]),
                over50,
                over100,
                over2000);

        StringBuilder phases = new StringBuilder();
        for (int index = 0; index < PHASES.length; index++) {
            if (phaseCalls[index] == 0L && phaseNanos[index] == 0L) {
                continue;
            }

            if (!phases.isEmpty()) {
                phases.append(" | ");
            }

            phases.append(PHASES[index].name().toLowerCase(Locale.ROOT))
                    .append(" calls=").append(phaseCalls[index])
                    .append(" ms=").append(millis(phaseNanos[index]))
                    .append(" maxMs=").append(millis(WINDOW_MAX_NANOS[index]));
        }
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] WINDOW_OPS label={} {}", windowLabel, phases);

        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] WINDOW_STATE label={} "
                        + "columns={}->{} activeSections={}->{} holders={}->{} tickets={}->{} "
                        + "storeSections={}->{} storeChunks={}->{} pendingUnloads={}->{} "
                        + "schedulerQueued={}->{} schedulerTasks={}->{} schedulerDeferred={}->{} "
                        + "schedulerDependencies={}->{} pendingAccess={}->{} "
                        + "chunkLoads={} chunkUnloads={} maxyTickMaxMs={}",
                windowLabel,
                first.columns,
                last.columns,
                first.activeSections,
                last.activeSections,
                first.holders,
                last.holders,
                first.tickets,
                last.tickets,
                first.storeSections,
                last.storeSections,
                first.storeChunks,
                last.storeChunks,
                first.pendingUnloads,
                last.pendingUnloads,
                first.schedulerQueued,
                last.schedulerQueued,
                first.schedulerTasks,
                last.schedulerTasks,
                first.schedulerDeferred,
                last.schedulerDeferred,
                first.schedulerDependencies,
                last.schedulerDependencies,
                first.pendingAccess,
                last.pendingAccess,
                sumChunkLoads(),
                sumChunkUnloads(),
                millis(maxMaxyTickNanos()));

        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] WINDOW_WORST label={} sample={} tickMs={} "
                        + "runAllUpdatesInvoked={} runAllUpdatesRebuild={}/{}ms "
                        + "touchSectionAccess={} ensureSectionAccess={} "
                        + "materialize={}/{}ms dematerialize={}/{}ms "
                        + "sendChunkMat={}/{}ms sendChunkDem={}/{}ms sendChunkOther={}/{}ms "
                        + "storeSave={}/{}ms storeLoad={}/{}ms storeFlush={}/{}ms "
                        + "entityRestore={}/{}ms entityExtract={}/{}ms "
                        + "lightLoad={}/{}ms lightUnload={}/{}ms "
                        + "chunkLoads={} chunkUnloads={} maxyTickMs={} holders={} tickets={} activeSections={}",
                windowLabel,
                SAMPLES.indexOf(worst),
                millis(worst.tickNanos),
                worst.phaseCalls[Phase.RUN_ALL_UPDATES_INVOKED.ordinal()],
                worst.phaseCalls[Phase.RUN_ALL_UPDATES_REBUILD.ordinal()],
                millis(worst.phaseNanos[Phase.RUN_ALL_UPDATES_REBUILD.ordinal()]),
                worst.phaseCalls[Phase.TOUCH_SECTION_ACCESS.ordinal()],
                worst.phaseCalls[Phase.ENSURE_SECTION_ACCESS.ordinal()],
                worst.phaseCalls[Phase.MATERIALIZE.ordinal()],
                millis(worst.phaseNanos[Phase.MATERIALIZE.ordinal()]),
                worst.phaseCalls[Phase.DEMATERIALIZE.ordinal()],
                millis(worst.phaseNanos[Phase.DEMATERIALIZE.ordinal()]),
                worst.phaseCalls[Phase.SEND_CHUNK_IN_MATERIALIZE.ordinal()],
                millis(worst.phaseNanos[Phase.SEND_CHUNK_IN_MATERIALIZE.ordinal()]),
                worst.phaseCalls[Phase.SEND_CHUNK_IN_DEMATERIALIZE.ordinal()],
                millis(worst.phaseNanos[Phase.SEND_CHUNK_IN_DEMATERIALIZE.ordinal()]),
                worst.phaseCalls[Phase.SEND_CHUNK_OTHER.ordinal()],
                millis(worst.phaseNanos[Phase.SEND_CHUNK_OTHER.ordinal()]),
                worst.phaseCalls[Phase.STORE_SAVE.ordinal()],
                millis(worst.phaseNanos[Phase.STORE_SAVE.ordinal()]),
                worst.phaseCalls[Phase.STORE_LOAD.ordinal()],
                millis(worst.phaseNanos[Phase.STORE_LOAD.ordinal()]),
                worst.phaseCalls[Phase.STORE_FLUSH.ordinal()],
                millis(worst.phaseNanos[Phase.STORE_FLUSH.ordinal()]),
                worst.phaseCalls[Phase.ENTITY_RESTORE.ordinal()],
                millis(worst.phaseNanos[Phase.ENTITY_RESTORE.ordinal()]),
                worst.phaseCalls[Phase.ENTITY_EXTRACT.ordinal()],
                millis(worst.phaseNanos[Phase.ENTITY_EXTRACT.ordinal()]),
                worst.phaseCalls[Phase.LIGHT_SECTION_LOAD.ordinal()],
                millis(worst.phaseNanos[Phase.LIGHT_SECTION_LOAD.ordinal()]),
                worst.phaseCalls[Phase.LIGHT_SECTION_UNLOAD.ordinal()],
                millis(worst.phaseNanos[Phase.LIGHT_SECTION_UNLOAD.ordinal()]),
                worst.chunkLoads,
                worst.chunkUnloads,
                millis(worst.maxyTickNanos),
                worst.holders,
                worst.tickets,
                worst.activeSections);

        writeCsvSamples();
    }

    private static void initializeCsv() {
        if (csvInitialized) {
            return;
        }

        csvInitialized = true;
        String header = "window,sample,tickMs,runAllUpdatesInvoked,runAllUpdatesRebuild,"
                + "runAllUpdatesMs,touchSectionAccess,ensureSectionAccess,"
                + "materializeCalls,materializeMs,dematerializeCalls,dematerializeMs,"
                + "sendChunkMatCalls,sendChunkMatMs,sendChunkDemCalls,sendChunkDemMs,"
                + "sendChunkOtherCalls,sendChunkOtherMs,"
                + "storeSaveCalls,storeSaveMs,storeLoadCalls,storeLoadMs,"
                + "storeFlushCalls,storeFlushMs,storeDeleteCalls,storeDeleteMs,"
                + "entityRestoreCalls,entityRestoreMs,entityExtractCalls,entityExtractMs,"
                + "lightLoadCalls,lightLoadMs,lightUnloadCalls,lightUnloadMs,"
                + "chunkLoads,chunkUnloads,holders,tickets,activeSections,"
                + "schedulerQueued,schedulerTasks,schedulerDeferred,schedulerDependencies,pendingAccess,maxyTickMs"
                + System.lineSeparator();
        try {
            Path parent = CSV_PATH.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    CSV_PATH,
                    header,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        } catch (IOException exception) {
            logCsvFailure(exception);
        }
    }

    private static void writeCsvSamples() {
        StringBuilder output = new StringBuilder();
        for (int index = 0; index < SAMPLES.size(); index++) {
            TickSample sample = SAMPLES.get(index);
            output.append(windowLabel).append(',')
                    .append(index).append(',')
                    .append(millis(sample.tickNanos)).append(',')
                    .append(sample.phaseCalls[Phase.RUN_ALL_UPDATES_INVOKED.ordinal()]).append(',')
                    .append(sample.phaseCalls[Phase.RUN_ALL_UPDATES_REBUILD.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.RUN_ALL_UPDATES_REBUILD.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.TOUCH_SECTION_ACCESS.ordinal()]).append(',')
                    .append(sample.phaseCalls[Phase.ENSURE_SECTION_ACCESS.ordinal()]).append(',')
                    .append(sample.phaseCalls[Phase.MATERIALIZE.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.MATERIALIZE.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.DEMATERIALIZE.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.DEMATERIALIZE.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.SEND_CHUNK_IN_MATERIALIZE.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.SEND_CHUNK_IN_MATERIALIZE.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.SEND_CHUNK_IN_DEMATERIALIZE.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.SEND_CHUNK_IN_DEMATERIALIZE.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.SEND_CHUNK_OTHER.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.SEND_CHUNK_OTHER.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.STORE_SAVE.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.STORE_SAVE.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.STORE_LOAD.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.STORE_LOAD.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.STORE_FLUSH.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.STORE_FLUSH.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.STORE_DELETE.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.STORE_DELETE.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.ENTITY_RESTORE.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.ENTITY_RESTORE.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.ENTITY_EXTRACT.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.ENTITY_EXTRACT.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.LIGHT_SECTION_LOAD.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.LIGHT_SECTION_LOAD.ordinal()])).append(',')
                    .append(sample.phaseCalls[Phase.LIGHT_SECTION_UNLOAD.ordinal()]).append(',')
                    .append(millis(sample.phaseNanos[Phase.LIGHT_SECTION_UNLOAD.ordinal()])).append(',')
                    .append(sample.chunkLoads).append(',')
                    .append(sample.chunkUnloads).append(',')
                    .append(sample.holders).append(',')
                    .append(sample.tickets).append(',')
                    .append(sample.activeSections).append(',')
                    .append(sample.schedulerQueued).append(',')
                    .append(sample.schedulerTasks).append(',')
                    .append(sample.schedulerDeferred).append(',')
                    .append(sample.schedulerDependencies).append(',')
                    .append(sample.pendingAccess).append(',')
                    .append(millis(sample.maxyTickNanos)).append(System.lineSeparator());
        }

        try {
            Files.writeString(
                    CSV_PATH,
                    output,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE);
        } catch (IOException exception) {
            logCsvFailure(exception);
        }
    }

    private static void logCsvFailure(IOException exception) {
        if (csvFailureLogged) {
            return;
        }

        csvFailureLogged = true;
        MaxYMod.LOGGER.warn("[MaxYMovementBenchmark] failed to write {}", CSV_PATH, exception);
    }

    private static long sumChunkLoads() {
        long total = 0L;
        for (TickSample sample : SAMPLES) {
            total += sample.chunkLoads;
        }
        return total;
    }

    private static long sumChunkUnloads() {
        long total = 0L;
        for (TickSample sample : SAMPLES) {
            total += sample.chunkUnloads;
        }
        return total;
    }

    private static long maxMaxyTickNanos() {
        long max = 0L;
        for (TickSample sample : SAMPLES) {
            if (sample.maxyTickNanos > max) {
                max = sample.maxyTickNanos;
            }
        }
        return max;
    }

    private static long percentile(long[] sorted, double percentile) {
        int index = (int) Math.ceil(percentile * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    private static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0D);
    }

    private static final class TickSample {
        private final long tickNanos;
        private final long[] phaseNanos = new long[PHASES.length];
        private final int[] phaseCalls = new int[PHASES.length];
        private int chunkLoads;
        private int chunkUnloads;
        private int columns;
        private int activeSections;
        private int holders;
        private int tickets;
        private int storeSections;
        private int storeChunks;
        private int pendingUnloads;
        private int schedulerQueued;
        private int schedulerTasks;
        private int schedulerDeferred;
        private int schedulerDependencies;
        private int pendingAccess;
        private long maxyTickNanos;

        private TickSample(long tickNanos) {
            this.tickNanos = tickNanos;
        }
    }
}
