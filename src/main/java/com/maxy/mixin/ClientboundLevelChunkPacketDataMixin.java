package com.maxy.mixin;

import java.util.BitSet;
import java.util.Map;
import java.util.Set;

import com.maxy.Config;
import com.maxy.network.SectionNetwork;
import com.maxy.section.SectionRuntime;
import com.maxy.section.contract.VanillaCompat;

import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@VanillaCompat
@Mixin(ClientboundLevelChunkPacketData.class)
public abstract class ClientboundLevelChunkPacketDataMixin {
    @Shadow
    @Final
    @Mutable
    private byte[] buffer;

    @Shadow
    @Final
    private CompoundTag heightmaps;

    @Inject(method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At("TAIL"))
    private void maxy$sparseSectionData(LevelChunk chunk, CallbackInfo callbackInfo) {
        Level level = chunk.getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()
                || !Config.p3Enabled()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        BitSet loadedSections = runtime.snapshotLoadedSections(chunk);
        Set<Integer> changedSections = SectionNetwork.changedSectionIndices();
        boolean fullSnapshot = SectionNetwork.isFullSnapshot() || changedSections == null;

        IntArrayList indices = new IntArrayList();
        ByteArrayList flags = new ByteArrayList();
        IntArrayList lengths = new IntArrayList();
        FriendlyByteBuf partialBuffer = new FriendlyByteBuf(Unpooled.buffer());

        for (int index = loadedSections.nextSetBit(0);
                index >= 0;
                index = loadedSections.nextSetBit(index + 1)) {
            if (!fullSnapshot && !changedSections.contains(index)) {
                continue;
            }

            LevelChunkSection section = com.maxy.section.ColumnSections.peek(chunk, chunk.getSectionYFromSectionIndex(index));
            int start = partialBuffer.writerIndex();
            if (section != null) {
                section.write(partialBuffer);
            }
            indices.add(index);
            flags.add(SectionNetwork.SECTION_MASK_LOADED);
            lengths.add(partialBuffer.writerIndex() - start);
        }

        if (!fullSnapshot) {
            for (int index : changedSections) {
                if (loadedSections.get(index)) {
                    continue;
                }

                indices.add(index);
                flags.add((byte) 0);
                lengths.add(0);
            }
        }

        byte[] sectionData = new byte[partialBuffer.readableBytes()];
        partialBuffer.readBytes(sectionData);
        this.buffer = sectionData;
        this.heightmaps.putIntArray(SectionNetwork.SECTION_INDICES_KEY, indices.toIntArray());
        this.heightmaps.putByteArray(SectionNetwork.SECTION_FLAGS_KEY, flags.toByteArray());
        this.heightmaps.putIntArray(SectionNetwork.SECTION_LENGTHS_KEY, lengths.toIntArray());
        this.heightmaps.putBoolean(SectionNetwork.FULL_SNAPSHOT_KEY, fullSnapshot);
        com.maxy.section.FarRingSections.Column column = runtime.declaredColumn(chunk);
        this.heightmaps.putLongArray(SectionNetwork.SURFACE_SECTIONS_KEY,
                SectionNetwork.sectionBits(column.surface(), chunk.getMinSection(), chunk.getSectionsCount()));
        this.heightmaps.putLongArray(SectionNetwork.AIR_SECTIONS_KEY,
                SectionNetwork.sectionBits(column.air(), chunk.getMinSection(), chunk.getSectionsCount()));
    }

    @Redirect(
            method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getBlockEntities()Ljava/util/Map;"))
    private static Map<BlockPos, BlockEntity> maxy$loadedBlockEntities(LevelChunk chunk) {
        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)
                || !Config.SECTION_NETWORK_SYNC_ENABLED.get()
                || !Config.p3Enabled()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            return chunk.getBlockEntities();
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        return runtime == null ? chunk.getBlockEntities() : runtime.blockEntitiesInLoadedSections(chunk);
    }

    private static final LevelChunkSection[] EMPTY_SECTIONS = new LevelChunkSection[0];

    @Redirect(
            method = "calculateChunkSize",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$calculateChunkSize(LevelChunk chunk) {
        if (!maxy$sparsePacketsEnabled()) {
            return com.maxy.section.ColumnSections.denseSnapshot(chunk);
        }
        return EMPTY_SECTIONS;
    }

    @Redirect(
            method = "extractChunkData",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$extractChunkData(LevelChunk chunk) {
        if (!maxy$sparsePacketsEnabled()) {
            return com.maxy.section.ColumnSections.denseSnapshot(chunk);
        }
        return EMPTY_SECTIONS;
    }

    private static boolean maxy$sparsePacketsEnabled() {
        return Config.SECTION_NETWORK_SYNC_ENABLED.get()
                && Config.p3Enabled()
                && Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get();
    }
}
