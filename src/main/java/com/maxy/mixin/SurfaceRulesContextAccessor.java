package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes {@code SurfaceRules.Context} column/height update helpers so {@code SurfaceRuleProbe}
 * can evaluate a generator's surface rule at a point without touching {@code noiseChunk}.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$Context")
public interface SurfaceRulesContextAccessor {
    @Invoker("updateXZ")
    void maxy$updateXZ(int blockX, int blockZ);

    @Invoker("updateY")
    void maxy$updateY(int stoneDepthAbove, int stoneDepthBelow, int waterHeight, int blockX, int blockY, int blockZ);

    @Accessor("lastUpdateXZ")
    long maxy$getLastUpdateXZ();

    @Accessor("lastMinSurfaceLevelUpdate")
    void maxy$setLastMinSurfaceLevelUpdate(long value);

    @Accessor("minSurfaceLevel")
    void maxy$setMinSurfaceLevel(int value);
}
