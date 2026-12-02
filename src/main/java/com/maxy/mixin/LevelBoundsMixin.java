package com.maxy.mixin;

import com.maxy.world.CoordinateLimits;

import net.minecraft.world.level.Level;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** The bounds Level checks a position against: horizontal 30M and the spawnable-height 20M become the 1.0 limit. */
@Mixin(Level.class)
public abstract class LevelBoundsMixin {
    @ModifyConstant(method = {"isInWorldBoundsHorizontal", "getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"},
            constant = @Constant(intValue = 30000000))
    private static int maxy$upper(int vanilla) {
        return CoordinateLimits.LIMIT;
    }

    @ModifyConstant(method = {"isInWorldBoundsHorizontal", "getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"},
            constant = @Constant(intValue = -30000000))
    private static int maxy$lower(int vanilla) {
        return -CoordinateLimits.LIMIT;
    }

    @ModifyConstant(method = "isOutsideSpawnableHeight", constant = @Constant(intValue = 20000000))
    private static int maxy$spawnTop(int vanilla) {
        return CoordinateLimits.LIMIT;
    }

    @ModifyConstant(method = "isOutsideSpawnableHeight", constant = @Constant(intValue = -20000000))
    private static int maxy$spawnBottom(int vanilla) {
        return -CoordinateLimits.LIMIT;
    }
}
