package com.maxy.section.generation;

import java.util.IdentityHashMap;

import javax.annotation.Nullable;

import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;

/**
 * Exact algebraic sign/threshold short-circuit evaluator for {@link FarColumnSampler}: determines
 * {@code df.compute(ctx) > 0.0} bit-for-bit identically to evaluating {@code df.compute(ctx) > 0.0}
 * while short-circuiting {@code min}/{@code max}/{@code range_choice}/{@code squeeze}/linear slides.
 *
 * <p>Uses zero-reflection Mixin interfaces ({@link com.maxy.mixin.DensityFunctionSignMixins}) to
 * inspect vanilla's package-private density records once per sampler.</p>
 */
public final class FarDensitySign {
    @FunctionalInterface
    public interface Predicate {
        boolean isAbove(DensityFunction.FunctionContext ctx, double threshold);
    }

    public interface Ap2Node {
        String maxy$op();
        DensityFunction maxy$arg1();
        DensityFunction maxy$arg2();
    }

    public interface MulOrAddNode {
        String maxy$op();
        DensityFunction maxy$input();
        double maxy$arg();
    }

    public interface MappedNode {
        String maxy$op();
        DensityFunction maxy$input();
    }

    public interface RangeChoiceNode {
        DensityFunction maxy$input();
        double maxy$minInc();
        double maxy$maxExc();
        DensityFunction maxy$whenIn();
        DensityFunction maxy$whenOut();
    }

    public interface BlendDensityNode {
        DensityFunction maxy$input();
    }

    private FarDensitySign() {
    }

