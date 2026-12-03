package com.maxy.mixin;

import java.util.BitSet;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.ColumnSections;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * Vanilla's light data for a whole chunk asks the light engine for the data layer of every light section of the
 * dimension, two hash lookups each (62,500 sections in a 1,000,000-high world, per chunk packet). Light data only
 * exists around the sections a sparse chunk holds, and at the two ends of the column (the bottom sky layer, the open
 * sky above the top), so the packet is asked for those light sections only: the vanilla constructor takes a bit set
 * of the sections to look at. The answer is the same as the full loop's (SparseLightPacketGameTests).
 */
@Mixin(ClientboundLevelChunkWithLightPacket.class)
public abstract class ClientboundLevelChunkWithLightPacketMixin {
    @WrapOperation(
            method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
            at = @At(value = "NEW", target = "(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)Lnet/minecraft/network/protocol/game/ClientboundLightUpdatePacketData;"))
    private ClientboundLightUpdatePacketData maxy$heldLightSections(ChunkPos pos, LevelLightEngine engine, BitSet sky,
            BitSet block, Operation<ClientboundLightUpdatePacketData> original, @Local(argsOnly = true) LevelChunk chunk) {
        if (sky == null && block == null) {
            BitSet candidates = ColumnSections.lightCandidates(chunk, engine);
            if (candidates != null) {
                return original.call(pos, engine, candidates, candidates);
            }
        }
        return original.call(pos, engine, sky, block);
    }
}
