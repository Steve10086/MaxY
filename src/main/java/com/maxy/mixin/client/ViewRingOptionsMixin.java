package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.client.ViewRingSliders;

import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;

/** The outer and far ring options in the video settings menus (ViewRingSliders). */
public final class ViewRingOptionsMixin {
    private ViewRingOptionsMixin() {
    }

    /** Vanilla's video settings: two more options after the view distance. */
    @Mixin(VideoSettingsScreen.class)
    public abstract static class Vanilla {
        @Inject(method = "options", at = @At("RETURN"), cancellable = true)
        private static void maxy$ringOptions(Options options, CallbackInfoReturnable<OptionInstance<?>[]> cir) {
            cir.setReturnValue(ViewRingSliders.withRings(cir.getReturnValue(), options));
        }
    }

    /** Sodium's video settings: two more options in its view distance's group. Skipped without Sodium. */
    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.gui.SodiumGameOptionPages", remap = false)
    public abstract static class Sodium {
        @Inject(method = "general", at = @At("RETURN"), cancellable = true, remap = false)
        private static void maxy$ringOptions(CallbackInfoReturnable<Object> cir) {
            cir.setReturnValue(ViewRingSliders.sodiumGeneralPage(cir.getReturnValue()));
        }
    }
}
