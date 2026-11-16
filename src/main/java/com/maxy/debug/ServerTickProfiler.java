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

    private static long tickStartNanos;
    private static int sampleCount;
    private static long totalTicks;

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

    private static String millis(long nanos) {
        return String.format(java.util.Locale.ROOT, "%.3f", nanos / 1_000_000.0D);
    }
}
