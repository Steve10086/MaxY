package com.maxy.section.generation;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.MaxYApi;
import com.maxy.section.FarColumns;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * A distant view's block columns of a noise level, sampled from the density function one block column at a time: the
 * heights are looked for within the column's {@code ColumnNoiseWindow}, the caller makes the default surface range of
 * them, the generator's {@code FarSections} adjusts the sections, and every declared surface section is sampled. No
 * chunk is made or loaded.
 *
 * <p>One instance per request, made on any thread and used by that thread only.</p>
 */
public final class FarColumnSampler {
    /** The tallest level an unmodified Distant Horizons can hold: it stores heights in 12 bits. */
    public static final int MAX_HEIGHT = 4096;

    private static final int BIOME_CACHE_SIZE = 1024;
    private static final int BIOME_CACHE_MASK = BIOME_CACHE_SIZE - 1;
    private static final int CLIMATE_2D_CACHE_SIZE = 512;
    private static final int CLIMATE_2D_CACHE_MASK = CLIMATE_2D_CACHE_SIZE - 1;
    private static final int PRELIM_CACHE_SIZE = 128;
    private static final int PRELIM_CACHE_MASK = PRELIM_CACHE_SIZE - 1;

    /**
     * Per-{@link RandomState} cache mapping each biome to its representative surface block, resolved once via
     * {@link SurfaceRuleProbe} in O(1) without generating chunks. Uses {@link WeakHashMap} so entries
     * are collected when a world/server unloads.
     */
    private static final Map<RandomState, ConcurrentHashMap<Holder<Biome>, BlockState>> SURFACE_BLOCK_CACHES =
            new WeakHashMap<>();

    /** A sampled column, and the surface sections it was declared with. */
    public record Column(int[] surface, List<FarColumns.Segment> segments) {
    }

    private final ServerLevel level;
    private final NoiseBasedChunkGenerator generator;
    private final RandomState randomState;
    private final VanillaColumnWindows.Column2DBank bank;
    private final DensityFunction density;
    private final FarDensitySign.Predicate densityPositive;
    @Nullable
    private final DensityFunction initialDensity;
    private final int[] prelimQx = new int[PRELIM_CACHE_SIZE];
    private final int[] prelimQz = new int[PRELIM_CACHE_SIZE];
    private final int[] prelimVal = new int[PRELIM_CACHE_SIZE];
    private final boolean[] prelimValid = new boolean[PRELIM_CACHE_SIZE];
    private final Aquifer.FluidPicker fluids;
    private final NoiseSettings noise;
    private final NoiseGeneratorSettings settings;
    private final BlockState ground;
    private final ConcurrentHashMap<Holder<Biome>, BlockState> surfaceBlockCache;
    @Nullable
    private final ColumnNoiseWindow window;
    @Nullable
    private final VanillaColumnWindows vanillaWindow;
    private final int vanillaSurfaceLowerMargin;
    private final ColumnClimate2DCache.MutableContext pointCtx = new ColumnClimate2DCache.MutableContext();

    // Per-node biome & 2D climate caches (reused across all 4,096 columns & segments of a DH LOD node).
    private final BiomeSource biomeSource;
    private final Climate.Sampler climateSampler;
    @Nullable
    private final MultiNoiseBiomeSource multiNoiseBiomes;
    @Nullable
    private final DensityFunction climateTemp;
    @Nullable
    private final DensityFunction climateHumid;
    @Nullable
    private final DensityFunction climateCont;
    @Nullable
    private final DensityFunction climateEros;
    @Nullable
    private final DensityFunction climateWeird;
    @Nullable
    private final DensityFunction climateDepthY;
    @Nullable
    private final DensityFunction climateDepth2D;

    private final int[] biomeQx = new int[BIOME_CACHE_SIZE];
    private final int[] biomeQy = new int[BIOME_CACHE_SIZE];
    private final int[] biomeQz = new int[BIOME_CACHE_SIZE];
    @SuppressWarnings("unchecked")
    private final Holder<Biome>[] biomeVal = new Holder[BIOME_CACHE_SIZE];

    private final int[] climateQx = new int[CLIMATE_2D_CACHE_SIZE];
    private final int[] climateQz = new int[CLIMATE_2D_CACHE_SIZE];
    private final boolean[] climateValid = new boolean[CLIMATE_2D_CACHE_SIZE];
    private final long[] climateT = new long[CLIMATE_2D_CACHE_SIZE];
    private final long[] climateH = new long[CLIMATE_2D_CACHE_SIZE];
    private final long[] climateC = new long[CLIMATE_2D_CACHE_SIZE];
    private final long[] climateE = new long[CLIMATE_2D_CACHE_SIZE];
    private final long[] climateW = new long[CLIMATE_2D_CACHE_SIZE];
    private final double[] climateDepthOff = new double[CLIMATE_2D_CACHE_SIZE];

