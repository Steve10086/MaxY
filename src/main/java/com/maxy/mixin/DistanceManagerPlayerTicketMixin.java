package com.maxy.mixin;

import com.maxy.section.PlayerTicketTrace;

import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.Ticket;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TEMP (12.60): records player-type ticket adds and removes with their caller. Read-only. */
@Mixin(DistanceManager.class)
public abstract class DistanceManagerPlayerTicketMixin {
    @Inject(method = "addTicket(JLnet/minecraft/server/level/Ticket;)V", at = @At("RETURN"))
    private void maxy$playerTicketAdd(long column, Ticket<?> ticket, CallbackInfo callback) {
        PlayerTicketTrace.record(true, column, ticket.getType().toString());
    }

    @Inject(method = "removeTicket(JLnet/minecraft/server/level/Ticket;)V", at = @At("RETURN"))
    private void maxy$playerTicketRemove(long column, Ticket<?> ticket, CallbackInfo callback) {
        PlayerTicketTrace.record(false, column, ticket.getType().toString());
    }
}
