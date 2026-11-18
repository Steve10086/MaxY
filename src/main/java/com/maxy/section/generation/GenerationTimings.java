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
                stages.put(stage, new LongAdder[] {new LongAdder(), new LongAdder()});
            }
            TIMINGS.put(path, stages);
        }
    }

    private GenerationTimings() {
    }

    public static Path pathOf(ChunkAccess chunk) {
        return chunk instanceof VanillaSectionTargetChunkAccess ? Path.SECTION : Path.VANILLA;
    }

    public static void record(Path path, Stage stage, long startNanos) {
        LongAdder[] adders = TIMINGS.get(path).get(stage);
        adders[0].add(System.nanoTime() - startNanos);
        adders[1].increment();
    }

    public static void reset() {
        for (Map<Stage, LongAdder[]> stages : TIMINGS.values()) {
            for (LongAdder[] adders : stages.values()) {
                adders[0].reset();
                adders[1].reset();
            }
        }
    }

    /** One line per path and stage: calls, total ms, average ms per call. */
    public static List<String> report(int sectionsPerColumn) {
        List<String> lines = new ArrayList<>();
        lines.add("Generation timing (wall clock in the generator methods; vanilla = per chunk column, "
                + "section = per section, x" + sectionsPerColumn + " = per column-equivalent):");
        for (Stage stage : Stage.values()) {
            LongAdder[] vanilla = TIMINGS.get(Path.VANILLA).get(stage);
            LongAdder[] section = TIMINGS.get(Path.SECTION).get(stage);
            double vanillaAvg = average(vanilla);
            double sectionAvg = average(section);
            // Column metadata is sampled once per column, not per section.
            int multiplier = stage == Stage.COLUMN_METADATA || stage == Stage.SERVER_TICK
                    || stage == Stage.COLUMN_LATENCY ? 1 : sectionsPerColumn;
            lines.add(String.format(
                    "  %-15s vanilla %6d calls %9.1f ms avg %7.3f | section %7d calls %9.1f ms avg %7.3f x%d = %7.3f",
                    stage,
                    vanilla[1].sum(), vanilla[0].sum() / 1e6, vanillaAvg,
                    section[1].sum(), section[0].sum() / 1e6, sectionAvg,
                    multiplier, sectionAvg * multiplier));
        }
        return lines;
    }

    private static double average(LongAdder[] adders) {
        long calls = adders[1].sum();
        return calls == 0 ? 0.0 : adders[0].sum() / 1e6 / calls;
    }
}
