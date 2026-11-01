package com.maxy.mixin;

import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ClientboundLevelChunkPacketData.class)
public abstract class ClientboundLevelChunkPacketDataMixin {
    @Redirect(
            method = "calculateChunkSize",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$calculateChunkSizeWithoutCompat(LevelChunk chunk) {
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }

    @Redirect(
            method = "extractChunkData",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$extractChunkDataWithoutCompat(LevelChunk chunk) {
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }
}
