package com.maxy.network;

import java.util.ArrayList;
import java.util.List;

import com.maxy.MaxYMod;

import io.netty.buffer.Unpooled;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;

public record SectionUpdatePayload(
        long sectionPos,
        byte[] sectionData,
        byte[] blockLight,
        byte[] skyLight,
        List<CompoundTag> blockEntities) implements CustomPacketPayload {
    private static final int MAX_SECTION_DATA_BYTES = 2097152;
    private static final int MAX_BLOCK_ENTITIES = 65536;
    public static final int MAX_LIGHT_BYTES = DataLayer.SIZE;

    public static final CustomPacketPayload.Type<SectionUpdatePayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "section_update"));

    public static final StreamCodec<FriendlyByteBuf, SectionUpdatePayload> STREAM_CODEC = StreamCodec.of(
            SectionUpdatePayload::write,
            SectionUpdatePayload::read);

    public SectionUpdatePayload {
        sectionData = sectionData == null ? new byte[0] : sectionData.clone();
        blockLight = cloneLight(blockLight, "block");
        skyLight = cloneLight(skyLight, "sky");
        blockEntities = blockEntities == null ? List.of() : List.copyOf(blockEntities);
    }

    private static byte[] cloneLight(byte[] data, String layer) {
        if (data == null || data.length == 0) {
            return new byte[0];
        }

        if (data.length != MAX_LIGHT_BYTES) {
            throw new IllegalArgumentException(
                    "Invalid " + layer + " light length " + data.length + " (expected 0 or " + MAX_LIGHT_BYTES + ")");
        }

        return data.clone();
    }

    @Override
    public CustomPacketPayload.Type<SectionUpdatePayload> type() {
        return TYPE;
    }

    private static void write(FriendlyByteBuf buffer, SectionUpdatePayload payload) {
        buffer.writeLong(payload.sectionPos);
        buffer.writeVarInt(payload.sectionData.length);
        buffer.writeBytes(payload.sectionData);
        buffer.writeVarInt(payload.blockLight.length);
        buffer.writeBytes(payload.blockLight);
        buffer.writeVarInt(payload.skyLight.length);
        buffer.writeBytes(payload.skyLight);
        buffer.writeVarInt(payload.blockEntities.size());
        for (CompoundTag tag : payload.blockEntities) {
            buffer.writeNbt(tag);
        }
    }

    private static SectionUpdatePayload read(FriendlyByteBuf buffer) {
        long sectionPos = buffer.readLong();
        int length = buffer.readVarInt();
        if (length < 0 || length > MAX_SECTION_DATA_BYTES) {
            throw new IllegalArgumentException("Invalid section payload length " + length);
        }

        byte[] sectionData = new byte[length];
        buffer.readBytes(sectionData);

        byte[] blockLight = readLight(buffer, "block");
        byte[] skyLight = readLight(buffer, "sky");

        int blockEntityCount = buffer.readVarInt();
        if (blockEntityCount < 0 || blockEntityCount > MAX_BLOCK_ENTITIES) {
            throw new IllegalArgumentException("Invalid block entity count " + blockEntityCount);
        }

        List<CompoundTag> blockEntities = new ArrayList<>(blockEntityCount);
        for (int index = 0; index < blockEntityCount; index++) {
            CompoundTag tag = buffer.readNbt();
            if (tag != null) {
                blockEntities.add(tag);
            }
        }

        return new SectionUpdatePayload(sectionPos, sectionData, blockLight, skyLight, blockEntities);
    }

    private static byte[] readLight(FriendlyByteBuf buffer, String layer) {
        int length = buffer.readVarInt();
        if (length < 0 || length > MAX_LIGHT_BYTES) {
            throw new IllegalArgumentException("Invalid " + layer + " light length " + length);
        }

        byte[] data = new byte[length];
        buffer.readBytes(data);
        return data;
    }

    public static byte[] encodeSection(LevelChunkSection section) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        section.write(buffer);
        byte[] data = new byte[buffer.readableBytes()];
        buffer.readBytes(data);
        return data;
    }

    public static LevelChunkSection decodeSection(byte[] data, Registry<Biome> biomes) {
        LevelChunkSection section = new LevelChunkSection(biomes);
        if (data.length > 0) {
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
            section.read(buffer);
        }
        return section;
    }
}
