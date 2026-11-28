package com.maxy.mixin;

import com.maxy.section.TicketLog;

import net.minecraft.server.level.DistanceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TEMP measurement (12.42): logs the timed-out tickets vanilla purges, and checks the tracker after the purge. */
@Mixin(DistanceManager.class)
public abstract class DistanceManagerPurgeLogMixin {
    @Inject(method = "purgeStaleTickets()V", at = @At("HEAD"))
    private void maxy$beforePurge(CallbackInfo callback) {
        TicketLog.beforePurge((DistanceManager) (Object) this);
    }

    @Inject(method = "purgeStaleTickets()V", at = @At("RETURN"))
    private void maxy$afterPurge(CallbackInfo callback) {
        TicketLog.afterPurge((DistanceManager) (Object) this);
    }
}