    private FarColumnSampler(ServerLevel level, NoiseBasedChunkGenerator generator) {
        this.level = level;
        this.generator = generator;
        this.randomState = level.getChunkSource().randomState();
        this.bank = new VanillaColumnWindows.Column2DBank();
        this.density = this.bank.wrap(this.randomState.router().finalDensity());
        this.densityPositive = FarDensitySign.compile(this.density);
        NoiseGeneratorSettings settings = generator.generatorSettings().value();
        this.settings = settings;
        this.fluids = ColumnHeightmapSampler.fluidPicker(settings);
        this.noise = settings.noiseSettings();
        this.ground = settings.defaultBlock();
        this.surfaceBlockCache = surfaceBlockCacheFor(this.randomState);
        this.window = MaxYApi.columnNoiseWindow(generator);
        if (this.window instanceof VanillaColumnWindows vcw && vcw.isVanillaVerified()) {
            this.vanillaWindow = vcw;
            this.initialDensity = this.bank.wrap(this.randomState.router().initialDensityWithoutJaggedness());
            this.vanillaSurfaceLowerMargin = VanillaColumnWindows.surfaceLowerMargin(vcw.minSurfaceDepth(this.randomState));
        } else {
            this.vanillaWindow = null;
            this.initialDensity = null;
            this.vanillaSurfaceLowerMargin = 0;
        }

        this.biomeSource = generator.getBiomeSource();
        this.climateSampler = this.randomState.sampler();
        ColumnClimate2DCache.SamplerPlan plan = this.biomeSource instanceof MultiNoiseBiomeSource
                ? ColumnClimate2DCache.planFor(this.climateSampler)
                : ColumnClimate2DCache.SamplerPlan.UNSUPPORTED;
        if (plan.supported() && this.biomeSource instanceof MultiNoiseBiomeSource multi) {
            this.multiNoiseBiomes = multi;
            // Wrap climate 2D coordinates through the same DAG bank so shared continents/erosion/weirdness/offset
            // already computed for terrain heights/columns are reused directly with zero recalculation.
            this.climateTemp = this.bank.wrap(this.climateSampler.temperature());
            this.climateHumid = this.bank.wrap(this.climateSampler.humidity());
            this.climateCont = this.bank.wrap(this.climateSampler.continentalness());
            this.climateEros = this.bank.wrap(this.climateSampler.erosion());
            this.climateWeird = this.bank.wrap(this.climateSampler.weirdness());
            this.climateDepthY = plan.depthYPart();
            this.climateDepth2D = plan.depth2DPart() != null ? this.bank.wrap(plan.depth2DPart()) : null;
        } else {
            this.multiNoiseBiomes = null;
            this.climateTemp = null;
            this.climateHumid = null;
            this.climateCont = null;
            this.climateEros = null;
            this.climateWeird = null;
            this.climateDepthY = null;
            this.climateDepth2D = null;
        }
    }

    /**
     * Null when the level is not one MaxY manages with a noise generator, or is too tall for the installed Distant
     * Horizons ({@code paged}: it cuts tall levels into vertical pages).
     */
    @Nullable
    public static FarColumnSampler of(ServerLevel level, boolean paged) {
        return SectionWorldgenEntry.isManaged(level)
                && (paged || level.getHeight() <= MAX_HEIGHT)
                && level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator noise
                ? new FarColumnSampler(level, noise) : null;
    }

    /** The fluid at a block that is {@link FarColumns.Kind#FLUID}. */
    public BlockState fluid(int x, int y, int z) {
        return this.fluids.computeFluid(x, y, z).at(y);
    }

    /** What the ground is made of below its surface blocks. */
    public BlockState ground() {
        return this.ground;
    }

