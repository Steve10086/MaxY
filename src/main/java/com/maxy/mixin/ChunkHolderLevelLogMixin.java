package com.maxy.mixin;

import com.maxy.section.TicketLog;

import net.minecraft.server.level.ChunkHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TEMP measurement (12.48): records each change of a holder's ticket level, with its caller. Remove after. */
@Mixin(ChunkHolder.class)
public abstract class ChunkHolderLevelLogMixin {
    @Inject(method = "setTicketLevel(I)V", at = @At("HEAD"))
    private void maxy$logLevel(int ticketLevel, CallbackInfo callback) {
        ChunkHolder self = (ChunkHolder) (Object) this;
        TicketLog.recordLevel(self.getPos().toLong(), self.getTicketLevel(), ticketLevel);
    }
}
