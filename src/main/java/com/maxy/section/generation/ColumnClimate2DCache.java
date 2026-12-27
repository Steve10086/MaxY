package com.maxy.section.generation;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

import javax.annotation.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.CubicSpline;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

/**
 * Per-column 2D climate cache for {@link MultiNoiseBiomeSource} biome filling.
 *
 * <p>In vanilla overworld-family dimensions, the 5 climate coordinates ({@code temperature},
 * {@code humidity}, {@code continentalness}, {@code erosion}, {@code weirdness}) depend solely on
 * {@code (x, z)}, and {@code depth} is {@code yGradient(y) + offset(x, z)} where {@code offset}
 * is also purely 2D. Without this cache, filling 10 sections of one column evaluates those 5
 * multi-octave noises and splines 40 times per quart column instead of once.</p>
 *
 * <p>Before enabling for any {@link Climate.Sampler}, the AST of each coordinate is verified once
 * to be provably Y-independent; any Y-dependent or unknown modded {@link DensityFunction} falls
 * back to vanilla {@code fillBiomesFromNoise} unchanged.</p>
 */
final class ColumnClimate2DCache {
    static final long CACHE_KEY = Long.MIN_VALUE + 12L;

    private static final Map<Climate.Sampler, SamplerPlan> PLANS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private record SamplerPlan(
            boolean supported,
            @Nullable DensityFunction depthYPart,
            @Nullable DensityFunction depth2DPart) {
        static final SamplerPlan UNSUPPORTED = new SamplerPlan(false, null, null);
    }

    /** Immutable quantized 2D climate values for one (localQX, localQZ) quart column. */
    private record Column2D(long t, long h, long c, long e, long w, double depthOffset) {
    }

    private final SamplerPlan plan;
    private final int baseQuartX;
    private final int baseQuartZ;
    private final AtomicReferenceArray<Column2D> columns = new AtomicReferenceArray<>(16);

    private ColumnClimate2DCache(SamplerPlan plan, int chunkX, int chunkZ) {
        this.plan = plan;
        this.baseQuartX = chunkX * 4;
        this.baseQuartZ = chunkZ * 4;
    }

    static boolean supports(Climate.Sampler sampler) {
        return planFor(sampler).supported();
    }

    @Nullable
    static ColumnClimate2DCache of(
            ColumnGenerationContext column, int chunkX, int chunkZ, Climate.Sampler sampler) {
        SamplerPlan plan = planFor(sampler);
        if (!plan.supported()) {
            return null;
        }
        return column.computeIfAbsent(CACHE_KEY, () -> new ColumnClimate2DCache(plan, chunkX, chunkZ));
    }

    /**
     * Evaluates the biome at {@code (qx, qy, qz)} inside this chunk column using cached 2D climate
     * coordinates and a reusable point context. Bit-for-bit identical to
     * {@link MultiNoiseBiomeSource#getNoiseBiome(int, int, int, Climate.Sampler)}.
     */
    Holder<Biome> getNoiseBiome(
            MultiNoiseBiomeSource source,
            int qx,
            int qy,
            int qz,
            Climate.Sampler sampler,
            MutableContext ctx) {
        int lx = qx - this.baseQuartX;
        int lz = qz - this.baseQuartZ;
        if ((lx | lz) < 0 || lx >= 4 || lz >= 4) {
            return source.getNoiseBiome(qx, qy, qz, sampler);
        }
        int blockX = QuartPos.toBlock(qx);
        int blockY = QuartPos.toBlock(qy);
        int blockZ = QuartPos.toBlock(qz);
        int slot = (lz << 2) | lx;
        Column2D col = this.columns.get(slot);
        if (col == null) {
            ctx.set(blockX, 0, blockZ);
            long t = Climate.quantizeCoord((float) sampler.temperature().compute(ctx));
            long h = Climate.quantizeCoord((float) sampler.humidity().compute(ctx));
            long c = Climate.quantizeCoord((float) sampler.continentalness().compute(ctx));
            long e = Climate.quantizeCoord((float) sampler.erosion().compute(ctx));
            long w = Climate.quantizeCoord((float) sampler.weirdness().compute(ctx));
            double depthOffset = this.plan.depth2DPart() != null ? this.plan.depth2DPart().compute(ctx) : 0.0D;
            col = new Column2D(t, h, c, e, w, depthOffset);
            this.columns.set(slot, col);
        }
        ctx.set(blockX, blockY, blockZ);
        double depthVal = this.plan.depthYPart() != null
                ? this.plan.depthYPart().compute(ctx) + col.depthOffset()
                : sampler.depth().compute(ctx);
        long d = Climate.quantizeCoord((float) depthVal);
        return source.getNoiseBiome(new Climate.TargetPoint(col.t(), col.h(), col.c(), col.e(), d, col.w()));
    }

