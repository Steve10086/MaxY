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
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.beginFullBody();
        }
    }

    @Inject(method = "registerTickContainerInLevel(Lnet/minecraft/server/level/ServerLevel;)V", at = @At("RETURN"))
    private void maxy$fullBodyEnd(net.minecraft.server.level.ServerLevel level, CallbackInfo callbackInfo) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.endFullBody();
        }
    }

    @Inject(method = "setFullStatus", at = @At("HEAD"))
    private void maxy$timelineMainStart(java.util.function.Supplier<?> status, CallbackInfo ci) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.fullMainStart(((LevelChunk) (Object) this).getPos().toLong()); // TEMP measurement
        }
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (chunk.getLevel() instanceof ServerLevel level) {
            com.maxy.section.generation.ChunkStatusTimeline.mark(
                    level, chunk.getPos(), com.maxy.section.generation.ChunkStatusTimeline.MAIN_START);
        }
    }

    /**
     * The chunk promoted from a ProtoChunk takes the proto's sections and post-processing lists: a sparse chunk's
     * constructor sees the proto's empty arrays, the sections are in its table.
     */
    @Inject(
            method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V",
            at = @At("RETURN"))
    private void maxy$takeProtoSections(ServerLevel level, net.minecraft.world.level.chunk.ProtoChunk proto,
            LevelChunk.PostLoadProcessor postLoad, CallbackInfo callbackInfo) {
        com.maxy.section.ColumnSections.Host self = (com.maxy.section.ColumnSections.Host) this;
        com.maxy.section.ColumnSections.Host source = (com.maxy.section.ColumnSections.Host) proto;
        if (self.maxy$table() != null && source.maxy$table() != null) {
            self.maxy$table().putAll(source.maxy$table());
            self.maxy$postProcessing().putAll(source.maxy$postProcessing());
        }
    }

    /** A sparse chunk's post-processing lists are in its map, which vanilla's loop over the (empty) array never sees. */
    @Inject(method = "postProcessGeneration", at = @At("HEAD"))
    private void maxy$postProcessSparse(CallbackInfo callbackInfo) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<it.unimi.dsi.fastutil.shorts.ShortList> map =
                ((com.maxy.section.ColumnSections.Host) this).maxy$postProcessing();
        if (map == null || map.isEmpty()) {
            return;
        }

        it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<it.unimi.dsi.fastutil.shorts.ShortList> pending;
        synchronized (map) {
            pending = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(map);
            map.clear();
        }
        pending.int2ObjectEntrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).forEach(entry -> {
            for (Short packed : entry.getValue()) {
                BlockPos pos = net.minecraft.world.level.chunk.ProtoChunk.unpackOffsetCoordinates(packed, entry.getIntKey(), chunk.getPos());
                net.minecraft.world.level.block.state.BlockState state = chunk.getBlockState(pos);
                net.minecraft.world.level.material.FluidState fluid = state.getFluidState();
                if (!fluid.isEmpty()) {
                    fluid.tick(chunk.getLevel(), pos);
                }

                if (!(state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock)) {
                    chunk.getLevel().setBlock(pos,
                            net.minecraft.world.level.block.Block.updateFromNeighbourShapes(state, chunk.getLevel(), pos), 20);
                }
            }
        });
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
            if (com.maxy.section.ColumnSections.isSparse((LevelChunk) (Object) this)) {
                // The buffer holds every section of the column; vanilla's loop over the (empty) array would skip them.
                com.maxy.client.ClientSparse.readVanillaSections((LevelChunk) (Object) this, buffer);
            }
            return;
        }

        LevelChunk chunk = (LevelChunk) (Object) this;
        Level level = chunk.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        chunk.clearAllBlockEntities();
        this.maxy$readSparseSections(chunk, buffer, tag, biomes);
        com.maxy.network.ReceivedSections.chunkPacket(chunk.getPos(), tag.getBoolean(SectionNetwork.FULL_SNAPSHOT_KEY),
                tag.getIntArray(SectionNetwork.SECTION_INDICES_KEY), tag.getByteArray(SectionNetwork.SECTION_FLAGS_KEY),
                SectionNetwork.SECTION_MASK_LOADED);
        com.maxy.network.ReceivedSections.declare(chunk.getPos(), tag.getLongArray(SectionNetwork.SURFACE_SECTIONS_KEY),
                tag.getLongArray(SectionNetwork.AIR_SECTIONS_KEY));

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
            if (index < 0 || index >= chunk.getSectionsCount()) {
                MaxYMod.LOGGER.warn(
                        "MaxY chunk section entry at {} references invalid index {}",
                        chunk.getPos(),
                        index);
                continue;
            }

            if ((flags[entry] & SectionNetwork.SECTION_MASK_LOADED) == 0) {
                if (com.maxy.section.ColumnSections.isSparse(chunk)) {
                    // Not loaded: a sparse chunk holds nothing there (it reads as air, like an empty section).
                    com.maxy.section.ColumnSections.release(chunk, chunk.getSectionYFromSectionIndex(index));
                    if (chunk.getLevel().isClientSide) {
                        // The renderer meshes what changed (a chunk packet re-meshes the sections it holds).
                        com.maxy.client.ClientSparse.sectionReleased(chunk, chunk.getSectionYFromSectionIndex(index));
                    }
                } else {
                    com.maxy.section.ColumnSections.install(chunk, chunk.getSectionYFromSectionIndex(index), new LevelChunkSection(biomes));
                }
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
                com.maxy.section.ColumnSections.install(chunk, chunk.getSectionYFromSectionIndex(index), new LevelChunkSection(biomes));
                continue;
            }

            LevelChunkSection section = new LevelChunkSection(biomes);
            if (length > 0) {
                section.read(new FriendlyByteBuf(buffer.readSlice(length)));
            }
            com.maxy.section.ColumnSections.install(chunk, chunk.getSectionYFromSectionIndex(index), section);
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
