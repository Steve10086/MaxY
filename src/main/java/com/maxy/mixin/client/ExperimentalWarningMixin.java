package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Lifecycle;

import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.world.level.storage.WorldData;

/**
 * MaxY's world types are data-pack world generation, which vanilla marks experimental: creating or
 * opening such a world asks for confirmation (and a backup) every time, which also blocks the
 * automated client runs. ponytail: suppressed for every world while MaxY is in development; limit
 * it to MaxY's own presets if other mods' experimental worlds should still warn.
 */
@Mixin(WorldOpenFlows.class)
public abstract class ExperimentalWarningMixin {
    @WrapOperation(method = "openWorldCheckWorldStemCompatibility", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/storage/WorldData;worldGenSettingsLifecycle()Lcom/mojang/serialization/Lifecycle;"))
    private Lifecycle maxy$stableOnOpen(WorldData data, Operation<Lifecycle> original) {
        return Lifecycle.stable();
    }

    @ModifyVariable(method = "confirmWorldCreation", at = @At("HEAD"), argsOnly = true)
    private static Lifecycle maxy$stableOnCreate(Lifecycle lifecycle) {
        return Lifecycle.stable();
    }
}
