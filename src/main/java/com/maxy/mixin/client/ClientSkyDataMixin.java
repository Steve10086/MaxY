package com.maxy.mixin.client;

import java.util.BitSet;
import java.util.Iterator;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.client.ClientSparse;
import com.maxy.section.ColumnSections;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * The server keeps sky data for every loaded section, air included (an unloaded section is not
 * open sky). Vanilla's client applies sent sky data only to sections it counts as non-empty or next
 * to one, so an air section the server sent sky data for is enabled here like on the server;
 * otherwise it would read the unloaded default (0 below y 64).
 *
 * <p>A sparse chunk (a MaxY dimension type, ClientSparse) holds only the sections the server sent: the vanilla loops
 * over every section and light section of the dimension are replaced by the same work over those.</p>
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientSkyDataMixin {
    @Shadow
    private ClientLevel level;

    @WrapOperation(method = "enableChunkLight", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;updateSectionStatus(Lnet/minecraft/core/SectionPos;Z)V"))
    private void maxy$keepSentSkyData(LevelLightEngine engine, SectionPos pos, boolean isEmpty, Operation<Void> original) {
        original.call(engine, pos, isEmpty);
        ClientSparse.keepSentSkyData(engine, pos, isEmpty);
    }

    @Inject(method = "enableChunkLight", at = @At("HEAD"), cancellable = true)
    private void maxy$enableSparseChunkLight(LevelChunk chunk, int x, int z, CallbackInfo callbackInfo) {
        if (ColumnSections.isSparse(chunk)) {
            ClientSparse.enableChunkLight(this.level, chunk, x, z);
            callbackInfo.cancel();
        }
    }

    // Not at HEAD: a packet handler's head also runs on the network thread, before vanilla hands it to the client thread.
    @Inject(method = "handleForgetLevelChunk", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientChunkCache;drop(Lnet/minecraft/world/level/ChunkPos;)V"))
    private void maxy$noteForgotten(ClientboundForgetLevelChunkPacket packet, CallbackInfo callbackInfo) {
        ClientSparse.noteForgotten(this.level, packet.pos());
    }

    @Inject(method = "queueLightRemoval", at = @At("HEAD"), cancellable = true)
    private void maxy$sparseLightRemoval(ClientboundForgetLevelChunkPacket packet, CallbackInfo callbackInfo) {
        if (ClientSparse.queueLightRemoval(this.level, packet.pos())) {
            callbackInfo.cancel();
        }
    }

    /**
     * Vanilla reads a light packet by walking every light section of the dimension (125,000 in a 2,000,000-high world,
     * twice per packet: frames of over a minute while moving). Only the sections the two masks name are visited, in the
     * same ascending order, so the update iterator is consumed as before.
     */
    @Inject(method = "readSectionList", at = @At("HEAD"), cancellable = true)
    private void maxy$readNamedSections(int x, int z, LevelLightEngine engine, LightLayer layer, BitSet mask, BitSet emptyMask,
            Iterator<byte[]> updates, CallbackInfo callbackInfo) {
        BitSet named = (BitSet) mask.clone();
        named.or(emptyMask);
        int count = engine.getLightSectionCount();
        for (int i = named.nextSetBit(0); i >= 0 && i < count; i = named.nextSetBit(i + 1)) {
            int sectionY = engine.getMinLightSection() + i;
            engine.queueSectionData(layer, SectionPos.of(x, sectionY, z), mask.get(i) ? new DataLayer(updates.next().clone()) : new DataLayer());
            this.level.setSectionDirtyWithNeighbors(x, sectionY, z);
        }
        callbackInfo.cancel();
    }

    /**
     * The biome packet marks every section of the dimension around the chunk dirty (a loop of the dimension's whole
     * height); in a sparse level only the sections within the view distance of the player are rendered.
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = "handleChunksBiomes", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;getMinSection()I"))
    private int maxy$biomeDirtyMin(ClientLevel clientLevel) {
        return ColumnSections.sparseFor(clientLevel) ? Math.max(clientLevel.getMinSection(), this.maxy$playerSection() - this.maxy$viewDistance()) : clientLevel.getMinSection();
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = "handleChunksBiomes", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;getMaxSection()I"))
    private int maxy$biomeDirtyMax(ClientLevel clientLevel) {
        return ColumnSections.sparseFor(clientLevel) ? Math.min(clientLevel.getMaxSection(), this.maxy$playerSection() + this.maxy$viewDistance() + 1) : clientLevel.getMaxSection();
    }

    private int maxy$playerSection() {
        return net.minecraft.client.Minecraft.getInstance().player == null ? 0 : SectionPos.blockToSectionCoord(net.minecraft.client.Minecraft.getInstance().player.getBlockY());
    }

    private int maxy$viewDistance() {
        return net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance();
    }
}
