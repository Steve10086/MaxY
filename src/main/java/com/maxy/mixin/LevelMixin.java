package com.maxy.mixin;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Level.class)
public abstract class LevelMixin {
    @Redirect(
            method = "tickBlockEntities",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"))
    private void maxy$gateBlockEntityTick(TickingBlockEntity ticker) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !((Level) (Object) this instanceof ServerLevel level)) {
            ticker.tick();
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null || runtime.isBlockTicking(SectionPos.asLong(ticker.getPos()))) {
            ticker.tick();
        }
    }
}
