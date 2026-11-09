package com.maxy.mixin;

import java.util.List;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ChunkHolder.class)
public abstract class ChunkHolderMixin {
    @Redirect(
            method = "broadcastChanges",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ChunkHolder$PlayerProvider;getPlayers(Lnet/minecraft/world/level/ChunkPos;Z)Ljava/util/List;"))
    private List<ServerPlayer> maxy$sendLightToAllTrackingPlayers(
            ChunkHolder.PlayerProvider provider,
            ChunkPos pos,
            boolean boundaryOnly) {
        return provider.getPlayers(pos, false);
    }
}
