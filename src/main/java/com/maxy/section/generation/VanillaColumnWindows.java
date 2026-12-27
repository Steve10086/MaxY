package com.maxy.section.generation;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import com.maxy.MaxYMod;
import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.MaxYApi;

import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * MaxY's {@link ColumnNoiseWindow} for vanilla's overworld-family generators, declared the way
 * a generator author would: from what vanilla's own settings guarantee.
 *
 * <p>Vanilla overworld surface rules depend on the column (stone depth above or below, water
 * height) only inside {@code abovePreliminarySurface}; below it they are absolute in Y (deepslate,
 * bedrock). A block is above the preliminary surface when it is at or above
 * {@code floor(lerp of the preliminary surface at the four chunk corners) + surfaceDepth - 8}. The
 * window reaches from the noise range's top down to the lowest such level any block of the chunk
 * column can have, minus a margin for the ceiling checks (vanilla's are {@code ON_CEILING}, one
 * block), and down to the lowest preliminary surface of the column's own quart columns, which
 * aquifers read. The preliminary surface is computed here exactly as {@code NoiseChunk} does,
 * scanning the initial density from the top, so it never depends on the window itself.</p>
 *
 * <p>The window's top is where vanilla's own slide makes the column air:
 * {@code NoiseRouterData.slideOverworld} lerps the interpolated density to {@code -0.078125} from
 * {@code topEndOffset} blocks below the noise range's top (64 for the overworld and large biomes, 0
 * for amplified), for the final density and for the initial density the preliminary surface comes
 * from. Interpolation between two corners at or above that height stays negative, so every block
 * there is air or fluid; fluids sit below the sea level or a local aquifer level, which is at most
 * the preliminary surface + 8, itself below that height.</p>
 *
 * <p>Not covered: a block column whose top block lies below the window (a cave entrance reaching
 * deeper than the lowest preliminary surface allows for). Its heightmaps get the level bottom, as
 * {@link ColumnNoiseWindow} declares; surface rules and blocks are unaffected.</p>
 *
 * <p>Only applied while the noise settings are vanilla's own: the entry must come from the vanilla
 * pack ({@link #registerFor}), and at first use the live settings, encoded with every density
 * function, noise and surface rule inlined, must equal vanilla's built-in ones. Mods change the
 * vanilla entry in place (a wrapped noise router, a surface rule getter, wrapped density function
 * registry entries); the pack alone does not show that. Otherwise the window covers the whole noise
 * range (full evaluation).</p>
 */
public final class VanillaColumnWindows implements ColumnNoiseWindow {
    private static final List<ResourceKey<NoiseGeneratorSettings>> OVERWORLD_FAMILY = List.of(
            NoiseGeneratorSettings.OVERWORLD, NoiseGeneratorSettings.LARGE_BIOMES, NoiseGeneratorSettings.AMPLIFIED);
    /** {@code topEndOffset} of {@code NoiseRouterData.slideOverworld}: 0 when amplified, else 64. */
    private static final int SLIDE_TOP_END_OFFSET = 64;
    private static final int CEILING_MARGIN = 8;
    private static final double PRELIMINARY_SURFACE_DENSITY = 0.390625;
    // ponytail: per random state, cleared when full; one window per chunk column.
    private static final int CAPACITY = 1 << 15;

    private final ResourceKey<NoiseGeneratorSettings> key;
    private final NoiseGeneratorSettings settings;
    private final NoiseSettings noise;
    /** Null until the first lookup compares the live settings with vanilla's ({@link #matchesVanilla}). */
    private volatile Boolean vanilla;
    /** First Y at which the slide makes every block air or fluid. */
    private final int airFrom;
    private final Map<RandomState, Map<Long, Range>> cache = Collections.synchronizedMap(new WeakHashMap<>());
    private volatile Map.Entry<RandomState, Map<Long, Range>> lastWindows;
    private final ThreadLocal<ThreadInitialCache> initialCache = ThreadLocal.withInitial(ThreadInitialCache::new);

    private static final class ThreadInitialCache {
        RandomState randomState;
        DensityFunction initialDensity;
        final ColumnClimate2DCache.MutableContext ctx = new ColumnClimate2DCache.MutableContext();
    }

    private VanillaColumnWindows(ResourceKey<NoiseGeneratorSettings> key, NoiseGeneratorSettings settings, boolean amplified) {
        this.key = key;
        this.settings = settings;
        this.noise = settings.noiseSettings();
        this.airFrom = this.noise.minY() + this.noise.height() - (amplified ? 0 : SLIDE_TOP_END_OFFSET);
    }

    /** Vanilla's overworld window for other settings built on vanilla's overworld router and surface rules. */
    public static ColumnNoiseWindow overworldLike(NoiseGeneratorSettings settings) {
        VanillaColumnWindows window = new VanillaColumnWindows(NoiseGeneratorSettings.OVERWORLD, settings, false);
        window.vanilla = true;
        return window;
    }

    /** Registers the window for each overworld-family key whose entry comes from the vanilla pack. */
    public static void registerFor(RegistryAccess registries) {
        Registry<NoiseGeneratorSettings> registry = registries.registryOrThrow(Registries.NOISE_SETTINGS);
        for (ResourceKey<NoiseGeneratorSettings> key : OVERWORLD_FAMILY) {
            boolean vanilla = registry.registrationInfo(key)
                    .flatMap(info -> info.knownPackInfo())
                    .map(KnownPack::isVanilla)
                    .orElse(false);
            NoiseGeneratorSettings settings = registry.get(key);
            MaxYApi.registerColumnNoiseWindow(key, vanilla && settings != null
                    ? new VanillaColumnWindows(key, settings, key == NoiseGeneratorSettings.AMPLIFIED)
                    : null);
            if (!vanilla && settings != null) {
                MaxYMod.LOGGER.info("MaxY: noise settings {} are not vanilla's; no column window for them", key.location());
            }
        }
    }

    /** Returns the already-cached chunk range if present, or null without triggering computation. */
    @Nullable
    Range peekCached(ChunkPos column, RandomState randomState) {
        Boolean vanilla = this.vanilla;
        if (vanilla == null) {
            vanilla = this.verify();
        }
        if (!vanilla) {
            return new Range(this.noise.minY(), this.noise.minY() + this.noise.height() - 1);
        }
        Map.Entry<RandomState, Map<Long, Range>> last = this.lastWindows;
        Map<Long, Range> windows;
        if (last != null && last.getKey() == randomState) {
            windows = last.getValue();
        } else {
            windows = this.cache.get(randomState);
            if (windows == null) {
                return null;
            }
            this.lastWindows = Map.entry(randomState, windows);
        }
        return windows.get(column.toLong());
    }

    /** True once live settings are verified to equal vanilla's built-in settings. */
    boolean isVanillaVerified() {
        Boolean v = this.vanilla;
        if (v == null) {
            v = this.verify();
        }
        return v;
    }

    /** First Y at which vanilla's slide guarantees every block is air or fluid. */
    int airFrom() {
        return this.airFrom;
    }

    /** Lowest possible {@code surfaceDepth} offset for {@code randomState}. */
    int minSurfaceDepth(RandomState randomState) {
        return (int) (-randomState.getOrCreateNoise(Noises.SURFACE).maxValue() * 2.75 + 3.0);
    }

    /**
     * Single-column preliminary surface level using a caller-supplied (DAG-cached) {@code initialDensity}
     * and reusable {@code ctx}, matching {@link #preliminarySurface(DensityFunction, int, int, int)} exactly.
     */
    int preliminarySurfaceColumn(
            DensityFunction initialDensity,
            ColumnClimate2DCache.MutableContext ctx,
            int x,
            int z) {
        return this.preliminarySurface(initialDensity, ctx, x, z, this.noise.minY() + this.noise.height());
    }

    /** Lower bound margin applied below the lowest preliminary surface to form {@link Range#minY()}. */
    static int surfaceLowerMargin(int minSurfaceDepth) {
        return Math.min(0, minSurfaceDepth) - 8 - CEILING_MARGIN;
    }

    @Override
    public Range range(ChunkPos column, RandomState randomState) {
        Boolean vanilla = this.vanilla;
        if (vanilla == null) {
            vanilla = this.verify();
        }
        if (!vanilla) {
            return new Range(this.noise.minY(), this.noise.minY() + this.noise.height() - 1);
        }
        // The synchronized map only when the random state changes (a lock per lookup otherwise).
        Map.Entry<RandomState, Map<Long, Range>> last = this.lastWindows;
        Map<Long, Range> windows;
        if (last != null && last.getKey() == randomState) {
            windows = last.getValue();
        } else {
            windows = this.cache.computeIfAbsent(randomState, state -> new ConcurrentHashMap<>());
            this.lastWindows = Map.entry(randomState, windows);
        }
        Range cached = windows.get(column.toLong());
        if (cached != null) {
            return cached;
        }
        Range range = this.compute(column, randomState);
        if (windows.size() > CAPACITY) {
            windows.clear();
        }
        windows.put(column.toLong(), range);
        return range;
    }

    private synchronized boolean verify() {
        if (this.vanilla == null) {
            boolean matches = matchesVanilla(this.key, this.settings);
            if (!matches) {
                MaxYMod.LOGGER.info("MaxY: noise settings {} were changed in place by a mod; no column window for them",
                        this.key.location());
            }
            this.vanilla = matches;
        }
        return this.vanilla;
    }

    /**
     * Whether {@code live} equals vanilla's built-in settings for {@code key}, compared as JSON
     * with every holder inlined (plain {@code JsonOps}: holder codecs encode the value, not the id),
     * so a changed density function behind a vanilla id counts too. Settings that fail to encode,
     * or a runtime without vanilla's registry bootstrap, count as changed.
     */
    public static boolean matchesVanilla(ResourceKey<NoiseGeneratorSettings> key, NoiseGeneratorSettings live) {
        try {
            NoiseGeneratorSettings builtIn = net.minecraft.data.registries.VanillaRegistries.createLookup()
                    .lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(key).value();
            var liveJson = NoiseGeneratorSettings.DIRECT_CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, live).result();
            var builtInJson = NoiseGeneratorSettings.DIRECT_CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, builtIn).result();
            return liveJson.isPresent() && liveJson.equals(builtInJson);
        } catch (RuntimeException | LinkageError exception) {
            MaxYMod.LOGGER.warn("MaxY: cannot compare noise settings {} with vanilla's: {}", key.location(), exception.toString());
            return false;
        }
    }

    private Range compute(ChunkPos column, RandomState randomState) {
        ThreadInitialCache tls = this.initialCache.get();
        if (tls.randomState != randomState) {
            tls.initialDensity = cachePerColumn(randomState.router().initialDensityWithoutJaggedness());
            tls.randomState = randomState;
        }
        DensityFunction initialDensity = tls.initialDensity;
        ColumnClimate2DCache.MutableContext ctx = tls.ctx;
        int top = this.noise.minY() + this.noise.height();
        int lowest = Integer.MAX_VALUE;
        // The column's own quart columns (aquifers) and the four chunk corners (surface rules).
        for (int dx = 0; dx <= 16; dx += 4) {
            for (int dz = 0; dz <= 16; dz += 4) {
                if ((dx == 16 || dz == 16) && (dx % 16 != 0 || dz % 16 != 0)) {
                    continue;
                }
                lowest = Math.min(lowest, this.preliminarySurface(
                        initialDensity, ctx, column.getMinBlockX() + dx, column.getMinBlockZ() + dz, top));
            }
        }
        if (lowest == Integer.MAX_VALUE) {
            return new Range(this.noise.minY(), this.airFrom - 1);
        }
        // getSurfaceDepth = (int) (noise * 2.75 + 3 + random * 0.25), noise >= -maxValue.
        int minSurfaceDepth = this.minSurfaceDepth(randomState);
        return new Range(lowest + surfaceLowerMargin(minSurfaceDepth), this.airFrom - 1);
    }

    /**
     * {@code function} for walking block columns point by point: a raw router recomputes its cache_2d / flat_cache parts
     * (every 2D spline) at each Y; NoiseChunk caches them per column, and so does this. Memoizes the DAG by input node
     * identity so shared 2D subgraphs share one cache instance and {@code mapAll} visits each node once. Not thread safe.
     */
    public static DensityFunction cachePerColumn(DensityFunction function) {
        java.util.IdentityHashMap<DensityFunction, LastColumnCache> byWrapped = new java.util.IdentityHashMap<>(32);
        return function.mapAll(new NoiseRouterDagMemo.MemoVisitor(part -> {
            if (part instanceof DensityFunctions.MarkerOrMarked marker && is2DCache(marker)) {
                return byWrapped.computeIfAbsent(marker.wrapped(), LastColumnCache::new);
            }
            return part;
        }));
    }

    /**
     * Shared multi-column 2D cache bank for walking a batch of columns across multiple passes (such as
     * {@link FarColumnSampler}'s {@code heights()} followed by {@code column()}): wraps one or more density functions
     * from the same {@link RandomState} with a shared DAG memo so every unique 2D marker is evaluated at most once per
     * {@code (x, z)} across all wrapped functions and passes. Not thread safe.
     */
    static final class Column2DBank {
        private final NoiseRouterDagMemo.MemoVisitor memo;
        private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<ColumnEntry> entries =
                new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>(1536);
        private int slotCount;
        private int currentX = Integer.MIN_VALUE;
        private int currentZ = Integer.MIN_VALUE;
        @Nullable
        private ColumnEntry currentEntry;

        private static final class ColumnEntry {
            double[] values;
            long validMask0;
            @Nullable
            long[] validExtra;

            ColumnEntry(int slots) {
                this.values = new double[slots];
                if (slots > 64) {
                    this.validExtra = new long[(slots + 63) >>> 6];
                }
            }

            void ensureCapacity(int slots) {
                if (this.values.length < slots) {
                    this.values = java.util.Arrays.copyOf(this.values, slots);
                }
                if (slots > 64) {
                    int words = (slots + 63) >>> 6;
                    if (this.validExtra == null) {
                        this.validExtra = new long[words];
                        this.validExtra[0] = this.validMask0;
                    } else if (this.validExtra.length < words) {
                        this.validExtra = java.util.Arrays.copyOf(this.validExtra, words);
                    }
                }
            }

            boolean isValid(int slot) {
                if (slot < 64) {
                    return (this.validMask0 & (1L << slot)) != 0L;
                }
                int word = slot >>> 6;
                return this.validExtra != null && word < this.validExtra.length
                        && (this.validExtra[word] & (1L << (slot & 63))) != 0L;
            }

            double get(int slot) {
                return this.values[slot];
            }

            void set(int slot, double value) {
                if (slot >= this.values.length) {
                    this.ensureCapacity(slot + 1);
                }
                this.values[slot] = value;
                if (slot < 64) {
                    this.validMask0 |= (1L << slot);
                } else {
                    int word = slot >>> 6;
                    if (this.validExtra == null || word >= this.validExtra.length) {
                        this.ensureCapacity(slot + 1);
                    }
                    this.validExtra[word] |= (1L << (slot & 63));
                }
            }
        }

        private final java.util.IdentityHashMap<DensityFunction, BankedColumnCache> byWrapped =
                new java.util.IdentityHashMap<>(32);
        private final java.util.IdentityHashMap<DensityFunction, Point3DCache> byWrappedOnce =
                new java.util.IdentityHashMap<>(32);

        Column2DBank() {
            this.memo = new NoiseRouterDagMemo.MemoVisitor(part -> {
                if (part instanceof DensityFunctions.MarkerOrMarked marker) {
                    String type = String.valueOf((Object) marker.type());
                    if (type.equals("Cache2D") || type.equals("FlatCache")) {
                        return this.byWrapped.computeIfAbsent(
                                marker.wrapped(), w -> new BankedColumnCache(this, this.slotCount++, w));
                    }
                    if (type.equals("CacheOnce") || type.equals("CacheAllInCell")) {
                        return this.byWrappedOnce.computeIfAbsent(marker.wrapped(), Point3DCache::new);
                    }
                    if (type.equals("Interpolated")) {
                        return marker.wrapped();
                    }
                }
                return part;
            });
        }

        DensityFunction wrap(DensityFunction function) {
            return function.mapAll(this.memo);
        }

        void selectColumn(int x, int z) {
            if (x == this.currentX && z == this.currentZ && this.currentEntry != null) {
                return;
            }
            this.currentX = x;
            this.currentZ = z;
            long key = (((long) x) << 32) | (z & 0xFFFFFFFFL);
            ColumnEntry entry = this.entries.get(key);
            if (entry == null) {
                entry = new ColumnEntry(Math.max(16, this.slotCount));
                this.entries.put(key, entry);
            }
            this.currentEntry = entry;
        }
    }

    private static final class BankedColumnCache implements DensityFunction {
        private final Column2DBank bank;
        private final int slot;
        private final DensityFunction wrapped;
        private int fallbackX = Integer.MIN_VALUE;
        private int fallbackZ = Integer.MIN_VALUE;
        private double fallbackValue;

        private BankedColumnCache(Column2DBank bank, int slot, DensityFunction wrapped) {
            this.bank = bank;
            this.slot = slot;
            this.wrapped = wrapped;
        }

        @Override
        public double compute(FunctionContext context) {
            int x = context.blockX();
            int z = context.blockZ();
            Column2DBank.ColumnEntry entry = this.bank.currentEntry;
            if (entry != null && x == this.bank.currentX && z == this.bank.currentZ) {
                if (entry.isValid(this.slot)) {
                    return entry.get(this.slot);
                }
                double value = this.wrapped.compute(context);
                entry.set(this.slot, value);
                return value;
            }
            if (x != this.fallbackX || z != this.fallbackZ) {
                this.fallbackValue = this.wrapped.compute(context);
                this.fallbackX = x;
                this.fallbackZ = z;
            }
            return this.fallbackValue;
        }

        @Override
        public void fillArray(double[] array, ContextProvider provider) {
            provider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(this);
        }

        @Override
        public double minValue() {
            return this.wrapped.minValue();
        }

        @Override
        public double maxValue() {
            return this.wrapped.maxValue();
        }

        @Override
        public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return this.wrapped.codec();
        }
    }

    /** Caches a 3D {@code CacheOnce}/{@code CacheAllInCell} node for the last point (x, y, z) it was asked about. */
    static final class Point3DCache implements DensityFunction {
        private final DensityFunction wrapped;
        private int lastX = Integer.MIN_VALUE;
        private int lastY = Integer.MIN_VALUE;
        private int lastZ = Integer.MIN_VALUE;
        private double lastValue;

        Point3DCache(DensityFunction wrapped) {
            this.wrapped = wrapped;
        }

        DensityFunction wrapped() {
            return this.wrapped;
        }

        @Override
        public double compute(FunctionContext context) {
            int x = context.blockX();
            int y = context.blockY();
            int z = context.blockZ();
            if (x != this.lastX || y != this.lastY || z != this.lastZ) {
                this.lastValue = this.wrapped.compute(context);
                this.lastX = x;
                this.lastY = y;
                this.lastZ = z;
            }
            return this.lastValue;
        }

        @Override
        public void fillArray(double[] array, ContextProvider provider) {
            provider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(this);
        }

        @Override
        public double minValue() {
            return this.wrapped.minValue();
        }

        @Override
        public double maxValue() {
            return this.wrapped.maxValue();
        }

        @Override
        public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return this.wrapped.codec();
        }
    }

    private static boolean is2DCache(DensityFunctions.MarkerOrMarked marker) {
        String type = String.valueOf((Object) marker.type());
        return type.equals("Cache2D") || type.equals("FlatCache");
    }

    /** Caches a 2D function's value for the last block column (x, z) it was asked about. */
    private static final class LastColumnCache implements DensityFunction {
        private final DensityFunction wrapped;
        private int lastX = Integer.MIN_VALUE;
        private int lastZ = Integer.MIN_VALUE;
        private double last;

        private LastColumnCache(DensityFunction wrapped) {
            this.wrapped = wrapped;
        }

        @Override
        public double compute(FunctionContext context) {
            if (context.blockX() != this.lastX || context.blockZ() != this.lastZ) {
                this.last = this.wrapped.compute(context);
                this.lastX = context.blockX();
                this.lastZ = context.blockZ();
            }
            return this.last;
        }

        @Override
        public void fillArray(double[] array, ContextProvider provider) {
            provider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(this);
        }

        @Override
        public double minValue() {
            return this.wrapped.minValue();
        }

        @Override
        public double maxValue() {
            return this.wrapped.maxValue();
        }

        @Override
        public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return this.wrapped.codec();
        }
    }

    /** {@code NoiseChunk.computePreliminarySurfaceLevel} over the full noise range. */
    private int preliminarySurface(
            DensityFunction initialDensity,
            ColumnClimate2DCache.MutableContext ctx,
            int x,
            int z,
            int top) {
        int cellHeight = this.noise.getCellHeight();
        int startY = top;
        if (this.airFrom < top) {
            // Vanilla's slideOverworld forces density <= -0.078125 (< 0.390625) at and above airFrom.
            int skip = (top - this.airFrom) / cellHeight;
            startY = top - skip * cellHeight;
        }
        for (int y = startY; y >= this.noise.minY(); y -= cellHeight) {
            ctx.set(x, y, z);
            if (initialDensity.compute(ctx) > PRELIMINARY_SURFACE_DENSITY) {
                return y;
            }
        }
        return Integer.MAX_VALUE;
    }
}
