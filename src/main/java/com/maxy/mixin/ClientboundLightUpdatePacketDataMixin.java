package com.maxy.mixin;

import java.util.BitSet;
import java.util.List;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * The constructor loops over every light section of the dimension and skips the ones the masks leave out: 62,500
 * iterations per packet in a 1,000,000-high world however few sections are asked for. When both masks are given the
 * loop is made empty and the sections the masks name are visited directly, in the same order, with the same step
 * per section.
 */
@Mixin(ClientboundLightUpdatePacketData.class)
public abstract class ClientboundLightUpdatePacketDataMixin {
    @Shadow @Final private BitSet skyYMask;
    @Shadow @Final private BitSet blockYMask;
    @Shadow @Final private BitSet emptySkyYMask;
    @Shadow @Final private BitSet emptyBlockYMask;
    @Shadow @Final private List<byte[]> skyUpdates;
    @Shadow @Final private List<byte[]> blockUpdates;

    @Shadow
    protected abstract void prepareSectionData(ChunkPos pos, LevelLightEngine engine, LightLayer layer, int index,
            BitSet mask, BitSet emptyMask, List<byte[]> updates);

    @ModifyExpressionValue(
            method = "<init>(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;getLightSectionCount()I"))
    private int maxy$skipTheFullLoop(int count, @Local(argsOnly = true, ordinal = 0) BitSet sky,
            @Local(argsOnly = true, ordinal = 1) BitSet block) {
        return sky != null && block != null ? 0 : count;
    }

    @Inject(
            method = "<init>(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
            at = @At("RETURN"))
    private void maxy$visitNamedSections(ChunkPos pos, LevelLightEngine engine, BitSet sky, BitSet block, CallbackInfo ci) {
        if (sky == null || block == null) {
            return;
        }
        int count = engine.getLightSectionCount();
        for (int i = sky.nextSetBit(0); i >= 0 && i < count; i = sky.nextSetBit(i + 1)) {
            this.prepareSectionData(pos, engine, LightLayer.SKY, i, this.skyYMask, this.emptySkyYMask, this.skyUpdates);
        }
        for (int i = block.nextSetBit(0); i >= 0 && i < count; i = block.nextSetBit(i + 1)) {
            this.prepareSectionData(pos, engine, LightLayer.BLOCK, i, this.blockYMask, this.emptyBlockYMask, this.blockUpdates);
        }
    }
}
