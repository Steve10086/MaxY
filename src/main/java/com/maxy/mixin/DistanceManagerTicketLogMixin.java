package com.maxy.mixin;

import com.maxy.section.TicketLog;

import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.Ticket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * TEMP measurement (12.42): records every ticket add and remove per column, at the primitive level: vanilla's public
 * addTicket / removeTicket (and the player tickets, which do not go through the public methods) all call these.
 */
@Mixin(DistanceManager.class)
public abstract class DistanceManagerTicketLogMixin {
    @Inject(method = "addTicket(JLnet/minecraft/server/level/Ticket;)V", at = @At("RETURN"))
    private void maxy$logAdd(long column, Ticket<?> ticket, CallbackInfo callback) {
        String op = "+" + ticket.getType() + "@" + ticket.getTicketLevel();
        TicketLog.record(column, op);
        TicketLog.check((DistanceManager) (Object) this, column, op);
    }

    @Inject(method = "removeTicket(JLnet/minecraft/server/level/Ticket;)V", at = @At("RETURN"))
    private void maxy$logRemove(long column, Ticket<?> ticket, CallbackInfo callback) {
        String op = "-" + ticket.getType() + "@" + ticket.getTicketLevel();
        TicketLog.record(column, op);
        TicketLog.check((DistanceManager) (Object) this, column, op);
    }
}
