package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.portal.PortalForcer;

/** Inside a generate-on-read band (NetherPortalExitMixin) the new-portal scan stays in the band; POI lookups: PoiManagerMixin. */
@Mixin(PortalForcer.class)
public abstract class PortalForcerMixin {
    /** Ordinals 1 and 2: the downward scan and its inner run; not the portal height limit or the fallback. */
    @WrapOperation(method = "createPortal", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getMinBuildHeight()I", ordinal = 1))
    private int maxy$scanBottom(ServerLevel level, Operation<Integer> original) {
        return bandBottom(original.call(level));
    }

    @WrapOperation(method = "createPortal", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getMinBuildHeight()I", ordinal = 2))
    private int maxy$runBottom(ServerLevel level, Operation<Integer> original) {
        return bandBottom(original.call(level));
    }

    @WrapOperation(method = "createPortal", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"))
    private int maxy$scanTop(ServerLevel level, Heightmap.Types type, int x, int z, Operation<Integer> original) {
        int height = original.call(level, type, x, z);
        int[] band = SectionRuntime.generateOnReadBand();
        return band == null ? height : Math.min(height, band[1]);
    }

    /** The height cap of new portals ({@code min(maxBuildHeight, minBuildHeight + logicalHeight) - 1}): the band's top. */
    @WrapOperation(method = "createPortal", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getMaxBuildHeight()I", ordinal = 0))
    private int maxy$capTop(ServerLevel level, Operation<Integer> original) {
        int value = original.call(level);
        int[] band = SectionRuntime.generateOnReadBand();
        return band == null ? value : Math.min(value, band[1] + 1);
    }

    /** The fallback portal's floor ({@code max(minBuildHeight + 1, 70)}) inside the band. */
    @WrapOperation(method = "createPortal", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getMinBuildHeight()I", ordinal = 3))
    private int maxy$fallbackBottom(ServerLevel level, Operation<Integer> original) {
        return bandBottom(original.call(level));
    }

    /** Vanilla's fallback floor 70 is native to the target dimension; in a tier it moves with the tier. */
    @org.spongepowered.asm.mixin.injection.ModifyConstant(method = "createPortal", constant = @org.spongepowered.asm.mixin.injection.Constant(intValue = 70))
    private int maxy$tierFallbackFloor(int floor) {
        com.maxy.world.TierContext.Native tier = com.maxy.world.TierContext.current();
        return tier == null ? floor : floor + tier.shift();
    }

    private static int bandBottom(int value) {
        int[] band = SectionRuntime.generateOnReadBand();
        return band == null ? value : Math.max(value, band[0]);
    }
}
