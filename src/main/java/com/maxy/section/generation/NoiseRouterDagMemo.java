package com.maxy.section.generation;

import java.util.IdentityHashMap;

import javax.annotation.Nullable;

import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Input-identity DAG memoizer for {@code NoiseChunk}'s {@code NoiseRouter.mapAll(this::wrap)}.
 *
 * <p>Vanilla's {@code NoiseRouter} is a DAG where shared density subgraphs (continents, erosion,
 * ridges, splines, offsets) are referenced dozens of times. Plain {@code DensityFunction.mapAll}
 * traverses it as an unrolled tree, allocating thousands of duplicate {@code CubicSpline$Multipoint}
 * and {@code Ap2}/{@code MulOrAdd} instances and computing recursive {@code hashCode()} on every
 * node before {@code NoiseChunk.wrapped} deduplicates them. Memoizing by exact input object identity
 * ({@code ==}) visits each unique DAG node once per {@code NoiseChunk} while still delegating every
 * unique mapped node through {@code NoiseChunk.wrap}, producing bit-for-bit identical results.</p>
 */
public final class NoiseRouterDagMemo {
    private NoiseRouterDagMemo() {
    }

    public static final class MemoVisitor implements DensityFunction.Visitor {
        private final DensityFunction.Visitor delegate;
        private final IdentityHashMap<DensityFunction, DensityFunction> byInput = new IdentityHashMap<>(256);

        public MemoVisitor(DensityFunction.Visitor delegate) {
            this.delegate = delegate;
        }

        @Nullable
        public DensityFunction get(DensityFunction input) {
            return this.byInput.get(input);
        }

        public void put(DensityFunction input, DensityFunction output) {
            this.byInput.put(input, output);
        }

        @Override
        public DensityFunction apply(DensityFunction function) {
            return this.delegate.apply(function);
        }

        @Override
        public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder noise) {
            return this.delegate.visitNoise(noise);
        }
    }
}
