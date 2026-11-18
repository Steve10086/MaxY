package com.maxy.mixin;

import java.util.List;
import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.section.generation.CarverReplay;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.carver.CarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.WorldCarver;

/**
 * While {@link CarverReplay} records a carve call's tunnel, {@code carveEllipsoid} only records
 * its arguments instead of carving. Outside a recording it is vanilla.
 */
@Mixin(WorldCarver.class)
public abstract class WorldCarverMixin {
    @Inject(method = "carveEllipsoid", at = @At("HEAD"), cancellable = true)
    private void maxy$recordEllipsoid(
            CarvingContext context,
            CarverConfiguration config,
            ChunkAccess chunk,
            Function<BlockPos, Holder<Biome>> biomeAccessor,
            Aquifer aquifer,
            double x,
            double y,
            double z,
            double horizontalRadius,
            double verticalRadius,
            CarvingMask carvingMask,
            WorldCarver.CarveSkipChecker skipChecker,
            CallbackInfoReturnable<Boolean> cir) {
        List<CarverReplay.Ellipsoid> recording = CarverReplay.recording();
        if (recording != null) {
            // Same horizontal reach test vanilla applies first: anything farther from the target
            // chunk's centre returns without touching a block, so it never needs replaying.
            double reach = 16.0 + horizontalRadius * 2.0;
            if (Math.abs(x - chunk.getPos().getMiddleBlockX()) <= reach
                    && Math.abs(z - chunk.getPos().getMiddleBlockZ()) <= reach) {
                recording.add(new CarverReplay.Ellipsoid(
                        (WorldCarver<?>) (Object) this, config, x, y, z, horizontalRadius, verticalRadius, skipChecker));
            }
            cir.setReturnValue(false);
        }
    }
}
