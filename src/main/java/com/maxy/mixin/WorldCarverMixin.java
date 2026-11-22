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
    /**
     * World 2, around an abyss: no water where the pit's open air is beside or below it (Abyss#
     * hasPitAirBesideOrBelow), and where carvers would carve lava in its biome region they leave
     * stone instead of air: a wall where a lake was cut in half.
     */
    @Inject(method = "getCarveState", at = @At("RETURN"), cancellable = true)
    private void maxy$abyssWalls(net.minecraft.world.level.levelgen.carver.CarvingContext context,
            net.minecraft.world.level.levelgen.carver.CarverConfiguration config, net.minecraft.core.BlockPos pos,
            net.minecraft.world.level.levelgen.Aquifer aquifer,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.world.level.block.state.BlockState> cir) {
        if (!com.maxy.world.DeepBands.active()) {
            return;
        }
        net.minecraft.world.level.block.state.BlockState state = cir.getReturnValue();
        if (state == null) {
            return;
        }
        if (state.is(net.minecraft.world.level.block.Blocks.WATER)
                && com.maxy.world.Abyss.hasPitAirBesideOrBelow(pos.getX(), pos.getY(), pos.getZ())) {
            cir.setReturnValue(com.maxy.world.Abyss.rockAt(pos.getX(), pos.getY(), pos.getZ()));
            return;
        }
        if (state.is(net.minecraft.world.level.block.Blocks.LAVA)
                && com.maxy.world.Abyss.inBiomeRegion(pos.getY(), com.maxy.world.AbyssDensity.distance(pos.getX(), pos.getZ()))) {
            cir.setReturnValue(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        }
    }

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
