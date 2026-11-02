package com.maxy.mixin;

import java.util.BitSet;

import com.maxy.Config;
import com.maxy.section.DormantSectionHolder;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class LevelChunkMixin implements DormantSectionHolder {
    @Unique
    private final BitSet maxy$dormantSections = new BitSet();

    @Override
    public boolean maxy$isDormantSection(int sectionIndex) {
        return sectionIndex >= 0 && this.maxy$dormantSections.get(sectionIndex);
    }

    @Override
    public void maxy$setDormantSection(int sectionIndex, boolean dormant) {
        if (sectionIndex < 0) {
            return;
        }

        if (dormant) {
            this.maxy$dormantSections.set(sectionIndex);
        } else {
            this.maxy$dormantSections.clear(sectionIndex);
        }
    }

    @Inject(method = "isTicking(Lnet/minecraft/core/BlockPos;)Z", at = @At("HEAD"), cancellable = true)
    private void maxy$gateBlockEntityTicking(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        Level level = ((LevelChunk) (Object) this).getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        if (!runtime.isActive(SectionPos.asLong(pos))) {
            cir.setReturnValue(false);
        }
    }
}
