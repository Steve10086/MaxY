package com.maxy.debug;

import java.util.Arrays;

import com.maxy.Config;
import com.maxy.MaxYMod;

import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = MaxYMod.MODID)
public final class ServerTickProfiler {
    private static final boolean PERIODIC = Boolean.getBoolean("maxy.benchmark.periodic");
    private static final int WINDOW_SIZE =
            Math.max(20, Integer.getInteger("maxy.benchmark.window", 200));
    private static final long[] SAMPLES = new long[WINDOW_SIZE];
    private static final long[] FULL_TICK_SAMPLES = new long[WINDOW_SIZE];
    private static final long[] FULL_BUSY_SAMPLES = new long[WINDOW_SIZE];

    private static long tickStartNanos;
    private static int sampleCount;
    private static int fullTickSampleCount;
    private static long totalTicks;
    private static long fullTickTotal;

    private ServerTickProfiler() {
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onServerTickPre(ServerTickEvent.Pre event) {
        tickStartNanos = System.nanoTime();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onServerTickPost(ServerTickEvent.Post event) {
        if (tickStartNanos == 0L) {
            return;
        }

        long elapsed = System.nanoTime() - tickStartNanos;
        tickStartNanos = 0L;
        totalTicks++;
        if (SectionBenchmarkRecorder.ENABLED) {
            SectionBenchmarkRecorder.endTick(elapsed);
        }

        if (!PERIODIC) {
            return;
        }

        SAMPLES[sampleCount++] = elapsed;
        if (sampleCount < SAMPLES.length) {
            return;
        }

        reportAndReset();
    }

    /**
     * Called from {@code MinecraftServer.logFullTickTime}, i.e. the same sample point as the
     * F3+2 TPS chart. Unlike {@link #onServerTickPost}, this interval includes the wait between
     * ticks and survives a server thread that is stuck inside a tick once it finally returns.
     */
    public static void recordFullTickInterval(long nanos, long busyNanos) {
        if (nanos > 0L) {
            com.maxy.section.generation.ChunkStatusTimeline.recordTick(nanos, busyNanos);
        }
        if (!PERIODIC || nanos <= 0L) {
            return;
        }

        fullTickTotal++;
        FULL_TICK_SAMPLES[fullTickSampleCount] = nanos;
        FULL_BUSY_SAMPLES[fullTickSampleCount] = Math.max(0L, busyNanos);
        fullTickSampleCount++;
        if (fullTickSampleCount < FULL_TICK_SAMPLES.length) {
            return;
        }

        reportFullTicksAndReset();
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (SectionBenchmarkRecorder.ENABLED && event.getLevel() instanceof ServerLevel) {
            SectionBenchmarkRecorder.recordChunkLoad();
        }
    }
    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (SectionBenchmarkRecorder.ENABLED && event.getLevel() instanceof ServerLevel) {
            SectionBenchmarkRecorder.recordChunkUnload();
        }
    }

    private static void reportFullTicksAndReset() {
        long[] sorted = Arrays.copyOf(FULL_TICK_SAMPLES, fullTickSampleCount);
        long[] busy = Arrays.copyOf(FULL_BUSY_SAMPLES, fullTickSampleCount);
        Arrays.sort(sorted);
        Arrays.sort(busy);
        MaxYMod.LOGGER.info(
                "[MaxYBenchmark] fullTick ticks={} window={} avgMs={} minMs={} p50Ms={} p90Ms={} p95Ms={} p99Ms={} p99.9Ms={} maxMs={} "
                        + "busyAvgMs={} busyP50Ms={} busyP99Ms={} busyMaxMs={}",
                fullTickTotal,
                fullTickSampleCount,
                millis(average(sorted)),
                millis(sorted[0]),
                millis(percentile(sorted, 0.50D)),
                millis(percentile(sorted, 0.90D)),
                millis(percentile(sorted, 0.95D)),
                millis(percentile(sorted, 0.99D)),
                millis(percentile(sorted, 0.999D)),
                millis(sorted[sorted.length - 1]),
                millis(average(busy)),
                millis(percentile(busy, 0.50D)),
                millis(percentile(busy, 0.99D)),
                millis(busy[busy.length - 1]));
        fullTickSampleCount = 0;
    }

    private static void reportAndReset() {
        long[] sorted = Arrays.copyOf(SAMPLES, sampleCount);
        Arrays.sort(sorted);
        long p50 = percentile(sorted, 0.50D);
        long p90 = percentile(sorted, 0.90D);
        long p95 = percentile(sorted, 0.95D);
        long p99 = percentile(sorted, 0.99D);
        long p999 = percentile(sorted, 0.999D);
        long max = sorted[sorted.length - 1];
        MaxYMod.LOGGER.info(
                "[MaxYBenchmark] serverTick ticks={} window={} sectionLifecycle={} "
                        + "p50Ms={} p90Ms={} p95Ms={} p99Ms={} p99.9Ms={} maxMs={}",
                totalTicks,
                sampleCount,
                Config.SECTION_LIFECYCLE_ENABLED.get(),
                millis(p50),
                millis(p90),
                millis(p95),
                millis(p99),
                millis(p999),
                millis(max));
        sampleCount = 0;
    }

    private static long percentile(long[] sorted, double percentile) {
        int index = (int) Math.ceil(percentile * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    private static long average(long[] values) {
        long sum = 0L;
        for (long value : values) {
            sum += value;
        }
        return values.length == 0 ? 0L : sum / values.length;
    }

    private static String millis(long nanos) {
        return String.format(java.util.Locale.ROOT, "%.3f", nanos / 1_000_000.0D);
    }
}
