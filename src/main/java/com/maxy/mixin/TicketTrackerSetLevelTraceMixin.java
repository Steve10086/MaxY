package com.maxy.mixin;

import com.maxy.section.TicketTrace;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TEMP (12.58): logs every stored-level change of the ticket tracker inside the watched box. Read-only. */
@Mixin(targets = "net.minecraft.server.level.DistanceManager$ChunkTicketTracker")
public abstract class TicketTrackerSetLevelTraceMixin {
    @Shadow
    protected abstract int getLevel(long pos);

    @Inject(method = "setLevel(JI)V", at = @At("HEAD"))
    private void maxy$traceSetLevel(long pos, int level, CallbackInfo callback) {
        if (!TicketTrace.inBox(pos)) {
            return;
        }
        TicketTrace.line("SET " + TicketTrace.pos(pos) + " " + this.getLevel(pos) + "->" + level);
    }
}
