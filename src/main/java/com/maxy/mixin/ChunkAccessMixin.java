package com.maxy.mixin;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkAccess.class)
public abstract class ChunkAccessMixin {
    @Inject(
            method = "getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;",
            at = @At("HEAD"))
    private void maxy$enterGetSectionsCompatMode(CallbackInfoReturnable<LevelChunkSection[]> cir) {
        if (!Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            return;
        }

        if (SectionRuntime.isInternalSectionsAccess()) {
            return;
        }

        if (!((Object) this instanceof LevelChunk chunk)) {
            return;
        }

        Level level = chunk.getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime != null) {
            runtime.enterCompatMode(chunk);
        }
    }

    @Inject(
            method = "getHighestFilledSectionIndex()I",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$getHighestFilledSectionIndexWithoutCompat(CallbackInfoReturnable<Integer> cir) {
        LevelChunkSection[] sections;
        if ((Object) this instanceof ImposterProtoChunk imposter) {
            sections = ((ChunkAccessAccessor) imposter.getWrapped()).maxy$getSectionsArray();
        } else {
            sections = ((ChunkAccessAccessor) (Object) this).maxy$getSectionsArray();
        }

        for (int index = sections.length - 1; index >= 0; index--) {
            LevelChunkSection section = sections[index];
            if (section != null && !section.hasOnlyAir()) {
                cir.setReturnValue(index);
                return;
            }
        }

        cir.setReturnValue(-1);
    }

    @Inject(
            method = "getSection(I)Lnet/minecraft/world/level/chunk/LevelChunkSection;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$readSectionWithoutCompat(
            int index, CallbackInfoReturnable<LevelChunkSection> cir) {
        if (!Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            return;
        }

        LevelChunkSection[] sections = ((ChunkAccessAccessor) (Object) this).maxy$getSectionsArray();
        if (index < 0 || index >= sections.length) {
            throw new IndexOutOfBoundsException(
                    "Section index " + index + " outside [0, " + sections.length + ")");
        }

        cir.setReturnValue(sections[index]);
    }
}
