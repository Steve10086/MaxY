package com.maxy.mixin;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Set;

import com.maxy.Config;
import com.maxy.network.SectionNetwork;
import com.maxy.section.SectionRuntime;

import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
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
    private void maxy$maskSections(LevelChunk chunk, CallbackInfo callbackInfo) {
        Level level = chunk.getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()
                || !Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        BitSet loadedSections = runtime.snapshotLoadedSections(chunk);
        Set<Integer> changedSections = SectionNetwork.changedSectionIndices();
        boolean fullSnapshot = changedSections == null;
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        int sectionCount = chunk.getSectionsCount();
        byte[] mask = new byte[sectionCount];
        int[] lengths = new int[loadedSections.cardinality()];
        int changedCount = 0;
        FriendlyByteBuf partialBuffer = new FriendlyByteBuf(Unpooled.buffer());

        for (int index = 0; index < sectionCount; index++) {
            if (!loadedSections.get(index)) {
                continue;
            }

            boolean changed = fullSnapshot || changedSections.contains(index);
            mask[index] = (byte) (SectionNetwork.SECTION_MASK_LOADED
                    | (changed ? SectionNetwork.SECTION_MASK_CHANGED : 0));
            if (!changed) {
                continue;
            }

            LevelChunkSection section = index < sections.length ? sections[index] : null;
            if (section == null) {
                lengths[changedCount++] = 0;
                continue;
            }

            int start = partialBuffer.writerIndex();
            section.write(partialBuffer);
            lengths[changedCount++] = partialBuffer.writerIndex() - start;
        }

        byte[] sectionData = new byte[partialBuffer.readableBytes()];
        partialBuffer.readBytes(sectionData);
        this.buffer = sectionData;
        this.heightmaps.putByteArray(SectionNetwork.SECTION_MASK_KEY, mask);
        this.heightmaps.putIntArray(
                SectionNetwork.SECTION_LENGTHS_KEY,
                changedCount == lengths.length ? lengths : Arrays.copyOf(lengths, changedCount));
    }

    @Redirect(
            method = "calculateChunkSize",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$calculateChunkSize(LevelChunk chunk) {
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }

    @Redirect(
            method = "extractChunkData",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$extractChunkData(LevelChunk chunk) {
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
    }
}
