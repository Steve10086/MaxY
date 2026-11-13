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
    @Inject(method = "replaceWithPacketData", at = @At("HEAD"), cancellable = true)
    private void maxy$replaceWithMaskedPacketData(
            FriendlyByteBuf buffer,
            CompoundTag tag,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> outputTagConsumer,
            CallbackInfo callbackInfo) {
        boolean sparse = SectionNetwork.hasSectionEntries(tag);
        if (!sparse && !SectionNetwork.hasSectionMask(tag)) {
            return;
        }

        LevelChunk chunk = (LevelChunk) (Object) this;
        Level level = chunk.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();

        chunk.clearAllBlockEntities();

        if (sparse) {
            this.maxy$readSparseSections(chunk, buffer, tag, sections, biomes);
        } else {
            this.maxy$readLegacyMask(buffer, tag, sections, biomes);
        }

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

    private void maxy$readLegacyMask(
            FriendlyByteBuf buffer,
            CompoundTag tag,
            LevelChunkSection[] sections,
            Registry<Biome> biomes) {
        byte[] mask = tag.getByteArray("maxy:section_mask");
        int[] lengths = tag.getIntArray(SectionNetwork.SECTION_LENGTHS_KEY);

        int lengthIndex = 0;
        for (int index = 0; index < sections.length; index++) {
            byte entry = index < mask.length ? mask[index] : 0;
            if ((entry & SectionNetwork.SECTION_MASK_LOADED) == 0) {
                sections[index] = new LevelChunkSection(biomes);
                continue;
            }

            if ((entry & SectionNetwork.SECTION_MASK_CHANGED) == 0) {
                continue;
            }

            if (lengthIndex >= lengths.length) {
                MaxYMod.LOGGER.warn("MaxY legacy chunk section mask has more changed sections than lengths");
                sections[index] = new LevelChunkSection(biomes);
                continue;
            }

            int length = lengths[lengthIndex++];
            if (length < 0 || length > buffer.readableBytes()) {
                MaxYMod.LOGGER.warn("MaxY legacy chunk section has invalid length {}", length);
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
