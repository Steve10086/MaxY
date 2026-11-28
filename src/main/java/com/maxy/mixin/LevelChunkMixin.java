package com.maxy.mixin;

import java.util.function.Consumer;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.network.SectionNetwork;
import com.maxy.section.SectionRuntime;
import com.maxy.section.contract.VanillaCompat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@VanillaCompat
@Mixin(LevelChunk.class)
public abstract class LevelChunkMixin {
    // Diagnostics: vanilla's FULL task body starts here on the main thread.
    // TEMP measurement: the FULL body starts at the LevelChunk constructor of the conversion and ends when the chunk is
    // registered in the level (registerTickContainerInLevel is the last step of the FULL supplier). Remove after.
    @Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V", at = @At("HEAD"))
    private static void maxy$fullBodyBegin(CallbackInfo callbackInfo) {
        com.maxy.section.MaxYMeasure.beginFullBody();
    }

    @Inject(method = "registerTickContainerInLevel(Lnet/minecraft/server/level/ServerLevel;)V", at = @At("RETURN"))
    private void maxy$fullBodyEnd(net.minecraft.server.level.ServerLevel level, CallbackInfo callbackInfo) {
        com.maxy.section.MaxYMeasure.endFullBody();
    }

    @Inject(method = "setFullStatus", at = @At("HEAD"))
    private void maxy$timelineMainStart(java.util.function.Supplier<?> status, CallbackInfo ci) {
        com.maxy.section.MaxYMeasure.fullMainStart(((LevelChunk) (Object) this).getPos().toLong()); // TEMP measurement
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (chunk.getLevel() instanceof ServerLevel level) {
            com.maxy.section.generation.ChunkStatusTimeline.mark(
                    level, chunk.getPos(), com.maxy.section.generation.ChunkStatusTimeline.MAIN_START);
        }
    }

    /**
     * A server chunk with a MaxY runtime starts windowed (ColumnWindow). Each constructor needs its own
     * injection: a bare "<init>" matches only one of them.
     */
    @Inject(method = "<init>(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/ChunkPos;)V", at = @At("RETURN"))
    private void maxy$windowColumnNew(CallbackInfo callbackInfo) {
        maxy$windowColumn();
    }

    @Inject(
            method = "<init>(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/chunk/UpgradeData;Lnet/minecraft/world/ticks/LevelChunkTicks;Lnet/minecraft/world/ticks/LevelChunkTicks;J[Lnet/minecraft/world/level/chunk/LevelChunkSection;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;Lnet/minecraft/world/level/levelgen/blending/BlendingData;)V",
            at = @At("RETURN"))
    private void maxy$windowColumnLoaded(CallbackInfo callbackInfo) {
        maxy$windowColumn();
    }

    @Inject(
            method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V",
            at = @At("RETURN"))
    private void maxy$windowColumnFromProto(CallbackInfo callbackInfo) {
        maxy$windowColumn();
    }

    private void maxy$windowColumn() {
        LevelChunk chunk = (LevelChunk) (Object) this;
        // A vanilla baseline (maxy.forceVanilla) keeps the runtime but not its sections: its chunks stay whole.
        if (chunk.getLevel() instanceof ServerLevel level && Config.p3Enabled() && SectionRuntime.get(level) != null) {
            com.maxy.section.ColumnWindow.enable(chunk);
        }
    }

    @Inject(method = "replaceWithPacketData", at = @At("HEAD"), cancellable = true)
    private void maxy$replaceWithMaskedPacketData(
            FriendlyByteBuf buffer,
            CompoundTag tag,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> outputTagConsumer,
            CallbackInfo callbackInfo) {
        if (!SectionNetwork.hasSectionEntries(tag)) {
            // A vanilla chunk packet: every section of the column (client fog gaps, ReceivedSections).
            com.maxy.network.ReceivedSections.wholeColumn(((LevelChunk) (Object) this).getPos());
            return;
        }

        LevelChunk chunk = (LevelChunk) (Object) this;
        Level level = chunk.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();

        chunk.clearAllBlockEntities();
        this.maxy$readSparseSections(chunk, buffer, tag, sections, biomes);
        com.maxy.network.ReceivedSections.chunkPacket(chunk.getPos(), tag.getBoolean(SectionNetwork.FULL_SNAPSHOT_KEY),
                tag.getIntArray(SectionNetwork.SECTION_INDICES_KEY), tag.getByteArray(SectionNetwork.SECTION_FLAGS_KEY),
                SectionNetwork.SECTION_MASK_LOADED);

        for (Heightmap.Types type : Heightmap.Types.values()) {
            String key = type.getSerializationKey();
            if (tag.contains(key, Tag.TAG_LONG_ARRAY)) {
                chunk.setHeightmap(type, tag.getLongArray(key));
            }
        }

        chunk.initializeLightSources();
        outputTagConsumer.accept((pos, type, nbt) -> {
            BlockEntity blockEntity = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE);
            if (blockEntity != null && nbt != null && blockEntity.getType() == type) {
                blockEntity.handleUpdateTag(nbt, level.registryAccess());
            }
        });
        callbackInfo.cancel();
    }

    private void maxy$readSparseSections(
            LevelChunk chunk,
            FriendlyByteBuf buffer,
            CompoundTag tag,
            LevelChunkSection[] sections,
            Registry<Biome> biomes) {
        int[] indices = tag.getIntArray(SectionNetwork.SECTION_INDICES_KEY);
        byte[] flags = tag.getByteArray(SectionNetwork.SECTION_FLAGS_KEY);
        int[] lengths = tag.getIntArray(SectionNetwork.SECTION_LENGTHS_KEY);
        if (indices.length != flags.length || indices.length != lengths.length) {
            MaxYMod.LOGGER.warn(
                    "MaxY chunk section entry arrays at {} have mismatched lengths: indices={}, flags={}, lengths={}",
                    chunk.getPos(),
                    indices.length,
                    flags.length,
                    lengths.length);
            return;
        }

        for (int entry = 0; entry < indices.length; entry++) {
            int index = indices[entry];
            if (index < 0 || index >= sections.length) {
                MaxYMod.LOGGER.warn(
                        "MaxY chunk section entry at {} references invalid index {}",
                        chunk.getPos(),
                        index);
                continue;
            }

            if ((flags[entry] & SectionNetwork.SECTION_MASK_LOADED) == 0) {
                sections[index] = new LevelChunkSection(biomes);
                continue;
            }

            int length = lengths[entry];
            if (length < 0 || length > buffer.readableBytes()) {
                MaxYMod.LOGGER.warn(
                        "MaxY chunk section {} at {} has invalid length {} ({} readable bytes)",
                        index,
                        chunk.getPos(),
                        length,
                        buffer.readableBytes());
                sections[index] = new LevelChunkSection(biomes);
                continue;
            }

            LevelChunkSection section = new LevelChunkSection(biomes);
            if (length > 0) {
                section.read(new FriendlyByteBuf(buffer.readSlice(length)));
            }
            sections[index] = section;
        }
    }

    @Inject(method = "setBlockEntity", at = @At("TAIL"))
    private void maxy$indexBlockEntity(BlockEntity blockEntity, CallbackInfo callbackInfo) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime != null) {
            runtime.indexBlockEntity(blockEntity.getBlockPos());
        }
    }

    @Inject(method = "removeBlockEntity", at = @At("TAIL"))
    private void maxy$unindexBlockEntity(BlockPos pos, CallbackInfo callbackInfo) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime != null) {
            runtime.unindexBlockEntity(pos);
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

        if (!runtime.isBlockTicking(SectionPos.asLong(pos))) {
            cir.setReturnValue(false);
        }
    }
}
