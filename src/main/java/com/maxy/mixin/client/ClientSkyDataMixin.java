package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.mixin.LightEngineAccessor;
import com.maxy.section.SectionLightStorageAccess;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * The server keeps sky data for every loaded section, air included (an unloaded section is not
 * open sky). Vanilla's client applies sent sky data only to sections it counts as non-empty or next
 * to one, so an air section the server sent sky data for is enabled here like on the server;
 * otherwise it would read the unloaded default (0 below y 64).
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientSkyDataMixin {
    @WrapOperation(method = "enableChunkLight", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;updateSectionStatus(Lnet/minecraft/core/SectionPos;Z)V"))
    private void maxy$keepSentSkyData(LevelLightEngine engine, SectionPos pos, boolean isEmpty, Operation<Void> original) {
        original.call(engine, pos, isEmpty);
        if (isEmpty && engine.getLayerListener(LightLayer.SKY) instanceof LightEngineAccessor accessor
                && accessor.maxy$getStorage() instanceof SectionLightStorageAccess storage
                && storage.maxy$hasQueuedData(pos.asLong())) {
            storage.maxy$enableSection(pos.asLong());
        }
    }
}
