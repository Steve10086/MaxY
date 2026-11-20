package com.maxy.mixin;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;
import com.maxy.section.contract.ColumnAccessGuard;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkAccess.class)
public abstract class ChunkAccessMixin implements com.maxy.section.generation.NoiseBiomeChunk {
    @org.spongepowered.asm.mixin.Unique
    @javax.annotation.Nullable
    private volatile ServerLevel maxy$noiseBiomeLevel;

    @Override
    public void maxy$useNoiseBiomes(ServerLevel level) {
        this.maxy$noiseBiomeLevel = level;
    }

    @Inject(
            method = "getSections",
            at = @At("HEAD"))
    private void maxy$guardFullSectionsArray(CallbackInfoReturnable<LevelChunkSection[]> cir) {
        ColumnAccessGuard.checkSectionsArray((ChunkAccess) (Object) this, "ChunkAccess.getSections");
    }

    @Inject(
            method = "getNoiseBiome(III)Lnet/minecraft/core/Holder;",
            at = @At("HEAD"))
    private void maxy$ensureNoiseBiomeSection(
            int x, int y, int z, CallbackInfoReturnable<Holder<Biome>> cir) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        if (!((Object) this instanceof LevelChunk chunk)) {
            return;
        }

        Level level = chunk.getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        if (serverLevel.getServer() == null || !serverLevel.getServer().isSameThread()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        int minQuartY = QuartPos.fromBlock(chunk.getMinBuildHeight());
        int maxQuartY = minQuartY + QuartPos.fromBlock(chunk.getHeight()) - 1;
        int clampedY = Mth.clamp(y, minQuartY, maxQuartY);
        long sectionPos = SectionPos.asLong(
                chunk.getPos().x,
                QuartPos.toSection(clampedY),
                chunk.getPos().z);
        if (runtime.isSectionLoaded(sectionPos)) {
            runtime.touchSectionAccess(sectionPos);
            return;
        }

        try {
            runtime.ensureSection(sectionPos, FullSectionStatus.FULL);
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.debug(
                    "MaxY failed to ensure section {} while reading biome at {}, {}, {}",
                    SectionPos.of(sectionPos),
                    x,
                    y,
                    z,
                    exception);
        }
    }

    /**
     * Runs after {@link #maxy$ensureNoiseBiomeSection}. Managed columns skip vanilla's BIOMES
     * step, so a section that is not loaded holds no biomes (a fresh ProtoChunk, a placeholder
     * after unload or reload): its biome comes from the biome source, which is what its section
     * generation fills. A LevelChunk is only answered on the server thread, where the loaded set is
     * read; elsewhere it keeps the section's own value.
     */
    @Inject(
            method = "getNoiseBiome(III)Lnet/minecraft/core/Holder;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$placeholderNoiseBiome(
            int x, int y, int z, CallbackInfoReturnable<Holder<Biome>> cir) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        ServerLevel level = this.maxy$noiseBiomeLevel;
        int minQuartY = QuartPos.fromBlock(self.getMinBuildHeight());
        int clampedY = Mth.clamp(y, minQuartY, minQuartY + QuartPos.fromBlock(self.getHeight()) - 1);
        if (level == null) {
            if (!(self instanceof LevelChunk chunk)
                    || !(chunk.getLevel() instanceof ServerLevel serverLevel)
                    || serverLevel.getServer() == null
                    || !serverLevel.getServer().isSameThread()
                    || !com.maxy.section.generation.SectionWorldgenEntry.ownsBiomes(serverLevel)) {
                return;
            }
            SectionRuntime runtime = SectionRuntime.get(serverLevel);
            if (runtime == null || runtime.isSectionLoaded(SectionPos.asLong(
                    chunk.getPos().x, QuartPos.toSection(clampedY), chunk.getPos().z))) {
                return;
            }
            level = serverLevel;
        }
        cir.setReturnValue(com.maxy.section.generation.SectionWorldgenEntry.noiseBiome(level, x, clampedY, z));
    }

    /**
     * Inside a HeightBand (spawn searches of tiered world types) a loaded column's heightmaps
     * answer for the band, from its column metadata: the runtime heightmaps cover the whole column.
     */
    @Inject(method = "getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I", at = @At("HEAD"), cancellable = true)
    private void maxy$bandHeight(net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z,
            CallbackInfoReturnable<Integer> cir) {
        if (com.maxy.section.generation.HeightBand.current() == null
                || !((Object) this instanceof LevelChunk chunk)
                || !(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }
        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }
        try {
            cir.setReturnValue(runtime.getColumnMetadata(chunk.getPos().toLong()).height(type, x & 15, z & 15));
        } catch (com.maxy.section.generation.ColumnMetadataUnavailableException ignored) {
            // No metadata: the chunk's own heightmap.
        }
    }

    @Inject(
            method = "getHighestFilledSectionIndex()I",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$getHighestFilledSectionIndex(CallbackInfoReturnable<Integer> cir) {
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
    private void maxy$readSection(
            int index, CallbackInfoReturnable<LevelChunkSection> cir) {
        LevelChunkSection[] sections = ((ChunkAccessAccessor) (Object) this).maxy$getSectionsArray();
        if (index < 0 || index >= sections.length) {
            throw new IndexOutOfBoundsException(
                    "Section index " + index + " outside [0, " + sections.length + ")");
        }

        cir.setReturnValue(sections[index]);
    }
}
