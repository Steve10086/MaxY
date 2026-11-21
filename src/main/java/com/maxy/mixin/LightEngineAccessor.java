package com.maxy.mixin;

import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LightEngine.class)
public interface LightEngineAccessor {
    @Accessor("storage")
    LayerLightSectionStorage<?> maxy$getStorage();

    @Accessor("chunkSource")
    net.minecraft.world.level.chunk.LightChunkGetter maxy$getChunkSource();

    @Invoker("enqueueDecrease")
    void maxy$enqueueDecrease(long packedPos, long queueEntry);

    @Invoker("enqueueIncrease")
    void maxy$enqueueIncrease(long packedPos, long queueEntry);
}