    /**
     * Resolves a representative surface {@link BlockState} for {@code biome} directly from the generator's
     * {@link SurfaceRules.RuleSource} in O(1) without constructing or generating any chunks, and caches the result
     * unconditionally per biome and {@link RandomState}.
     *
     * <p>This avoids Distant Horizons' {@code DhRoughSurfaceGenerator.getSurfaceBlockState} fallback, which
     * synchronously generates 4x4 full-height chunks on cache misses and never caches cave/small biomes that do
     * not dominate the top surface of those 16 chunks.</p>
     */
    public BlockState surfaceBlock(Holder<Biome> biome, int x, int surfaceY, int z) {
        BlockState cached = this.surfaceBlockCache.get(biome);
        if (cached != null) {
            return cached;
        }
        return this.surfaceBlockCache.computeIfAbsent(biome, b -> SurfaceRuleProbe.resolveSurfaceBlock(
                this.level, this.generator, this.randomState, this.settings, this.ground, b, x, surfaceY, z));
    }

    private static ConcurrentHashMap<Holder<Biome>, BlockState> surfaceBlockCacheFor(RandomState randomState) {
        synchronized (SURFACE_BLOCK_CACHES) {
            return SURFACE_BLOCK_CACHES.computeIfAbsent(randomState, ignored -> new ConcurrentHashMap<>());
        }
    }

    /**
     * The level's noise biome at quart {@code (quartX, quartY, quartZ)}, bit-for-bit identical to
     * {@link SectionWorldgenEntry#noiseBiome(ServerLevel, int, int, int)}, cached per sampler across columns and
     * vertical segments of the same LOD node.
     */
    public Holder<Biome> noiseBiome(int quartX, int quartY, int quartZ) {
        int slot = ((quartX * 73856093) ^ (quartY * 19349663) ^ (quartZ * 83492791)) & BIOME_CACHE_MASK;
        Holder<Biome> cached = this.biomeVal[slot];
        if (cached != null
                && this.biomeQx[slot] == quartX
                && this.biomeQy[slot] == quartY
                && this.biomeQz[slot] == quartZ) {
            return cached;
        }

        Holder<Biome> resolved;
        if (this.multiNoiseBiomes != null) {
            int cSlot = ((quartX * 73856093) ^ (quartZ * 83492791)) & CLIMATE_2D_CACHE_MASK;
            int blockX = QuartPos.toBlock(quartX);
            int blockY = QuartPos.toBlock(quartY);
            int blockZ = QuartPos.toBlock(quartZ);
            if (!this.climateValid[cSlot] || this.climateQx[cSlot] != quartX || this.climateQz[cSlot] != quartZ) {
                this.bank.selectColumn(blockX, blockZ);
                this.pointCtx.set(blockX, 0, blockZ);
                this.climateT[cSlot] = Climate.quantizeCoord((float) this.climateTemp.compute(this.pointCtx));
                this.climateH[cSlot] = Climate.quantizeCoord((float) this.climateHumid.compute(this.pointCtx));
                this.climateC[cSlot] = Climate.quantizeCoord((float) this.climateCont.compute(this.pointCtx));
                this.climateE[cSlot] = Climate.quantizeCoord((float) this.climateEros.compute(this.pointCtx));
                this.climateW[cSlot] = Climate.quantizeCoord((float) this.climateWeird.compute(this.pointCtx));
                this.climateDepthOff[cSlot] = this.climateDepth2D != null ? this.climateDepth2D.compute(this.pointCtx) : 0.0D;
                this.climateQx[cSlot] = quartX;
                this.climateQz[cSlot] = quartZ;
                this.climateValid[cSlot] = true;
            }
            this.pointCtx.set(blockX, blockY, blockZ);
            double depthVal = this.climateDepthY != null
                    ? this.climateDepthY.compute(this.pointCtx) + this.climateDepthOff[cSlot]
                    : this.climateSampler.depth().compute(this.pointCtx);
            long d = Climate.quantizeCoord((float) depthVal);
            resolved = this.multiNoiseBiomes.getNoiseBiome(new Climate.TargetPoint(
                    this.climateT[cSlot], this.climateH[cSlot], this.climateC[cSlot],
                    this.climateE[cSlot], d, this.climateW[cSlot]));
        } else {
            resolved = this.biomeSource.getNoiseBiome(quartX, quartY, quartZ, this.climateSampler);
        }

        this.biomeQx[slot] = quartX;
        this.biomeQy[slot] = quartY;
        this.biomeQz[slot] = quartZ;
        this.biomeVal[slot] = resolved;
        return resolved;
    }

    private FarColumns.Kind kind(int x, int y, int z) {
        // Outside the noise range the generator makes air.
        if (y < this.noise.minY() || y >= this.noise.minY() + this.noise.height()) {
            return FarColumns.Kind.AIR;
        }
        this.pointCtx.set(x, y, z);
        if (this.densityPositive.isAbove(this.pointCtx, 0.0D)) {
            return FarColumns.Kind.SOLID;
        }
        return this.fluid(x, y, z).isAir() ? FarColumns.Kind.AIR : FarColumns.Kind.FLUID;
    }

