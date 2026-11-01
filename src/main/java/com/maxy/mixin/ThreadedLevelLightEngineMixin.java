package com.maxy.mixin;

import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ThreadedLevelLightEngine.class)
public abstract class ThreadedLevelLightEngineMixin {
    @Redirect(
            method = "lambda$initializeLight$19(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private LevelChunkSection[] maxy$getSectionsWithoutCompat(ChunkAccess chunk) {
        if (chunk instanceof ImposterProtoChunk imposter) {
            return ((ChunkAccessAccessor) imposter.getWrapped()).maxy$getSectionsArray();
        }

        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }
}
