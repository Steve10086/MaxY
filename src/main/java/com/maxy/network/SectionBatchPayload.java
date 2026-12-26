package com.maxy.network;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
        int chunkX = chunk.getPos().x;
        int chunkZ = chunk.getPos().z;
        int sectionsCount = chunk.getSectionsCount();
        buffer.writeVarInt(chunkX);
        buffer.writeVarInt(chunkZ);

        List<Map.Entry<Heightmap.Types, Heightmap>> heightmaps = new ArrayList<>(4);
        for (Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
            if (entry.getKey().sendToClient()) {
                heightmaps.add(entry);
            }
        }
        buffer.writeVarInt(heightmaps.size());
        for (int i = 0; i < heightmaps.size(); i++) {
            Map.Entry<Heightmap.Types, Heightmap> entry = heightmaps.get(i);
            buffer.writeVarInt(entry.getKey().ordinal());
            buffer.writeLongArray(entry.getValue().getRawData());
        }

        LayerLightEventListener sky = level.getLightEngine().getLayerListener(LightLayer.SKY);
        LayerLightEventListener block = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
        LongArrayList positions = new LongArrayList(changed.size());
        for (long pos : changed) {
            if (SectionPos.x(pos) == chunkX && SectionPos.z(pos) == chunkZ) {
                int index = chunk.getSectionIndexFromSectionY(SectionPos.y(pos));
                if (index >= 0 && index < sectionsCount) {
                    positions.add(pos);
                }
            }
        }
        buffer.writeVarInt(positions.size());
        FriendlyByteBuf sectionScratch = null;
        for (int i = 0; i < positions.size(); i++) {
            long pos = positions.getLong(i);
            int sectionY = SectionPos.y(pos);
            LevelChunkSection held = com.maxy.section.ColumnSections.peek(chunk, sectionY);
            boolean isLoaded = held != null && runtime.isSectionMaterialized(chunk, pos);
            SectionPos sectionPos = SectionPos.of(pos);
            DataLayer skyLayer = isLoaded && sky != null ? sky.getDataLayerData(sectionPos) : null;
            DataLayer blockLayer = isLoaded && block != null ? block.getDataLayerData(sectionPos) : null;
            byte flags = (byte) ((isLoaded ? LOADED : 0)
                    | (skyLayer != null ? (skyLayer.isEmpty() ? SKY_EMPTY : SKY) : 0)
                    | (blockLayer != null ? (blockLayer.isEmpty() ? BLOCK_EMPTY : BLOCK) : 0));
            buffer.writeVarInt(sectionY);
            buffer.writeByte(flags);
            if (isLoaded) {
                if (sectionScratch == null) {
                    sectionScratch = new FriendlyByteBuf(Unpooled.buffer(256));
                } else {
                    sectionScratch.clear();
                }
                held.write(sectionScratch);
                buffer.writeVarInt(sectionScratch.readableBytes());
                buffer.writeBytes(sectionScratch);
            }
            if ((flags & SKY) != 0) {
                buffer.writeBytes(skyLayer.getData());
            }
            if ((flags & BLOCK) != 0) {
                buffer.writeBytes(blockLayer.getData());
            }
        }

        Map<BlockPos, BlockEntity> allBlockEntities = chunk.getBlockEntities();
        if (allBlockEntities.isEmpty() || positions.isEmpty()) {
            buffer.writeVarInt(0);
        } else {
            LongOpenHashSet positionSet = positions.size() > 4 ? new LongOpenHashSet(positions) : null;
            List<BlockEntity> blockEntities = new ArrayList<>();
            for (BlockEntity entity : allBlockEntities.values()) {
                long beSection = SectionPos.asLong(entity.getBlockPos());
                boolean match = positionSet != null
                        ? positionSet.contains(beSection)
                        : positions.contains(beSection);
                if (match) {
                    blockEntities.add(entity);
                }
            }
            buffer.writeVarInt(blockEntities.size());
            for (int i = 0; i < blockEntities.size(); i++) {
                BlockEntity entity = blockEntities.get(i);
                BlockPos pos = entity.getBlockPos();
                buffer.writeLong(pos.asLong());
                buffer.writeVarInt(BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(entity.getType()));
                CompoundTag tag = entity.getUpdateTag(level.registryAccess());
                buffer.writeNbt(tag);
            }
        }

        byte[] bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        return bytes;
    }
}