    public static String readEnumField(Object instance, String fieldName) {
        try {
            java.lang.reflect.Field f = instance.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            return String.valueOf(f.get(instance));
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static Predicate compile(DensityFunction root) {
        return compileNode(root, 0, new IdentityHashMap<>());
    }

    private record BlendedAdd(
            DensityFunction base,
            DensityFunction blended,
            double minBlended,
            double maxBlended) {
    }

    @Nullable
    private static BlendedAdd tryExtractBlendedAdd(
            DensityFunction df, IdentityHashMap<DensityFunction, DensityFunction> baseCaches) {
        DensityFunction cur = df;
        for (int i = 0; i < 8; i++) {
            if (cur instanceof DensityFunctions.HolderHolder holder) {
                cur = holder.function().value();
            } else if (cur instanceof VanillaColumnWindows.Point3DCache p3) {
                cur = p3.wrapped();
            } else if (cur instanceof DensityFunctions.MarkerOrMarked marker
                    && "Interpolated".equals(String.valueOf((Object) marker.type()))) {
                cur = marker.wrapped();
            } else {
                break;
            }
        }
        if (cur instanceof Ap2Node ap2 && "ADD".equals(ap2.maxy$op())) {
            DensityFunction a = ap2.maxy$arg1();
            DensityFunction b = ap2.maxy$arg2();
            DensityFunction blendedA = unwrapToBlended(a);
            DensityFunction blendedB = unwrapToBlended(b);
            if (blendedA != null && blendedB == null) {
                double bound = tightBlendedBound(blendedA);
                if (Double.isFinite(bound)) {
                    DensityFunction cachedBase = baseCaches.computeIfAbsent(b, VanillaColumnWindows.Point3DCache::new);
                    return new BlendedAdd(cachedBase, a, -bound, bound);
                }
            } else if (blendedB != null && blendedA == null) {
                double bound = tightBlendedBound(blendedB);
                if (Double.isFinite(bound)) {
                    DensityFunction cachedBase = baseCaches.computeIfAbsent(a, VanillaColumnWindows.Point3DCache::new);
                    return new BlendedAdd(cachedBase, b, -bound, bound);
                }
            }
        }
        return null;
    }

    /**
     * Exact mathematical upper bound on {@code |BlendedNoise.compute(ctx)|}: Mojang's {@code BlendedNoise.maxValue()}
     * forgets to divide by {@code 512.0 * 128.0 = 65536.0}, returning millions. Because each 3D Perlin octave's
     * corner gradient has L1 norm 2 with {@code |x_contrib| <= 0.5}, {@code |z_contrib| <= 0.5}, and
     * {@code |y_contrib| <= 1.001} (even with y-smearing), every octave satisfies {@code |noise| <= 1.501}, and
     * {@code sum_{i=0..15} 2^i / (512 * 128) = 65535/65536 < 1}, proving {@code |compute(ctx)| <= 1.55} strictly.
     */
    private static double tightBlendedBound(DensityFunction blended) {
        double reported = Math.max(Math.abs(blended.minValue()), Math.abs(blended.maxValue()));
        if (!Double.isFinite(reported)) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.min(reported, 1.55D);
    }

    @Nullable
    private static DensityFunction unwrapToBlended(DensityFunction df) {
        DensityFunction cur = df;
        for (int i = 0; i < 6; i++) {
            if (cur instanceof BlendedNoise) {
                return cur;
            }
            if (cur instanceof DensityFunctions.HolderHolder holder) {
                cur = holder.function().value();
            } else if (cur instanceof VanillaColumnWindows.Point3DCache p3) {
                cur = p3.wrapped();
            } else if (cur instanceof DensityFunctions.MarkerOrMarked marker
                    && "Interpolated".equals(String.valueOf((Object) marker.type()))) {
                cur = marker.wrapped();
            } else {
                return null;
            }
        }
        return null;
    }

    private static Predicate compileNode(
            DensityFunction df, int depth, IdentityHashMap<DensityFunction, DensityFunction> baseCaches) {
        if (depth > 48) {
            return leaf(df);
        }
        BlendedAdd blendedAdd = tryExtractBlendedAdd(df, baseCaches);
        if (blendedAdd != null) {
            DensityFunction base = blendedAdd.base();
            DensityFunction blended = blendedAdd.blended();
            double minB = blendedAdd.minBlended();
            double maxB = blendedAdd.maxBlended();
            return (ctx, threshold) -> {
                double bVal = base.compute(ctx);
                if (bVal + maxB <= threshold) {
                    return false;
                }
                if (bVal + minB > threshold) {
                    return true;
                }
                return (bVal + blended.compute(ctx)) > threshold;
            };
        }
        if (df instanceof DensityFunctions.HolderHolder holder) {
            return compileNode(holder.function().value(), depth, baseCaches);
        }
        if (df instanceof DensityFunctions.MarkerOrMarked marker) {
            if ("Interpolated".equals(String.valueOf((Object) marker.type()))) {
                return compileNode(marker.wrapped(), depth + 1, baseCaches);
            }
            return leaf(df);
        }
        if (df instanceof BlendDensityNode blend) {
            return compileNode(blend.maxy$input(), depth + 1, baseCaches);
        }
        if (df instanceof MappedNode mapped) {
            if ("SQUEEZE".equals(mapped.maxy$op())) {
                Predicate inner = compileNode(mapped.maxy$input(), depth + 1, baseCaches);
                return (ctx, threshold) -> {
                    if (threshold == 0.0D) {
                        return inner.isAbove(ctx, 0.0D);
                    }
                    return df.compute(ctx) > threshold;
                };
            }
            return leaf(df);
        }
        if (df instanceof MulOrAddNode mulOrAdd) {
            String kind = mulOrAdd.maxy$op();
            double c = mulOrAdd.maxy$arg();
            Predicate inner = compileNode(mulOrAdd.maxy$input(), depth + 1, baseCaches);
            if ("MUL".equals(kind) && c > 0.0D) {
                return (ctx, threshold) -> {
                    if (threshold == 0.0D) {
                        return inner.isAbove(ctx, 0.0D);
                    }
                    if (c == 1.0D) {
                        return inner.isAbove(ctx, threshold);
                    }
                    double div = threshold / c;
                    if (c * div == threshold) {
                        return inner.isAbove(ctx, div);
                    }
                    if (!inner.isAbove(ctx, Math.nextDown(div))) {
                        return false;
                    }
                    return df.compute(ctx) > threshold;
                };
            }
            if ("ADD".equals(kind)) {
                return (ctx, threshold) -> {
                    double sub = threshold - c;
                    if (sub + c == threshold) {
                        return inner.isAbove(ctx, sub);
                    }
                    if (!inner.isAbove(ctx, Math.nextDown(sub))) {
                        return false;
                    }
                    return df.compute(ctx) > threshold;
                };
            }
            return leaf(df);
        }
        if (df instanceof Ap2Node ap2) {
            String type = ap2.maxy$op();
            DensityFunction a = ap2.maxy$arg1();
            DensityFunction b = ap2.maxy$arg2();
            if ("MIN".equals(type)) {
                Predicate pa = compileNode(a, depth + 1, baseCaches);
                Predicate pb = compileNode(b, depth + 1, baseCaches);
                return (ctx, threshold) -> pa.isAbove(ctx, threshold) && pb.isAbove(ctx, threshold);
            }
            if ("MAX".equals(type)) {
                Predicate pa = compileNode(a, depth + 1, baseCaches);
                Predicate pb = compileNode(b, depth + 1, baseCaches);
                return (ctx, threshold) -> pa.isAbove(ctx, threshold) || pb.isAbove(ctx, threshold);
            }
            if ("MUL".equals(type)) {
                DensityFunction ua = unwrapHolders(a);
                DensityFunction ub = unwrapHolders(b);
                if (isCheapNonNegative(ua)) {
                    Predicate pb = compileNode(ub, depth + 1, baseCaches);
                    return compileCheapNonNegMul(df, ua, pb);
                }
                if (isCheapNonNegative(ub)) {
                    Predicate pa = compileNode(ua, depth + 1, baseCaches);
                    return compileCheapNonNegMul(df, ub, pa);
                }
            }
            if ("ADD".equals(type)) {
                DensityFunction ua = unwrapHolders(a);
                DensityFunction ub = unwrapHolders(b);
                if (isCheapScalar(ua)) {
                    Predicate pb = compileNode(ub, depth + 1, baseCaches);
                    return compileCheapAdd(df, ua, pb);
                }
                if (isCheapScalar(ub)) {
                    Predicate pa = compileNode(ua, depth + 1, baseCaches);
                    return compileCheapAdd(df, ub, pa);
                }
            }
            return leaf(df);
        }
        if (df instanceof RangeChoiceNode rc) {
            DensityFunction input = rc.maxy$input();
            double lo = rc.maxy$minInc();
            double hi = rc.maxy$maxExc();
            Predicate pIn = compileNode(rc.maxy$whenIn(), depth + 1, baseCaches);
            Predicate pOut = compileNode(rc.maxy$whenOut(), depth + 1, baseCaches);
            BlendedAdd inputBlended = tryExtractBlendedAdd(input, baseCaches);
            if (inputBlended != null) {
                DensityFunction base = inputBlended.base();
                double minB = inputBlended.minBlended();
                double maxB = inputBlended.maxBlended();
                return (ctx, threshold) -> {
                    double bVal = base.compute(ctx);
                    if (bVal + minB >= hi || bVal + maxB < lo) {
                        return pOut.isAbove(ctx, threshold);
                    }
                    if (bVal + minB >= lo && bVal + maxB < hi) {
                        return pIn.isAbove(ctx, threshold);
                    }
                    double v = input.compute(ctx);
                    return (v >= lo && v < hi) ? pIn.isAbove(ctx, threshold) : pOut.isAbove(ctx, threshold);
                };
            }
            return (ctx, threshold) -> {
                double v = input.compute(ctx);
                return (v >= lo && v < hi) ? pIn.isAbove(ctx, threshold) : pOut.isAbove(ctx, threshold);
            };
        }
        return leaf(df);
    }

    private static Predicate compileCheapNonNegMul(DensityFunction df, DensityFunction cheapFactor, Predicate other) {
        return (ctx, threshold) -> {
            double k = cheapFactor.compute(ctx);
            if (k == 1.0D) {
                return other.isAbove(ctx, threshold);
            }
            if (k == 0.0D) {
                return 0.0D > threshold;
            }
            if (k > 0.0D) {
                if (threshold == 0.0D) {
                    return other.isAbove(ctx, 0.0D);
                }
                double div = threshold / k;
                if (k * div == threshold) {
                    return other.isAbove(ctx, div);
                }
                if (!other.isAbove(ctx, Math.nextDown(div))) {
                    return false;
                }
            }
            return df.compute(ctx) > threshold;
        };
    }

    private static Predicate compileCheapAdd(DensityFunction df, DensityFunction cheapTerm, Predicate other) {
        return (ctx, threshold) -> {
            double c = cheapTerm.compute(ctx);
            double sub = threshold - c;
            if (sub + c == threshold) {
                return other.isAbove(ctx, sub);
            }
            if (!other.isAbove(ctx, Math.nextDown(sub))) {
                return false;
            }
            return df.compute(ctx) > threshold;
        };
    }

    private static Predicate leaf(DensityFunction df) {
        return (ctx, threshold) -> df.compute(ctx) > threshold;
    }

    private static DensityFunction unwrapHolders(DensityFunction df) {
        while (df instanceof DensityFunctions.HolderHolder holder) {
            df = holder.function().value();
        }
        return df;
    }

    private static boolean isCheapNonNegative(DensityFunction df) {
        return isCheapScalar(df) && df.minValue() >= 0.0D;
    }

    private static boolean isCheapScalar(DensityFunction df) {
        String name = df.getClass().getName();
        return name.equals("net.minecraft.world.level.levelgen.DensityFunctions$Constant")
                || name.equals("net.minecraft.world.level.levelgen.DensityFunctions$YClampedGradient");
    }
}
