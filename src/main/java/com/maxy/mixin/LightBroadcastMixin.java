package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.maxy.section.SectionRuntime;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.LightLayer;

/**
 * Light changes of columns that are loaded but not ticking. Vanilla records and broadcasts a
 * section's light change only for ticking chunks (ChunkHolder.sectionLightChanged, the broadcast
 * loop of ServerChunkCache): light never changes beyond the simulation distance there. In a MaxY
 * level it does (sections load and unload in the whole view), so every change is also handed to
 * the runtime, which sends those of non-ticking columns itself (SectionRuntime#flushLightChanges).
 */
public final class LightBroadcastMixin {
    private LightBroadcastMixin() {
    }

    @Mixin(ServerChunkCache.class)
    public abstract static class Changes {
        /** Called from the light engine's thread. */
        @Inject(method = "onLightUpdate", at = @At("HEAD"))
        private void maxy$recordLightChange(LightLayer type, SectionPos pos, CallbackInfo ci) {
            SectionRuntime runtime = SectionRuntime.get(((ServerChunkCache) (Object) this).level);
            if (runtime != null) {
                runtime.recordLightChange(type, pos.asLong());
            }
        }
    }

    @Mixin(ChunkMap.class)
    public interface Holders {
        @Invoker("getVisibleChunkIfPresent")
        ChunkHolder maxy$visibleHolder(long chunkPos);
    }
}
