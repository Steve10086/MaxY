package com.maxy.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionTable;
import com.maxy.section.contract.ColumnAccessGuard;
import com.maxy.section.generation.SectionWorldgenEntry;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.BlockPos;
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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A server chunk of a MaxY level keeps its sections in a {@link SectionTable} by section Y instead of vanilla's
 * per-height array ({@link ColumnSections}). The array and the post-processing array are built with length 0, every
 * vanilla reader of them is redirected here or in its own mixin, and the section indexes stay vanilla's
 * ({@code Y - minSection}).
 */
@Mixin(ChunkAccess.class)
public abstract class ChunkAccessMixin implements com.maxy.section.generation.NoiseBiomeChunk, ColumnSections.Host {
    @org.spongepowered.asm.mixin.Unique
    @javax.annotation.Nullable
    private volatile ServerLevel maxy$noiseBiomeLevel;

    /** The sections of a sparse chunk by Y; null for a dense chunk. */
    @org.spongepowered.asm.mixin.Unique
    @javax.annotation.Nullable
    private SectionTable maxy$table;

    /** Post-processing lists of a sparse chunk by section Y. */
    @org.spongepowered.asm.mixin.Unique
    @javax.annotation.Nullable
    private Int2ObjectOpenHashMap<ShortList> maxy$post;

    @org.spongepowered.asm.mixin.Shadow
    @org.spongepowered.asm.mixin.Final
    private net.minecraft.world.level.LevelHeightAccessor levelHeightAccessor;

    /** The length of the section array: 0 for a sparse chunk (and an imposter, which answers from the chunk it wraps). */
    @org.spongepowered.asm.mixin.injection.Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/LevelHeightAccessor;getSectionsCount()I", ordinal = 0))
    private int maxy$sectionsLength(net.minecraft.world.level.LevelHeightAccessor accessor) {
        if (!ColumnSections.sparseFor(accessor)) {
            return accessor.getSectionsCount();
        }
        if (!((Object) this instanceof ImposterProtoChunk)) {
            this.maxy$table = new SectionTable();
            this.maxy$post = new Int2ObjectOpenHashMap<>();
        }
        return 0;
    }

    @org.spongepowered.asm.mixin.injection.Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/LevelHeightAccessor;getSectionsCount()I", ordinal = 1))
    private int maxy$postProcessingLength(net.minecraft.world.level.LevelHeightAccessor accessor) {
        return ColumnSections.sparseFor(accessor) ? 0 : accessor.getSectionsCount();
    }

