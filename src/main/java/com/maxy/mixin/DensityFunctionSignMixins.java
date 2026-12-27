package com.maxy.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.maxy.section.generation.FarDensitySign;

import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Structural accessors for vanilla's package-private {@code DensityFunctions} records, used once
 * per {@link com.maxy.section.generation.FarColumnSampler} to compile exact sign/threshold
 * short-circuit predicates ({@link FarDensitySign}). Adds zero runtime cost to normal {@code compute} calls.
 */
public final class DensityFunctionSignMixins {
    private DensityFunctionSignMixins() {
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$Ap2")
    public abstract static class Ap2 implements FarDensitySign.Ap2Node {
        @Shadow
        @Final
        private DensityFunction argument1;

        @Shadow
        @Final
        private DensityFunction argument2;

        @Override
        public String maxy$op() {
            return FarDensitySign.readEnumField(this, "type");
        }

        @Override
        public DensityFunction maxy$arg1() {
            return this.argument1;
        }

        @Override
        public DensityFunction maxy$arg2() {
            return this.argument2;
        }
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$MulOrAdd")
    public abstract static class MulOrAdd implements FarDensitySign.MulOrAddNode {
        @Shadow
        @Final
        private DensityFunction input;

        @Shadow
        @Final
        private double argument;

        @Override
        public String maxy$op() {
            return FarDensitySign.readEnumField(this, "specificType");
        }

        @Override
        public DensityFunction maxy$input() {
            return this.input;
        }

        @Override
        public double maxy$arg() {
            return this.argument;
        }
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$Mapped")
    public abstract static class Mapped implements FarDensitySign.MappedNode {
        @Shadow
        @Final
        private DensityFunction input;

        @Override
        public String maxy$op() {
            return FarDensitySign.readEnumField(this, "type");
        }

        @Override
        public DensityFunction maxy$input() {
            return this.input;
        }
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$RangeChoice")
    public abstract static class RangeChoice implements FarDensitySign.RangeChoiceNode {
        @Shadow
        @Final
        private DensityFunction input;

        @Shadow
        @Final
        private double minInclusive;

        @Shadow
        @Final
        private double maxExclusive;

        @Shadow
        @Final
        private DensityFunction whenInRange;

        @Shadow
        @Final
        private DensityFunction whenOutOfRange;

        @Override
        public DensityFunction maxy$input() {
            return this.input;
        }

        @Override
        public double maxy$minInc() {
            return this.minInclusive;
        }

        @Override
        public double maxy$maxExc() {
            return this.maxExclusive;
        }

        @Override
        public DensityFunction maxy$whenIn() {
            return this.whenInRange;
        }

        @Override
        public DensityFunction maxy$whenOut() {
            return this.whenOutOfRange;
        }
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$BlendDensity")
    public abstract static class BlendDensity implements FarDensitySign.BlendDensityNode {
        @Shadow
        @Final
        private DensityFunction input;

        @Override
        public DensityFunction maxy$input() {
            return this.input;
        }
    }
}
