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
