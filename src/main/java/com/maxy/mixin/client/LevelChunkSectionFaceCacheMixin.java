package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.client.SectionFaceCache;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** Client: a section keeps its faces (SectionFaceCache) until its blocks change. */
@Mixin(LevelChunkSection.class)
public abstract class LevelChunkSectionFaceCacheMixin implements SectionFaceCache {
    @Unique
    private int maxy$faces = -1;

    @Override
    public int maxy$faces() {
        return this.maxy$faces;
    }

    @Override
    public void maxy$setFaces(int faces) {
        this.maxy$faces = faces;
    }

    @Inject(
            method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"))
    private void maxy$forgetOpenFaces(CallbackInfoReturnable<BlockState> cir) {
        this.maxy$faces = -1;
    }

    /** A chunk packet rewrites the section's blocks (LevelChunk.replaceWithPacketData reuses the section). */
    @Inject(method = "read(Lnet/minecraft/network/FriendlyByteBuf;)V", at = @At("HEAD"))
    private void maxy$forgetOpenFacesOnRead(FriendlyByteBuf buffer, CallbackInfo ci) {
        this.maxy$faces = -1;
    }
}
