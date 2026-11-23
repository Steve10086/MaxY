package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.client.ClientChunkDrop;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Client: a forgotten chunk is dropped even when it lies outside the chunk cache's current range.
 *
 * <p>On a teleport the server moves the cache's center first and then forgets the old chunks.
 * Vanilla's drop only acts inside the range, so the old chunks stayed in their storage slots, with
 * no unload event (MaxY's received sections kept them too). Walking back, a slot came back into
 * range and showed its old chunk, with every section it had near the player, until the server's
 * data replaced it: sections the tiered view no longer holds appeared, then unloaded. Here drop
 * treats its own chunk as in range when that slot still holds it, so vanilla's unload runs (the
 * NeoForge event, the storage slot, and whatever other mods hook there).</p>
 */
public final class ClientChunkDropMixin {
    private ClientChunkDropMixin() {
    }

    @Mixin(net.minecraft.client.multiplayer.ClientChunkCache.class)
    public abstract static class Cache {
        @Inject(method = "drop", at = @At("HEAD"))
        private void maxy$dropping(ChunkPos pos, CallbackInfo ci) {
            ClientChunkDrop.dropping = pos;
        }

        @Inject(method = "drop", at = @At("RETURN"))
        private void maxy$dropped(ChunkPos pos, CallbackInfo ci) {
            ClientChunkDrop.dropping = null;
        }
    }

    @Mixin(targets = "net.minecraft.client.multiplayer.ClientChunkCache$Storage")
    public abstract static class Storage {
        @Shadow
        abstract int getIndex(int x, int z);

        @Shadow
        protected abstract LevelChunk getChunk(int chunkIndex);

        @Inject(method = "inRange", at = @At("RETURN"), cancellable = true)
        private void maxy$heldOutOfRange(int x, int z, CallbackInfoReturnable<Boolean> cir) {
            ChunkPos pos = ClientChunkDrop.dropping;
            if (cir.getReturnValueZ() || pos == null || pos.x != x || pos.z != z) {
                return;
            }
            LevelChunk chunk = this.getChunk(this.getIndex(x, z));
            if (chunk != null && chunk.getPos().x == x && chunk.getPos().z == z) {
                cir.setReturnValue(true);
            }
        }
    }
}
