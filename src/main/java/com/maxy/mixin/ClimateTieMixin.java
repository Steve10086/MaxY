package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

/**
 * Vanilla's biome lookup ({@code Climate.RTree.search}) starts from the previous result of the calling thread and, when two
 * biomes are equally close to the target point, keeps the one it found last. So the biome at a tie depends on what the thread
 * looked up before: the same seed gives a different biome for the same quart depending on which sections were generated first
 * (found with {@code /maxy compat}: one quart of a taiga/dark-forest border answered differently on consecutive calls). MaxY
 * generates sections in an order that depends on the player's movement, so it starts every search from the root: a tie is
 * decided by the tree, not by history. Only exact ties change, and vanilla leaves those undefined.
 * ponytail: costs the previous-result shortcut of the search; measure biome sampling time if it matters.
 */
@Mixin(targets = "net.minecraft.world.level.biome.Climate$RTree")
public abstract class ClimateTieMixin {
    @WrapOperation(method = "search", at = @At(value = "INVOKE", target = "Ljava/lang/ThreadLocal;get()Ljava/lang/Object;"))
    private Object maxy$searchFromRoot(ThreadLocal<?> lastResult, Operation<Object> original) {
        return null;
    }
}
