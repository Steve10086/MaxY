package com.maxy.section.generation;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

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
        DensityFunction initialDensity = cachePerColumn(randomState.router().initialDensityWithoutJaggedness());
        int top = this.noise.minY() + this.noise.height();
        int lowest = Integer.MAX_VALUE;
        // The column's own quart columns (aquifers) and the four chunk corners (surface rules).
        for (int dx = 0; dx <= 16; dx += 4) {
            for (int dz = 0; dz <= 16; dz += 4) {
                if ((dx == 16 || dz == 16) && (dx % 16 != 0 || dz % 16 != 0)) {
                    continue;
                }
                lowest = Math.min(lowest, this.preliminarySurface(
                        initialDensity, column.getMinBlockX() + dx, column.getMinBlockZ() + dz, top));
            }
        }
        if (lowest == Integer.MAX_VALUE) {
            return new Range(this.noise.minY(), this.airFrom - 1);
        }
        // getSurfaceDepth = (int) (noise * 2.75 + 3 + random * 0.25), noise >= -maxValue.
        int minSurfaceDepth = (int) (-randomState.getOrCreateNoise(Noises.SURFACE).maxValue() * 2.75 + 3.0);
        return new Range(lowest + Math.min(0, minSurfaceDepth) - 8 - CEILING_MARGIN, this.airFrom - 1);
    }

    /**
     * {@code function} for walking block columns point by point: a raw router recomputes its cache_2d / flat_cache parts
     * (every 2D spline) at each Y; NoiseChunk caches them per column, and so does this. Not thread safe.
     */
    public static DensityFunction cachePerColumn(DensityFunction function) {
        return function.mapAll(part ->
                part instanceof DensityFunctions.MarkerOrMarked marker && is2DCache(marker)
                        ? new LastColumnCache(marker.wrapped())
                        : part);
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
    private int preliminarySurface(DensityFunction initialDensity, int x, int z, int top) {
        for (int y = top; y >= this.noise.minY(); y -= this.noise.getCellHeight()) {
            if (initialDensity.compute(new DensityFunction.SinglePointContext(x, y, z)) > PRELIMINARY_SURFACE_DENSITY) {
                return y;
            }
        }
        return Integer.MAX_VALUE;
    }
}
