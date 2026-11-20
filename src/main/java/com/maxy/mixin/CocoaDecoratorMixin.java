package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.world.level.levelgen.feature.treedecorators.CocoaDecorator;
import net.minecraft.world.level.levelgen.feature.treedecorators.TreeDecorator;

/**
 * Vanilla runs tree decorators when a tree placed logs or leaves, and the cocoa decorator then
 * reads the lowest log unconditionally. A tree placed over existing logs (its trunk entirely
 * occupied) has leaves but no logs: no cocoa then, instead of an exception that fails the whole
 * section's features.
 */
@Mixin(CocoaDecorator.class)
public abstract class CocoaDecoratorMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void maxy$noLogs(TreeDecorator.Context context, CallbackInfo ci) {
        if (context.logs().isEmpty()) {
            ci.cancel();
        }
    }
}
