package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Wall-clock time spent in the same generator methods by vanilla chunk generation and by section
 * generation, so the two can be compared per column ({@code /maxy gen timing}). Vanilla calls are
 * per chunk column; section calls are per section, so the report also shows section time per
 * column-equivalent (sections per column x average). Thread-safe; recorded from worker threads.
 */
public final class GenerationTimings {
    public enum Stage {
        NOISE,
        SURFACE,
        CARVERS,
        FEATURES,
        COLUMN_METADATA,
        /** Per column: creating the column's shared SURFACE NoiseChunk (once per context). */
        SURFACE_NOISE_CHUNK,
        /** Per column: building the column feature plan (ColumnFeaturePlan), part of one section's FEATURES. */
        FEATURE_PLAN,
        /** Per section, inside FEATURES: getting the column plan (waiting while another section builds it). */
        FEATURE_PLAN_WAIT,
        /** Per section, inside FEATURES: the band's feature set and the section's job list. */
        FEATURE_SETUP,
        /** Per section, inside FEATURES: structure pieces. */
        FEATURE_STRUCTURES,
        /** Per section: the whole worker FEATURES task (region, snapshot, decoration, commit). */
        FEATURE_TASK,
        /** Server thread: session setup, structure stages, NoiseChunk/Beardifier before a worker runs. */
        SERVER_PREP,
        /** Server thread: FEATURES and publication after the worker part. */
        SERVER_FINISH,
        /** Server thread: installing finished sections into chunks. */
        SERVER_MATERIALIZE,
        /** Server thread: whole tickGeneration call (budgeted). */
        SERVER_TICK,
        /** Per column: vanilla NOISE step start until the column is loaded (FULL) in the runtime. */
        COLUMN_LATENCY
    }

    public enum Path {
        VANILLA,
        SECTION
    }

    private static final Map<Path, Map<Stage, LongAdder[]>> TIMINGS = new EnumMap<>(Path.class);

    static {
        for (Path path : Path.values()) {
            Map<Stage, LongAdder[]> stages = new EnumMap<>(Stage.class);
            for (Stage stage : Stage.values()) {
                stages.put(stage, new LongAdder[] {new LongAdder(), new LongAdder(), new LongAdder()});
            }
            TIMINGS.put(path, stages);
        }
    }

    private GenerationTimings() {
    }

    public static Path pathOf(ChunkAccess chunk) {
        return chunk instanceof VanillaSectionTargetChunkAccess ? Path.SECTION : Path.VANILLA;
    }

    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
    // (wall start, cpu start) of the open start() calls on this thread, innermost last.
    private static final ThreadLocal<long[]> OPEN = ThreadLocal.withInitial(() -> new long[32]);
    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    /**
     * A start for {@link #record} that also measures this thread's CPU time, which other load on
     * the machine does not inflate (wall clock in the generator methods does). The matching
     * record must run on the same thread, in nesting order.
     */
    public static long start() {
        long wall = System.nanoTime();
        int[] depth = DEPTH.get();
        if (depth[0] < 16) {
            long[] open = OPEN.get();
            open[depth[0] * 2] = wall;
            open[depth[0] * 2 + 1] = THREADS.getCurrentThreadCpuTime();
            depth[0]++;
        }
        return wall;
    }

    public static void record(Path path, Stage stage, long startNanos) {
        LongAdder[] adders = TIMINGS.get(path).get(stage);
        adders[0].add(System.nanoTime() - startNanos);
        adders[1].increment();
        int[] depth = DEPTH.get();
        long[] open = OPEN.get();
        // Unwinds to this start: an inner start() whose record never ran (an exception) is dropped.
        for (int level = depth[0] - 1; level >= 0; level--) {
            if (open[level * 2] == startNanos) {
                depth[0] = level;
                adders[2].add(THREADS.getCurrentThreadCpuTime() - open[level * 2 + 1]);
                break;
            }
        }
    }

    public static long calls(Path path, Stage stage) {
        return TIMINGS.get(path).get(stage)[1].sum();
    }

    /** {@link FeatureCosts#report}, per decorated column of each path. */
    public static List<String> featureReport(net.minecraft.core.RegistryAccess registries, int sectionsPerColumn, int top) {
        return FeatureCosts.report(registries, top, calls(Path.VANILLA, Stage.FEATURES), calls(Path.SECTION, Stage.FEATURE_PLAN),
                calls(Path.SECTION, Stage.FEATURES) / (double) sectionsPerColumn);
    }

    public static void reset() {
        FeatureCosts.reset();
        for (Map<Stage, LongAdder[]> stages : TIMINGS.values()) {
            for (LongAdder[] adders : stages.values()) {
                for (LongAdder adder : adders) {
                    adder.reset();
                }
            }
        }
    }

    /** One line per path and stage: calls, total ms, average ms per call. */
    public static List<String> report(int sectionsPerColumn) {
        List<String> lines = new ArrayList<>();
        lines.add("Generation timing (wall clock and thread CPU in the generator methods; vanilla = per chunk column, "
                + "section = per section, x" + sectionsPerColumn + " = per column-equivalent):");
        for (Stage stage : Stage.values()) {
            LongAdder[] vanilla = TIMINGS.get(Path.VANILLA).get(stage);
            LongAdder[] section = TIMINGS.get(Path.SECTION).get(stage);
            double vanillaAvg = average(vanilla);
            double sectionAvg = average(section);
            // Column metadata is sampled once per column, not per section.
            int multiplier = stage == Stage.COLUMN_METADATA || stage == Stage.FEATURE_PLAN || stage == Stage.SERVER_TICK
                    || stage == Stage.COLUMN_LATENCY || stage == Stage.SURFACE_NOISE_CHUNK ? 1 : sectionsPerColumn;
            double vanillaCpu = vanilla[1].sum() == 0 ? 0.0 : vanilla[2].sum() / 1e6 / vanilla[1].sum();
            double sectionCpu = section[1].sum() == 0 ? 0.0 : section[2].sum() / 1e6 / section[1].sum();
            lines.add(String.format(
                    "  %-15s vanilla %6d calls %9.1f ms avg %7.3f cpu %7.3f | section %7d calls %9.1f ms avg %7.3f cpu %7.3f x%d = %7.3f cpu %7.3f",
                    stage,
                    vanilla[1].sum(), vanilla[0].sum() / 1e6, vanillaAvg, vanillaCpu,
                    section[1].sum(), section[0].sum() / 1e6, sectionAvg, sectionCpu,
                    multiplier, sectionAvg * multiplier, sectionCpu * multiplier));
        }
        return lines;
    }

    private static double average(LongAdder[] adders) {
        long calls = adders[1].sum();
        return calls == 0 ? 0.0 : adders[0].sum() / 1e6 / calls;
    }
}
