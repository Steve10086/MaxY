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

    private static int bandBottom(int value) {
        int[] band = SectionRuntime.generateOnReadBand();
        return band == null ? value : Math.max(value, band[0]);
    }
}
