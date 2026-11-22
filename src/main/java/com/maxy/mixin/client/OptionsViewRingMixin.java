package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.client.ViewRingSettings;

import net.minecraft.client.Options;
import net.minecraft.client.OptionInstance;

/**
 * The vanilla view distance option is the inner ring; the effective view distance is the largest of the
 * three rings (ViewRingSettings.effective). Applied where the client tells the server its view distance
 * and where it renders.
 */
@Mixin(Options.class)
public abstract class OptionsViewRingMixin {
    @Shadow
    private OptionInstance<Integer> renderDistance;

    @Shadow
    private int serverRenderDistance;

    @ModifyArg(
            method = "buildPlayerInformation",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ClientInformation;<init>(Ljava/lang/String;ILnet/minecraft/world/entity/player/ChatVisiblity;ZILnet/minecraft/world/entity/HumanoidArm;ZZ)V"),
            index = 1)
    private int maxy$viewDistanceSent(int viewDistance) {
        return ViewRingSettings.effective(viewDistance);
    }

    @Inject(method = "getEffectiveRenderDistance", at = @At("HEAD"), cancellable = true)
    private void maxy$effectiveRenderDistance(CallbackInfoReturnable<Integer> cir) {
        int effective = ViewRingSettings.effective(this.renderDistance.get());
        cir.setReturnValue(this.serverRenderDistance > 0 ? Math.min(effective, this.serverRenderDistance) : effective);
    }
}
