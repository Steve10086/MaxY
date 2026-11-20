package com.maxy.world;

import com.mojang.serialization.MapCodec;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * {@code maxy:abyss}: World 2's final density. {@code argument} (vanilla's terrain) with the
 * abysses' mountain rings raised on it and their pits carved out of it ({@link Abyss}):
 * {@code min(max(argument, ring), carve)}.
 */
public record AbyssDensity(DensityFunction argument) implements DensityFunction {
    public static final MapCodec<AbyssDensity> DATA_CODEC = DensityFunction.HOLDER_HELPER_CODEC
            .fieldOf("argument").xmap(AbyssDensity::new, AbyssDensity::argument);
    public static final KeyDispatchDataCodec<AbyssDensity> CODEC = KeyDispatchDataCodec.of(DATA_CODEC);

    /** The last block column's distance to its abyss, per thread: the noise chunk walks a column at a time. */
    private static final ThreadLocal<long[]> LAST_COLUMN = ThreadLocal.withInitial(() -> new long[] {Long.MIN_VALUE, 0L});

    @Override
    public double compute(FunctionContext context) {
        int x = context.blockX();
        int y = context.blockY();
        int z = context.blockZ();
        double r = distance(x, z);
        Abyss abyss = Abyss.get();
        double density = Math.max(this.argument.compute(context), abyss.ring(x, y, z, r));
        return Math.min(density, abyss.carve(x, y, z, r));
    }

    /** Distance from block column (x, z) to its abyss's center. */
    public static double distance(int x, int z) {
        long key = (long) x << 32 | (z & 0xFFFFFFFFL);
        long[] last = LAST_COLUMN.get();
        if (last[0] != key) {
            last[0] = key;
            last[1] = Double.doubleToRawLongBits(Abyss.get().nearest(x, z).distance(x, z));
        }
        return Double.longBitsToDouble(last[1]);
    }

    @Override
    public void fillArray(double[] array, ContextProvider provider) {
        provider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new AbyssDensity(this.argument.mapAll(visitor)));
    }

    @Override
    public double minValue() {
        return Math.min(this.argument.minValue(), -64.0);
    }

    @Override
    public double maxValue() {
        return Math.max(this.argument.maxValue(), 64.0);
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return CODEC;
    }
}
