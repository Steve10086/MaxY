package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.Config;

import net.minecraft.server.level.ChunkTrackingView;

/**
 * A player's chunk view as a square. Vanilla's view is a disc (ChunkTrackingView.isWithinDistance: squared distances), but
 * vanilla's view tickets load the whole square, so a ring of MaxY (a square of columns around the player) had its corners
 * loaded, held and counted as sent while no chunk packet ever reached the client: about 30% of the columns of a ring as
 * wide as the view distance. The check keeps vanilla's offsets (the border chunk) and measures with the larger axis.
 */
@Mixin(ChunkTrackingView.Positioned.class)
public abstract class ChunkTrackingViewSquareMixin {
    @Inject(method = "contains(IIZ)Z", at = @At("HEAD"), cancellable = true)
    private void maxy$square(int x, int z, boolean includeOuterChunksAdjacentToViewBorder, CallbackInfoReturnable<Boolean> cir) {
        if (!Config.SQUARE_CHUNK_VIEW.get()) {
            return;
        }
        ChunkTrackingView.Positioned self = (ChunkTrackingView.Positioned) (Object) this;
        int i = Math.max(0, Math.abs(x - self.center().x) - 1);
        int j = Math.max(0, Math.abs(z - self.center().z) - 1);
        int far = Math.max(0, Math.max(i, j) - (includeOuterChunksAdjacentToViewBorder ? 1 : 0));
        cir.setReturnValue(far < self.viewDistance());
    }
}