    /** {@code {floor, top}} of the block column at {@code (x, z)} (see {@link FarColumns#heights}). */
    public int[] heights(int x, int z) {
        int from = Math.max(this.level.getMinBuildHeight(), this.noise.minY());
        int to = Math.min(this.level.getMaxBuildHeight(), this.noise.minY() + this.noise.height());
        VanillaColumnWindows vcw = this.vanillaWindow;
        if (vcw != null) {
            ChunkPos chunkPos = new ChunkPos(x >> 4, z >> 4);
            ColumnNoiseWindow.Range cached = vcw.peekCached(chunkPos, this.randomState);
            if (cached != null) {
                from = Math.max(from, Math.min(to - 1, cached.minY()));
                to = Math.min(to, Math.max(from + 1, cached.maxY() + 1));
                this.bank.selectColumn(x, z);
                return FarColumns.heights(from, to, y -> this.kind(x, y, z));
            }
            // Fast 1-column upper bound on VanillaColumnWindows.range(chunkPos).minY():
            // (x & ~3, z & ~3) is always one of the chunk's 16 quart columns, so chunk lowest <= its preliminary surface,
            // guaranteeing exact window.minY() <= prelim + vanillaSurfaceLowerMargin. If both top & floor sit strictly
            // above that bound, we prove the exact result without evaluating the chunk's other 18 quart columns.
            int fastTo = Math.min(to, Math.max(from + 1, vcw.airFrom()));
            int qx = x & ~3;
            int qz = z & ~3;
            int pSlot = ((qx * 73856093) ^ (qz * 83492791)) & PRELIM_CACHE_MASK;
            int prelim;
            if (this.prelimValid[pSlot] && this.prelimQx[pSlot] == qx && this.prelimQz[pSlot] == qz) {
                prelim = this.prelimVal[pSlot];
            } else {
                this.bank.selectColumn(qx, qz);
                prelim = vcw.preliminarySurfaceColumn(this.initialDensity, this.pointCtx, qx, qz);
                this.prelimQx[pSlot] = qx;
                this.prelimQz[pSlot] = qz;
                this.prelimVal[pSlot] = prelim;
                this.prelimValid[pSlot] = true;
            }
            if (prelim != Integer.MAX_VALUE) {
                int upperBoundMinY = Math.max(from, Math.min(fastTo - 1, prelim + this.vanillaSurfaceLowerMargin));
                this.bank.selectColumn(x, z);
                int[] fast = FarColumns.heightsIfAbove(upperBoundMinY, fastTo, y -> this.kind(x, y, z));
                if (fast != null) {
                    return fast;
                }
            }
            ColumnNoiseWindow.Range range = vcw.range(chunkPos, this.randomState);
            from = Math.max(from, Math.min(to - 1, range.minY()));
            to = Math.min(to, Math.max(from + 1, range.maxY() + 1));
            this.bank.selectColumn(x, z);
            return FarColumns.heights(from, to, y -> this.kind(x, y, z));
        }

        ColumnNoiseWindow window = this.window;
        if (window != null) {
            // As the column's other values are read: above the window is air.
            ColumnNoiseWindow.Range range = window.range(new ChunkPos(x >> 4, z >> 4), this.randomState);
            from = Math.max(from, Math.min(to - 1, range.minY()));
            to = Math.min(to, Math.max(from + 1, range.maxY() + 1));
        }
        this.bank.selectColumn(x, z);
        return FarColumns.heights(from, to, y -> this.kind(x, y, z));
    }

    /**
     * The column at block {@code (x, z)}, covering the whole level.
     *
     * @param lowest the default surface range's bottom height
     * @param highest the default surface range's top height
     */
    public Column column(int x, int z, int lowest, int highest) {
        SectionRuntime.Declaration declared = SectionRuntime.declare(this.generator, this.randomState,
                new ChunkPos(x >> 4, z >> 4), lowest, highest, this.level.getMinSection(), this.level.getMaxSection());
        this.bank.selectColumn(x, z);
        return new Column(declared.surface(), FarColumns.segments(
                this.level.getMinBuildHeight(), this.level.getMaxBuildHeight(),
                declared.surface(), declared.air(), y -> this.kind(x, y, z)));
    }
}
