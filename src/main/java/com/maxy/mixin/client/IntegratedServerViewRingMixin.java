package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.maxy.client.ViewRingSettings;

import net.minecraft.client.server.IntegratedServer;

/** Single player: the integrated server's view distance follows the effective (largest) ring radius. */
@Mixin(IntegratedServer.class)
public abstract class IntegratedServerViewRingMixin {
    @ModifyExpressionValue(
            method = "tickServer",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/OptionInstance;get()Ljava/lang/Object;", ordinal = 0))
    private Object maxy$viewDistance(Object renderDistance) {
        return ViewRingSettings.effective((Integer) renderDistance);
    }
}