    /** The "array length differs" warning is for dense chunks: a sparse one takes the given sections below. */
    @WrapOperation(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Lorg/slf4j/Logger;warn(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V"))
    private void maxy$quietLengthMismatch(org.slf4j.Logger logger, String message, Object given, Object expected, Operation<Void> original) {
        if (this.maxy$table == null && !ColumnSections.sparseFor(this.levelHeightAccessor)) {
            original.call(logger, message, given, expected);
        }
    }

    /** Sections handed to a sparse chunk's constructor (a chunk read from disk) go into its table. */
    @Inject(method = "<init>", at = @At("RETURN"))
    private void maxy$takeGivenSections(CallbackInfo callbackInfo, @Local(argsOnly = true) LevelChunkSection[] given) {
        if (this.maxy$table != null && given != null) {
            int minSection = this.levelHeightAccessor.getMinSection();
            for (int index = 0; index < given.length; index++) {
                if (given[index] != null) {
                    this.maxy$table.put(minSection + index, given[index]);
                }
            }
        }
    }

    @Override
    @javax.annotation.Nullable
    public SectionTable maxy$table() {
        return this.maxy$table;
    }

    @Override
    @javax.annotation.Nullable
    public Int2ObjectOpenHashMap<ShortList> maxy$postProcessing() {
        return this.maxy$post;
    }

    @Override
    public net.minecraft.world.level.LevelHeightAccessor maxy$heightAccessor() {
        return this.levelHeightAccessor;
    }

    @Override
    public void maxy$useNoiseBiomes(ServerLevel level) {
        this.maxy$noiseBiomeLevel = level;
    }

    /** A sparse chunk keeps post-processing marks by section Y (the base method indexes the array it does not have). */
    @Inject(method = "addPackedPostProcess", at = @At("HEAD"), cancellable = true)
    private void maxy$addPackedSparse(short packed, int index, CallbackInfo callbackInfo) {
        if (this.maxy$post == null) {
            return;
        }

        ChunkAccess self = (ChunkAccess) (Object) this;
        if (index >= 0 && index < self.getSectionsCount()) {
            synchronized (this.maxy$post) {
                this.maxy$post.computeIfAbsent(self.getSectionYFromSectionIndex(index), y -> new it.unimi.dsi.fastutil.shorts.ShortArrayList()).add(packed);
            }
        }
        callbackInfo.cancel();
    }

    @Inject(
            method = "getSections",
            at = @At("HEAD"))
    private void maxy$guardFullSectionsArray(CallbackInfoReturnable<LevelChunkSection[]> cir) {
        ColumnAccessGuard.checkSectionsArray((ChunkAccess) (Object) this, "ChunkAccess.getSections");
    }

    /**
     * Light sources are found by walking every section (vanilla's findBlocks). A sparse chunk walks the sections it
     * holds; air emits no light, so an air-only one is skipped. The test per block is the same as vanilla's.
     */
    @Inject(method = "findBlockLightSources(Ljava/util/function/BiConsumer;)V", at = @At("HEAD"), cancellable = true)
    private void maxy$lightSourcesInHeldSections(
            java.util.function.BiConsumer<BlockPos, BlockState> consumer, CallbackInfo callbackInfo) {
        ChunkAccess self = ColumnSections.owner((ChunkAccess) (Object) this);
        if (!ColumnSections.isSparse(self)) {
            return;
        }

        ColumnSections.forEach(self,
                (sectionY, section) -> ColumnSections.lightSources(self, sectionY, section, consumer));
        callbackInfo.cancel();
    }

    /**
     * Vanilla fills the biomes of every section of the level's height, creating each one. A sparse chunk that vanilla
     * code generates (Distant Horizons) takes the generator's noise range only: elsewhere biome queries are answered
     * by the biome source. Loaded chunks (/fillbiome) are left as they are.
     */
    @Inject(method = "fillBiomesFromNoise", at = @At("HEAD"), cancellable = true)
    private void maxy$biomesInNoiseRange(net.minecraft.world.level.biome.BiomeResolver resolver,
            net.minecraft.world.level.biome.Climate.Sampler sampler, CallbackInfo callbackInfo) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        if (this.maxy$table == null
                || !((Object) this instanceof net.minecraft.world.level.chunk.ProtoChunk)
                || !(this.levelHeightAccessor instanceof ServerLevel level)
                || !(level.getChunkSource().getGenerator()
                        instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise)) {
            return;
        }

        net.minecraft.world.level.levelgen.NoiseSettings settings = noise.generatorSettings().value().noiseSettings();
        int first = Math.max(self.getMinSection(), SectionPos.blockToSectionCoord(settings.minY()));
        int end = Math.min(self.getMaxSection(), SectionPos.blockToSectionCoord(settings.minY() + settings.height() - 1) + 1);
        int quartX = QuartPos.fromBlock(self.getPos().getMinBlockX());
        int quartZ = QuartPos.fromBlock(self.getPos().getMinBlockZ());
        for (int sectionY = first; sectionY < end; sectionY++) {
            self.getSection(self.getSectionIndexFromSectionY(sectionY))
                    .fillBiomesFromNoise(resolver, sampler, quartX, QuartPos.fromSection(sectionY), quartZ);
        }
        callbackInfo.cancel();
    }

    /** A sparse chunk has no section to test at a Y it holds none: that space is empty. */
    @Inject(method = "isSectionEmpty(I)Z", at = @At("HEAD"), cancellable = true)
    private void maxy$isSectionEmpty(int sectionY, CallbackInfoReturnable<Boolean> cir) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        if (ColumnSections.isSparse(self)) {
            LevelChunkSection section = ColumnSections.peek(self, sectionY);
            cir.setReturnValue(section == null || section.hasOnlyAir());
        }
    }

    @Inject(method = "isYSpaceEmpty(II)Z", at = @At("HEAD"), cancellable = true)
    private void maxy$isYSpaceEmpty(int minY, int maxY, CallbackInfoReturnable<Boolean> cir) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        if (!ColumnSections.isSparse(self)) {
            return;
        }

