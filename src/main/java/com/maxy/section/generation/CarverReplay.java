package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

import javax.annotation.Nullable;

import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.carver.CanyonWorldCarver;
import net.minecraft.world.level.levelgen.carver.CarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CaveWorldCarver;
import net.minecraft.world.level.levelgen.carver.NetherWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;

/**
 * Traces each column's carver tunnels once and replays them per section.
 *
 * <p>Vanilla {@code applyCarvers} walks every carver start in the 17x17 source chunks and traces
 * its tunnel (an RNG walk that only depends on the seed, the config, the level-wide carving
 * context and the target chunk position), calling {@code WorldCarver.carveEllipsoid} along the
 * way; only {@code carveEllipsoid} reads or writes blocks. Every section of a column traced the
 * same tunnels again. Here the first section of a column records the ellipsoid calls of each carve
 * call (identified by its position in the deterministic carve loop) and every section replays the
 * ones that reach its Y band, in the recorded order, through vanilla {@code carveEllipsoid}.</p>
 *
 * <p>Only vanilla's own carver classes are recorded: their tracing provably does not read the
 * chunk. Any other carver runs unchanged. Thread-safe; sections of a column run concurrently.</p>
 */
public final class CarverReplay {
    /** One recorded {@code carveEllipsoid} call. */
    public record Ellipsoid(
            WorldCarver<?> carver,
            CarverConfiguration config,
            double x,
            double y,
            double z,
            double horizontalRadius,
            double verticalRadius,
            WorldCarver.CarveSkipChecker skipChecker) {
        boolean reaches(int minY, int maxY) {
            return this.y + this.verticalRadius + 2 >= minY && this.y - this.verticalRadius - 2 < maxY;
        }
    }

    /**
     * Lock-free per-column recording indexed by sequential carve call index. Avoids {@code Integer}
     * boxing, lambda allocations, and {@code ConcurrentHashMap} hashing on the hot replay path.
     */
    private static final class ColumnRecord {
        private static final int FAST_SLOTS = 512;
        private final AtomicReferenceArray<List<Ellipsoid>> fast = new AtomicReferenceArray<>(FAST_SLOTS);
        private volatile ConcurrentHashMap<Integer, List<Ellipsoid>> overflow;

        @Nullable
        List<Ellipsoid> get(int index) {
            if (index >= 0 && index < FAST_SLOTS) {
                return this.fast.get(index);
            }
            ConcurrentHashMap<Integer, List<Ellipsoid>> map = this.overflow;
            return map == null ? null : map.get(index);
        }

        List<Ellipsoid> putIfAbsent(int index, List<Ellipsoid> value) {
            if (index >= 0 && index < FAST_SLOTS) {
                if (this.fast.compareAndSet(index, null, value)) {
                    return value;
                }
                return this.fast.get(index);
            }
            ConcurrentHashMap<Integer, List<Ellipsoid>> map = this.overflow;
            if (map == null) {
                synchronized (this) {
                    map = this.overflow;
                    if (map == null) {
                        map = new ConcurrentHashMap<>();
                        this.overflow = map;
                    }
                }
            }
            List<Ellipsoid> existing = map.putIfAbsent(index, value);
            return existing != null ? existing : value;
        }
    }

    private static final Set<Class<?>> TRACE_ONLY_CARVERS =
            Set.of(CaveWorldCarver.class, CanyonWorldCarver.class, NetherWorldCarver.class);
    // ponytail: bounded LRU of columns per random state. A column's sections are spread over time
    // (generation is nearest-first in 3D), so this covers a large view distance; recordings only
    // keep ellipsoids within reach of the column, a few hundred per column.
    private static final int COLUMN_CAPACITY = 8192;
    private static final Map<RandomState, Map<Long, ColumnRecord>> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<CarverReplay> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<List<Ellipsoid>> RECORDING = new ThreadLocal<>();
    private static volatile boolean enabled = true;

    private final ColumnRecord column;
    private final int minY;
    private final int maxY;
    private int callIndex;

    private CarverReplay(ColumnRecord column, int minY, int maxY) {
        this.column = column;
        this.minY = minY;
        this.maxY = maxY;
    }

    /** Forgets one column's recorded ellipsoids (they are traced again the next time a section of it carves). */
    public static void forgetColumn(RandomState randomState, long columnKey) {
        Map<Long, ColumnRecord> columns = CACHE.get(randomState);
        if (columns != null) {
            synchronized (columns) {
                columns.remove(columnKey);
            }
        }
    }

    /** Dev measurement: forgets every recorded column. */
    public static void clearForMeasure() {
        CACHE.clear();
    }

    /** Test switch: GameTests compare replay against vanilla tracing. */
    public static void setEnabled(boolean value) {
        enabled = value;
    }

    /** Starts a section's carve pass; must be paired with {@link #end()}. */
    public static void begin(RandomState randomState, long columnKey, int sectionMinY) {
        if (!enabled) {
            return;
        }
        Map<Long, ColumnRecord> columns = CACHE.computeIfAbsent(randomState, state ->
                new LinkedHashMap<>(64, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Long, ColumnRecord> eldest) {
                        return this.size() > COLUMN_CAPACITY;
                    }
                });
        ColumnRecord column;
        synchronized (columns) {
            column = columns.computeIfAbsent(columnKey, key -> new ColumnRecord());
        }
        CURRENT.set(new CarverReplay(column, sectionMinY, sectionMinY + 16));
    }

    public static void end() {
        CURRENT.remove();
    }

    @Nullable
    public static CarverReplay current() {
        return CURRENT.get();
    }

    /** Index of the next carve call in this section's deterministic carve loop. */
    public int nextCall() {
        return this.callIndex++;
    }

    public static boolean traceOnly(WorldCarver<?> carver) {
        return TRACE_ONLY_CARVERS.contains(carver.getClass());
    }

    /** Recorded ellipsoids of carve call {@code index}, tracing it with {@code trace} the first time. */
    public List<Ellipsoid> ellipsoids(int index, Runnable trace) {
        List<Ellipsoid> cached = this.column.get(index);
        if (cached != null) {
            return cached;
        }
        List<Ellipsoid> recorded = new ArrayList<>();
        RECORDING.set(recorded);
        try {
            trace.run();
        } finally {
            RECORDING.remove();
        }
        return this.column.putIfAbsent(index, recorded.isEmpty() ? List.of() : List.copyOf(recorded));
    }

    public boolean reaches(Ellipsoid ellipsoid) {
        return ellipsoid.reaches(this.minY, this.maxY);
    }

    /** Called by {@code WorldCarverMixin}: the active recording, or null when carving for real. */
    @Nullable
    public static List<Ellipsoid> recording() {
        return RECORDING.get();
    }
}
