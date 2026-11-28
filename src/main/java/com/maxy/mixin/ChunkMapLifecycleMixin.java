package com.maxy.mixin;

import com.maxy.section.ChunkLifecycleTrace;

import net.minecraft.server.level.ChunkMap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TEMP (12.59): samples the chunk map's lists once per tick. Read-only. */
@Mixin(ChunkMap.class)
public abstract class ChunkMapLifecycleMixin {
    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
    private void maxy$lifecycleSample(java.util.function.BooleanSupplier haveTime, CallbackInfo callback) {
        ChunkLifecycleTrace.sample((ChunkMap) (Object) this);
    }
}