        int from = SectionPos.blockToSectionCoord(Math.max(minY, self.getMinBuildHeight()));
        int to = SectionPos.blockToSectionCoord(Math.min(maxY, self.getMaxBuildHeight() - 1));
        boolean[] empty = {true};
        ColumnSections.forEach(self, (sectionY, section) -> {
            if (sectionY >= from && sectionY <= to && !section.hasOnlyAir()) {
                empty[0] = false;
            }
        });
        cir.setReturnValue(empty[0]);
    }

    /** Vanilla's findBlocks reads every section of the column: a sparse chunk reads the ones it holds. */
    @Inject(
            method = "findBlocks(Ljava/util/function/Predicate;Ljava/util/function/BiPredicate;Ljava/util/function/BiConsumer;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$findBlocksInHeldSections(
            java.util.function.Predicate<BlockState> coarse,
            java.util.function.BiPredicate<BlockState, BlockPos> fine,
            java.util.function.BiConsumer<BlockPos, BlockState> consumer,
            CallbackInfo callbackInfo) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        if (!ColumnSections.isSparse(self)) {
            return;
        }

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        ColumnSections.forEach(self, (sectionY, section) -> {
            if (!section.maybeHas(coarse)) {
                return;
            }
            BlockPos origin = SectionPos.of(self.getPos(), sectionY).origin();
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        pos.setWithOffset(origin, x, y, z);
                        if (fine.test(state, pos)) {
                            consumer.accept(pos, state);
                        }
                    }
                }
            }
        });
        callbackInfo.cancel();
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
     * read; elsewhere it keeps the section's own value. A sparse chunk reads the section it holds, and a section it
     * holds none of comes from the biome source (vanilla would index the array it does not have).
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
        int sectionY = QuartPos.toSection(clampedY);
        if (level == null) {
            if (self instanceof LevelChunk chunk
                    && chunk.getLevel() instanceof ServerLevel serverLevel
                    && serverLevel.getServer() != null
                    && serverLevel.getServer().isSameThread()
                    && com.maxy.section.generation.SectionWorldgenEntry.ownsBiomes(serverLevel)) {
                SectionRuntime runtime = SectionRuntime.get(serverLevel);
                if (runtime != null && !runtime.isSectionLoaded(SectionPos.asLong(
                        chunk.getPos().x, sectionY, chunk.getPos().z))) {
                    level = serverLevel;
                }
            }
            if (level == null) {
                if (this.maxy$table == null) {
                    return;
                }
                LevelChunkSection section = this.maxy$table.get(sectionY);
                if (section != null) {
                    cir.setReturnValue(section.getNoiseBiome(x & 3, clampedY & 3, z & 3));
                    return;
                }
                if (this.levelHeightAccessor instanceof ServerLevel heightLevel) {
                    level = heightLevel;
                } else if (this.levelHeightAccessor instanceof LevelChunk wrapped && wrapped.getLevel() instanceof ServerLevel wrappedLevel) {
                    level = wrappedLevel;
                } else {
                    // A sparse client chunk holds none there: the section is not loaded (default biome, no allocation).
                    cir.setReturnValue(ColumnSections.readOnlySection(self, sectionY - self.getMinSection())
                            .getNoiseBiome(x & 3, clampedY & 3, z & 3));
                    return;
                }
            }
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
        ChunkAccess owner = ColumnSections.owner((ChunkAccess) (Object) this);
        SectionTable table = ((ColumnSections.Host) owner).maxy$table();
        if (table == null) {
            return;
        }

        int sectionY = table.highestMatching(section -> !section.hasOnlyAir());
        cir.setReturnValue(sectionY == Integer.MIN_VALUE ? -1 : sectionY - owner.getMinSection());
    }

    /**
     * The section at a vanilla index. A sparse chunk holds sections only where something put them: a caller that
     * asks for one it holds none of (a write is coming) gets a new empty one, as every slot of a vanilla array holds.
     * Callers that only read use {@link ColumnSections#peek} and never allocate.
     */
    @Inject(
            method = "getSection(I)Lnet/minecraft/world/level/chunk/LevelChunkSection;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$readSection(
            int index, CallbackInfoReturnable<LevelChunkSection> cir) {
        ChunkAccess owner = ColumnSections.owner((ChunkAccess) (Object) this);
        if (((ColumnSections.Host) owner).maxy$table() == null) {
            return;
        }

        if (index < 0 || index >= owner.getSectionsCount()) {
            throw new IndexOutOfBoundsException("Section index " + index + " outside [0, " + owner.getSectionsCount() + ")");
        }
        cir.setReturnValue(ColumnSections.require(owner, owner.getSectionYFromSectionIndex(index)));
    }
}
