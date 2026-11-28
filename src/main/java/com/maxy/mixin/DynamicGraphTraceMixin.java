package com.maxy.mixin;

import com.maxy.section.TicketTrace;

import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.lighting.DynamicGraphMinFixedPoint;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TEMP (12.58): logs every neighbour check and edge decision inside the watched box. Read-only. */
@Mixin(DynamicGraphMinFixedPoint.class)
public abstract class DynamicGraphTraceMixin {
    @Shadow
    protected abstract int getLevel(long pos);

    @Shadow
    private Long2ByteMap computedLevels;

    @Inject(method = "checkNeighbor(JJIZ)V", at = @At("HEAD"))
    private void maxy$traceNeighbor(long from, long to, int level, boolean flag, CallbackInfo callback) {
        if (!TicketTrace.VERBOSE || (!TicketTrace.inBox(from) && !TicketTrace.inBox(to))) {
            return;
        }
        TicketTrace.line("nb " + TicketTrace.pos(from) + "->" + TicketTrace.pos(to) + " level=" + level + " flag=" + flag
                + " stored=" + this.getLevel(to) + " queued=" + (this.computedLevels.get(to) & 255));
    }

    @Inject(method = "checkEdge(JJIIIZ)V", at = @At("HEAD"))
    private void maxy$traceEdge(long from, long to, int level, int stored, int queued, boolean flag, CallbackInfo callback) {
        if (!TicketTrace.inBox(to)) {
            return;
        }
        // Ticket sources (from = INVALID_CHUNK_POS) are always logged; neighbour edges only in verbose mode.
        if (!TicketTrace.VERBOSE && from != ChunkPos.INVALID_CHUNK_POS) {
            return;
        }
        TicketTrace.line("edge " + TicketTrace.pos(from) + "->" + TicketTrace.pos(to) + " level=" + level + " stored=" + stored
                + " queued=" + queued + " flag=" + flag);
    }
}
