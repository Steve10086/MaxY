package com.maxy.mixin;

import com.maxy.section.SectionLightStorageAccess;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LayerLightSectionStorage.class)
public abstract class LayerLightSectionStorageMixin implements SectionLightStorageAccess {
    @Shadow
    @Final
    private LongSet toRemove;

    @Shadow
    @Final
    protected LongSet changedSections;

    @Shadow
    @Final
    protected DataLayerStorageMap<?> updatingSectionData;

    @Shadow
    @Final
    private Long2ObjectMap<DataLayer> queuedSections;

    @Shadow
    protected volatile boolean hasInconsistencies;

    @Shadow
    protected abstract DataLayer getDataLayer(long sectionPos, boolean cached);

    @Inject(method = "getStoredLevel", at = @At("HEAD"), cancellable = true)
    private void maxy$guardMissingDataLayer(long levelPos, CallbackInfoReturnable<Integer> cir) {
        long sectionPos = SectionPos.blockToSection(levelPos);
        if (this.getDataLayer(sectionPos, true) == null) {
            cir.setReturnValue(0);
        }
    }

    @Inject(method = "setStoredLevel", at = @At("HEAD"), cancellable = true)
    private void maxy$guardMissingDataLayerWrite(long levelPos, int lightLevel, CallbackInfo ci) {
        long sectionPos = SectionPos.blockToSection(levelPos);
        if (this.getDataLayer(sectionPos, true) == null) {
            ci.cancel();
        }
    }

    @Shadow
    protected abstract void updateSectionStatus(long sectionPos, boolean isEmpty);

    @Shadow
    protected abstract void markSectionAndNeighborsAsAffected(long sectionPos);

    @Shadow
    protected abstract boolean storingLightForSection(long sectionPos);

    @Shadow
    protected abstract DataLayer createDataLayer(long sectionPos);

    @Inject(method = "updateSectionStatus", at = @At("TAIL"))
    private void maxy$restoreLayerWhenNonEmpty(long sectionPos, boolean isEmpty, CallbackInfo ci) {
        if (isEmpty) {
            return;
        }

        this.toRemove.remove(sectionPos);
        if (!this.storingLightForSection(sectionPos)) {
            this.updatingSectionData.setLayer(sectionPos, this.createDataLayer(sectionPos));
            this.changedSections.add(sectionPos);
            this.hasInconsistencies = true;
            this.markSectionAndNeighborsAsAffected(sectionPos);
        }
    }

    @Override
    public void maxy$disableSection(long sectionPos) {
        this.updateSectionStatus(sectionPos, true);
        this.toRemove.add(sectionPos);
        this.hasInconsistencies = true;
        this.markSectionAndNeighborsAsAffected(sectionPos);
    }

    @Override
    public void maxy$enableSection(long sectionPos) {
        this.toRemove.remove(sectionPos);
        if (!this.storingLightForSection(sectionPos)) {
            this.updatingSectionData.setLayer(sectionPos, this.createDataLayer(sectionPos));
            this.changedSections.add(sectionPos);
            this.hasInconsistencies = true;
            this.markSectionAndNeighborsAsAffected(sectionPos);
        }
    }

    @Override
    public void maxy$resetSectionData(long sectionPos, boolean keepData) {
        this.queuedSections.remove(sectionPos);
        if (keepData) {
            this.toRemove.remove(sectionPos);
            this.updateSectionStatus(sectionPos, false);
            this.updatingSectionData.setLayer(sectionPos, new DataLayer());
            this.changedSections.add(sectionPos);
        } else {
            this.updateSectionStatus(sectionPos, true);
            this.toRemove.add(sectionPos);
        }

        this.hasInconsistencies = true;
        this.markSectionAndNeighborsAsAffected(sectionPos);
    }
}