    static final class MutableContext implements DensityFunction.FunctionContext {
        private int x;
        private int y;
        private int z;

        void set(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public int blockX() {
            return this.x;
        }

        @Override
        public int blockY() {
            return this.y;
        }

        @Override
        public int blockZ() {
            return this.z;
        }
    }

    private static SamplerPlan planFor(Climate.Sampler sampler) {
        SamplerPlan cached = PLANS.get(sampler);
        if (cached != null) {
            return cached;
        }
        SamplerPlan computed = analyze(sampler);
        PLANS.put(sampler, computed);
        return computed;
    }

    private static SamplerPlan analyze(Climate.Sampler sampler) {
        try {
            IdentityHashMap<Object, Boolean> memo = new IdentityHashMap<>();
            if (!isPure2D(sampler.temperature(), memo)
                    || !isPure2D(sampler.humidity(), memo)
                    || !isPure2D(sampler.continentalness(), memo)
                    || !isPure2D(sampler.erosion(), memo)
                    || !isPure2D(sampler.weirdness(), memo)) {
                return SamplerPlan.UNSUPPORTED;
            }
            DensityFunction[] split = trySplitAddDepth(sampler.depth(), memo);
            if (split != null) {
                return new SamplerPlan(true, split[0], split[1]);
            }
            return new SamplerPlan(true, null, null);
        } catch (Throwable ignored) {
            return SamplerPlan.UNSUPPORTED;
        }
    }

    @Nullable
    private static DensityFunction[] trySplitAddDepth(DensityFunction depth, IdentityHashMap<Object, Boolean> memo)
            throws Exception {
        DensityFunction unwrapped = unwrapPureWrapper(depth);
        String name = unwrapped.getClass().getName();
        if (name.equals("net.minecraft.world.level.levelgen.DensityFunctions$Ap2")) {
            Object type = invokeNoArg(unwrapped, "type");
            if (!"ADD".equals(String.valueOf(type))) {
                return null;
            }
            DensityFunction a = (DensityFunction) invokeNoArg(unwrapped, "argument1");
            DensityFunction b = (DensityFunction) invokeNoArg(unwrapped, "argument2");
            boolean a2d = isPure2D(a, memo);
            boolean b2d = isPure2D(b, memo);
            if (a2d && !b2d) {
                return new DensityFunction[] {b, a};
            }
            if (b2d && !a2d) {
                return new DensityFunction[] {a, b};
            }
        }
        return null;
    }

    private static DensityFunction unwrapPureWrapper(DensityFunction df) throws Exception {
        DensityFunction cur = df;
        for (int i = 0; i < 16; i++) {
            String name = cur.getClass().getName();
            if (cur instanceof DensityFunctions.HolderHolder holder) {
                cur = holder.function().value();
            } else if (cur instanceof DensityFunctions.MarkerOrMarked marker) {
                cur = marker.wrapped();
            } else if (name.equals("net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder")) {
                @SuppressWarnings("unchecked")
                Holder<DensityFunction> h = (Holder<DensityFunction>) invokeNoArg(cur, "function");
                cur = h.value();
            } else {
                break;
            }
        }
        return cur;
    }

    private static boolean isPure2D(DensityFunction df, IdentityHashMap<Object, Boolean> memo) throws Exception {
        Boolean existing = memo.get(df);
        if (existing != null) {
            return existing;
        }
        // Guard against any cyclic structure conservatively.
        memo.put(df, Boolean.FALSE);
        boolean result = computePure2D(df, memo);
        memo.put(df, result);
        return result;
    }

