package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.maxy.client.FreeCamera;

import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;

@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {
    @Shadow
    private double accumulatedDX;

    @Shadow
    private double accumulatedDY;

    @Inject(method = "turnPlayer(D)V", at = @At("HEAD"), cancellable = true)
    private void maxy$turnFreeCamera(double movementTime, CallbackInfo callbackInfo) {
        if (!FreeCamera.isActive()) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        FreeCamera.turn(
                this.accumulatedDX,
                this.accumulatedDY,
                mc.options.sensitivity().get(),
                mc.options.invertYMouse().get());
        callbackInfo.cancel();
    }
}
