package com.maxy.mixin;

import com.maxy.section.SectionRuntime;
import com.maxy.section.contract.VanillaCompat;

import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Serializes biomes from the materialized section set instead of the dense column array.
 *
 * <p>The biome packet is a vanilla protocol adapter. Its payload remains vanilla-shaped, but it
 * must not enumerate unloaded sections just to discover that they are placeholders.</p>
 */
@VanillaCompat
@Mixin(ClientboundChunksBiomesPacket.ChunkBiomeData.class)
public abstract class ClientboundChunksBiomesPacketMixin {
    @Redirect(
            method = "calculateChunkSize",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$loadedSectionsForSize(LevelChunk chunk) {
        return maxy$loadedSections(chunk);
    }

    @Redirect(
            method = "extractChunkData",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$loadedSectionsForExtraction(LevelChunk chunk) {
        return maxy$loadedSections(chunk);
    }

    private static LevelChunkSection[] maxy$loadedSections(LevelChunk chunk) {
        if (chunk.getLevel() instanceof ServerLevel serverLevel) {
            SectionRuntime runtime = SectionRuntime.get(serverLevel);
            if (runtime != null) {
                return runtime.getLoadedSectionsForLight(chunk);
            }
        }

        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }
}
