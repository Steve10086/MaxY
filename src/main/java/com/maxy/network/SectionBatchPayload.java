package com.maxy.network;

import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * Server to client: section updates of columns the client already has, batched per player per
 * network flush. Unlike a chunk packet it carries only the changed sections (blocks, biomes, block
 * entities, their own light layers) and the column's heightmaps; the client replaces those
 * sections and re-meshes only them and their neighbours (SectionBatchClient). Light changes the
 * update causes elsewhere arrive as vanilla's light update packets.
 *
 * <p>Format: varint column count, then per column: chunk x, z; heightmaps (count, then type id and
 * long array); sections (count, then section y, flags, section bytes if loaded, sky and block
 * layers if present); block entities of those sections (count, then pos, type id, update tag).</p>
 */
public record SectionBatchPayload(byte[] data) implements CustomPacketPayload {
    public static final Type<SectionBatchPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "section_batch"));
    public static final StreamCodec<ByteBuf, SectionBatchPayload> CODEC =
            ByteBufCodecs.byteArray(Integer.MAX_VALUE).map(SectionBatchPayload::new, SectionBatchPayload::data);

    public static final byte LOADED = 1;
    public static final byte SKY = 2;
    public static final byte SKY_EMPTY = 4;
    public static final byte BLOCK = 8;
    public static final byte BLOCK_EMPTY = 16;
    /** A batch is sent once it reaches this size (custom payloads stay well under 1 MiB). */
    private static final int MAX_BATCH_BYTES = 768 * 1024;

    /** Per player: the columns of the flush in progress. */
    private static final Map<ServerPlayer, Batch> BATCHES = new IdentityHashMap<>();

    private static final class Batch {
        final FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        int columns;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(TYPE, CODEC,
                (payload, context) -> com.maxy.client.SectionBatchClient.apply(payload.data()));
    }

    public static boolean supports(ServerPlayer player) {
        return PlayerChannels.hasChannel(player, TYPE);
    }

    /** Queues {@code changed} (section positions of {@code chunk}) for {@code players}' batches. */
    public static void queue(ServerLevel level, LevelChunk chunk, Set<Long> changed, List<ServerPlayer> players) {
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null || players.isEmpty()) {
            return;
        }
        byte[] column = encodeColumn(level, runtime, chunk, changed);
        for (ServerPlayer player : players) {
            Batch batch = BATCHES.computeIfAbsent(player, ignored -> new Batch());
            if (batch.columns > 0 && batch.buffer.readableBytes() + column.length > MAX_BATCH_BYTES) {
                send(player, batch);
                batch = new Batch();
                BATCHES.put(player, batch);
            }
            batch.buffer.writeBytes(column);
            batch.columns++;
        }
    }

    /** Sends every player's batch of this flush. */
    public static void flush() {
        BATCHES.forEach(SectionBatchPayload::send);
        BATCHES.clear();
        NetStats.logFlush("server");
    }

    private static void send(ServerPlayer player, Batch batch) {
        if (batch.columns == 0) {
            return;
        }
        FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer(batch.buffer.readableBytes() + 5));
        out.writeVarInt(batch.columns);
        out.writeBytes(batch.buffer);
        byte[] data = new byte[out.readableBytes()];
        out.readBytes(data);
        NetStats.batchSent(batch.columns, data.length);
        PacketDistributor.sendToPlayer(player, new SectionBatchPayload(data));
    }

    private static byte[] encodeColumn(ServerLevel level, SectionRuntime runtime, LevelChunk chunk, Set<Long> changed) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeVarInt(chunk.getPos().x);
        buffer.writeVarInt(chunk.getPos().z);

        var heightmaps = chunk.getHeightmaps().stream()
                .filter(entry -> entry.getKey().sendToClient())
                .toList();
        buffer.writeVarInt(heightmaps.size());
        for (Map.Entry<Heightmap.Types, Heightmap> entry : heightmaps) {
            buffer.writeVarInt(entry.getKey().ordinal());
            buffer.writeLongArray(entry.getValue().getRawData());
        }

        BitSet loaded = runtime.snapshotLoadedSections(chunk);
        // The sections array itself: ChunkAccess.getSections is full-column access, forbidden in MaxY.
        LevelChunkSection[] sections = ((com.maxy.mixin.ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        LayerLightEventListener sky = level.getLightEngine().getLayerListener(LightLayer.SKY);
        LayerLightEventListener block = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
        List<Long> positions = changed.stream()
                .filter(pos -> SectionPos.x(pos) == chunk.getPos().x && SectionPos.z(pos) == chunk.getPos().z)
                .filter(pos -> {
                    int index = chunk.getSectionIndexFromSectionY(SectionPos.y(pos));
                    return index >= 0 && index < sections.length;
                })
                .toList();
        buffer.writeVarInt(positions.size());
        for (long pos : positions) {
            int sectionY = SectionPos.y(pos);
            int index = chunk.getSectionIndexFromSectionY(sectionY);
            boolean isLoaded = loaded.get(index) && sections[index] != null;
            SectionPos sectionPos = SectionPos.of(pos);
            DataLayer skyLayer = isLoaded && sky != null ? sky.getDataLayerData(sectionPos) : null;
            DataLayer blockLayer = isLoaded && block != null ? block.getDataLayerData(sectionPos) : null;
            byte flags = (byte) ((isLoaded ? LOADED : 0)
                    | (skyLayer != null ? (skyLayer.isEmpty() ? SKY_EMPTY : SKY) : 0)
                    | (blockLayer != null ? (blockLayer.isEmpty() ? BLOCK_EMPTY : BLOCK) : 0));
            buffer.writeVarInt(sectionY);
            buffer.writeByte(flags);
            if (isLoaded) {
                FriendlyByteBuf sectionBytes = new FriendlyByteBuf(Unpooled.buffer());
                sections[index].write(sectionBytes);
                buffer.writeVarInt(sectionBytes.readableBytes());
                buffer.writeBytes(sectionBytes);
            }
            if ((flags & SKY) != 0) {
                buffer.writeBytes(skyLayer.getData());
            }
            if ((flags & BLOCK) != 0) {
                buffer.writeBytes(blockLayer.getData());
            }
        }

        List<BlockEntity> blockEntities = chunk.getBlockEntities().values().stream()
                .filter(entity -> positions.contains(SectionPos.asLong(entity.getBlockPos())))
                .toList();
        buffer.writeVarInt(blockEntities.size());
        for (BlockEntity entity : blockEntities) {
            BlockPos pos = entity.getBlockPos();
            buffer.writeLong(pos.asLong());
            buffer.writeVarInt(BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(entity.getType()));
            CompoundTag tag = entity.getUpdateTag(level.registryAccess());
            buffer.writeNbt(tag);
        }

        byte[] bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        return bytes;
    }
}