    private static boolean computePure2D(DensityFunction df, IdentityHashMap<Object, Boolean> memo) throws Exception {
        if (df instanceof DensityFunctions.HolderHolder holder) {
            return isPure2D(holder.function().value(), memo);
        }
        if (df instanceof DensityFunctions.MarkerOrMarked marker) {
            return isPure2D(marker.wrapped(), memo);
        }
        String name = df.getClass().getName();
        return switch (name) {
            case "net.minecraft.world.level.levelgen.DensityFunctions$Constant",
                    "net.minecraft.world.level.levelgen.DensityFunctions$ShiftA",
                    "net.minecraft.world.level.levelgen.DensityFunctions$ShiftB",
                    "net.minecraft.world.level.levelgen.DensityFunctions$BlendAlpha",
                    "net.minecraft.world.level.levelgen.DensityFunctions$BlendOffset" -> true;
            case "net.minecraft.world.level.levelgen.DensityFunctions$Noise" ->
                    ((Number) invokeNoArg(df, "yScale")).doubleValue() == 0.0D;
            case "net.minecraft.world.level.levelgen.DensityFunctions$ShiftedNoise" ->
                    ((Number) invokeNoArg(df, "yScale")).doubleValue() == 0.0D
                            && isPure2D((DensityFunction) invokeNoArg(df, "shiftX"), memo)
                            && isPure2D((DensityFunction) invokeNoArg(df, "shiftY"), memo)
                            && isPure2D((DensityFunction) invokeNoArg(df, "shiftZ"), memo);
            case "net.minecraft.world.level.levelgen.DensityFunctions$Mapped",
                    "net.minecraft.world.level.levelgen.DensityFunctions$Clamp",
                    "net.minecraft.world.level.levelgen.DensityFunctions$MulOrAdd",
                    "net.minecraft.world.level.levelgen.DensityFunctions$WeirdScaledSampler",
                    "net.minecraft.world.level.levelgen.DensityFunctions$BlendDensity" ->
                    isPure2D((DensityFunction) invokeNoArg(df, "input"), memo);
            case "net.minecraft.world.level.levelgen.DensityFunctions$Ap2" ->
                    isPure2D((DensityFunction) invokeNoArg(df, "argument1"), memo)
                            && isPure2D((DensityFunction) invokeNoArg(df, "argument2"), memo);
            case "net.minecraft.world.level.levelgen.DensityFunctions$RangeChoice" ->
                    isPure2D((DensityFunction) invokeNoArg(df, "input"), memo)
                            && isPure2D((DensityFunction) invokeNoArg(df, "whenInRange"), memo)
                            && isPure2D((DensityFunction) invokeNoArg(df, "whenOutOfRange"), memo);
            case "net.minecraft.world.level.levelgen.DensityFunctions$Spline" ->
                    isSplinePure2D((CubicSpline<?, ?>) invokeNoArg(df, "spline"), memo);
            default -> false;
        };
    }

    private static boolean isSplinePure2D(CubicSpline<?, ?> spline, IdentityHashMap<Object, Boolean> memo)
            throws Exception {
        Boolean existing = memo.get(spline);
        if (existing != null) {
            return existing;
        }
        memo.put(spline, Boolean.FALSE);
        boolean result;
        if (spline instanceof CubicSpline.Constant<?, ?>) {
            result = true;
        } else if (spline instanceof CubicSpline.Multipoint<?, ?> mp) {
            Object coord = mp.coordinate();
            boolean coordOk = false;
            if (coord instanceof DensityFunctions.Spline.Coordinate splineCoord) {
                coordOk = isPure2D(splineCoord.function().value(), memo);
            }
            if (!coordOk) {
                result = false;
            } else {
                result = true;
                List<?> values = mp.values();
                for (int i = 0; i < values.size(); i++) {
                    if (!isSplinePure2D((CubicSpline<?, ?>) values.get(i), memo)) {
                        result = false;
                        break;
                    }
                }
            }
        } else {
            result = false;
        }
        memo.put(spline, result);
        return result;
    }

    private static Object invokeNoArg(Object target, String methodName) throws Exception {
        Method m = target.getClass().getDeclaredMethod(methodName);
        m.setAccessible(true);
        return m.invoke(target);
    }
}
