package com.maxy.mixin;

import java.util.OptionalInt;
import java.util.function.Predicate;

import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.generation.ColumnNoiseWindows;
import com.maxy.world.TierContext;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Base height and base column ({@code getBaseHeight}, {@code getBaseColumn}: structure placement):
 * <ul>
 *   <li>with a ColumnNoiseWindow, vanilla's top-down scan runs over the column's window instead of
 *   the whole noise range, matching the column heightmaps;</li>
 *   <li>inside a structure's TierContext, it runs over that tier only and answers in the tier's
 *   native coordinates.</li>
 * </ul>
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseColumnWindowMixin {
    @WrapOperation(method = "iterateNoiseColumn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/NoiseSettings;clampToHeightAccessor(Lnet/minecraft/world/level/LevelHeightAccessor;)Lnet/minecraft/world/level/levelgen/NoiseSettings;"))
    private NoiseSettings maxy$columnWindow(NoiseSettings settings, LevelHeightAccessor level, Operation<NoiseSettings> original,
            @Local(argsOnly = true) RandomState random, @Local(argsOnly = true, ordinal = 0) int x,
            @Local(argsOnly = true, ordinal = 1) int z) {
        TierContext.Native tier = TierContext.current();
        if (tier != null) {
            // The accessor is the tier's native one; the scan covers the tier in world heights.
            int min = Math.max(settings.minY(), tier.worldMin());
            int max = Math.min(settings.minY() + settings.height(), tier.worldMin() + tier.height());
            return new NoiseSettings(min, Math.max(0, max - min), settings.noiseSizeHorizontal(), settings.noiseSizeVertical());
        }
        NoiseSettings full = original.call(settings, level);
        NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) (Object) this;
        return ColumnNoiseWindows.windowed(generator)
                ? ColumnNoiseWindows.forColumn(generator, full, SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z), random)
                : full;
    }

    @WrapOperation(method = "iterateNoiseColumn", at = @At(value = "NEW", target = "net/minecraft/world/level/NoiseColumn"))
    private NoiseColumn maxy$nativeColumn(int minY, BlockState[] column, Operation<NoiseColumn> original) {
        TierContext.Native tier = TierContext.current();
        return original.call(tier == null ? minY : minY - tier.shift(), column);
    }

    @WrapMethod(method = "iterateNoiseColumn")
    private OptionalInt maxy$nativeHeight(LevelHeightAccessor level, RandomState random, int x, int z,
            MutableObject<NoiseColumn> column, Predicate<BlockState> stoppingState, Operation<OptionalInt> original) {
        OptionalInt height = original.call(level, random, x, z, column, stoppingState);
        TierContext.Native tier = TierContext.current();
        return tier == null || height.isEmpty() ? height : OptionalInt.of(height.getAsInt() - tier.shift());
    }
}
