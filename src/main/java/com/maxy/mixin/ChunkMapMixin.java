package com.maxy.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {
    @Shadow
    @Final
    ServerLevel level;

    // Section files are written on an async IO worker; a flushing save (save-all flush, server
    // stop) must leave them on disk, as vanilla's own flush does for region files.
    @org.spongepowered.asm.mixin.injection.Inject(method = "saveAllChunks", at = @org.spongepowered.asm.mixin.injection.At("TAIL"))
    private void maxy$flushSectionWrites(boolean flush, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        SectionRuntime runtime = flush ? SectionRuntime.get(this.level) : null;
        if (runtime != null && !runtime.getStore().flush()) {
            com.maxy.MaxYMod.LOGGER.error("MaxY: some section writes for {} could not be flushed", this.level.dimension().location());
        }
    }

    @WrapMethod(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z")
    private boolean maxy$saveWithSectionFlush(ChunkAccess chunk, Operation<Boolean> original) {
        boolean saved = original.call(chunk);
        this.maxy$saveDirtySections(chunk);
        return saved;
    }

    private void maxy$saveDirtySections(ChunkAccess chunk) {
        if (!(chunk instanceof LevelChunk)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(this.level);
        if (runtime == null) {
            return;
        }

        runtime.saveDirtySectionsForChunk(chunk);
    }
}
