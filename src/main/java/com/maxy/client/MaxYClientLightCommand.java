package com.maxy.client;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionSkyLightSources;
import com.maxy.section.store.SectionData;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;

import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class MaxYClientLightCommand {
    private static final String ROOT = "maxyclientlight";
    private static final String PREFIX = "[MaxYClientLight]";

    private MaxYClientLightCommand() {
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        register(event.getDispatcher());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal(ROOT)
                .executes(context -> execute(context.getSource(), null))
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(context -> execute(
                                                context.getSource(),
                                                new BlockPos(
                                                        IntegerArgumentType.getInteger(context, "x"),
                                                        IntegerArgumentType.getInteger(context, "y"),
                                                        IntegerArgumentType.getInteger(context, "z"))))))));
    }

    private static int execute(CommandSourceStack source, @Nullable BlockPos requested) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            emit(source, "client unavailable reason=no-client-level");
            return 0;
        }

        BlockPos target;
        if (requested != null) {
            target = requested;
        } else {
            if (mc.player == null) {
                emit(source, "usage: /" + ROOT + " [x y z] (or run as a player)");
                return 0;
            }

            target = mc.player.blockPosition();
        }

        ClientProbe client = ClientProbe.capture(mc, target);
        for (String line : client.lines) {
            emit(source, line);
        }

        MinecraftServer server = mc.hasSingleplayerServer() ? mc.getSingleplayerServer() : null;
        if (server == null) {
            emit(source, "server available=false reason=no-integrated-server");
            return 1;
        }

        ResourceKey<Level> dimension = mc.level.dimension();
        try {
            server.execute(() -> probeServer(source, server, dimension, target, client));
        } catch (RuntimeException exception) {
            emit(source, "server available=false reason=schedule-failed error=" + describe(exception));
        }

        return 1;
    }

    private static void probeServer(
            CommandSourceStack source,
            MinecraftServer server,
            ResourceKey<Level> dimension,
            BlockPos pos,
            ClientProbe client) {
        List<String> lines = new ArrayList<>();
        ServerProbe probe;
        try {
            probe = ServerProbe.capture(server, dimension, pos);
        } catch (RuntimeException exception) {
            probe = ServerProbe.unavailable("probe-failed: " + describe(exception));
        }

        lines.addAll(probe.lines);
        lines.add(compareLightLine(client, probe));
        lines.add(compareStructureLine(client, probe));

        for (String line : lines) {
            MaxYMod.LOGGER.info("{} {}", PREFIX, line);
        }

        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            for (String line : lines) {
                sendChat(source, line);
            }
        });
    }

    private static String compareLightLine(ClientProbe client, ServerProbe server) {
        if (!server.available) {
            return "compare light available=false reason=" + server.reason;
        }

        return "compare light"
                + " skyBrightness client=" + client.skyBrightness + " server=" + server.skyBrightness
                + " match=" + (client.skyBrightness == server.skyBrightness)
                + " blockBrightness client=" + client.blockBrightness + " server=" + server.blockBrightness
                + " match=" + (client.blockBrightness == server.blockBrightness)
                + " rawBrightness client=" + client.rawBrightness + " server=" + server.rawBrightness
                + " match=" + (client.rawBrightness == server.rawBrightness)
                + " skyNibble client=" + client.skyNibble + " server=" + server.skyNibble
                + " match=" + (client.skyNibble == server.skyNibble)
                + " blockNibble client=" + client.blockNibble + " server=" + server.blockNibble
                + " match=" + (client.blockNibble == server.blockNibble);
    }

    private static String compareStructureLine(ClientProbe client, ServerProbe server) {
        if (!server.available) {
            return "compare structure available=false reason=" + server.reason;
        }

        return "compare structure"
                + " chunk client=" + client.chunkPresent + " server=" + server.chunkPresent
                + " match=" + (client.chunkPresent == server.chunkPresent)
                + " section client=" + client.sectionPresent + " server=" + server.sectionPresent
                + " match=" + (client.sectionPresent == server.sectionPresent)
                + " hasOnlyAir client=" + client.sectionHasOnlyAir + " server=" + server.sectionHasOnlyAir
                + " match=" + (client.sectionHasOnlyAir == server.sectionHasOnlyAir);
    }

    private static void emit(CommandSourceStack source, String line) {
        MaxYMod.LOGGER.info("{} {}", PREFIX, line);
        sendChat(source, line);
    }

    private static void sendChat(CommandSourceStack source, String line) {
        if (Minecraft.getInstance().player == null) {
            return;
        }

        source.sendSuccess(() -> Component.literal(PREFIX + " " + line), false);
    }

    @Nullable
    private static LevelChunkSection sectionAt(@Nullable LevelChunk chunk, int sectionY) {
        if (chunk == null || sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
            return null;
        }

        int index = chunk.getSectionIndexFromSectionY(sectionY);
        if (index < 0 || index >= chunk.getSectionsCount()) {
            return null;
        }

        return chunk.getSection(index);
    }

    @Nullable
    private static DataLayer layer(Level level, LightLayer lightLayer, SectionPos sectionPos) {
        return level.getLightEngine().getLayerListener(lightLayer).getDataLayerData(sectionPos);
    }

    private static int nibble(@Nullable DataLayer layer, BlockPos pos) {
        return layer == null ? -1 : layer.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    private static String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return throwable.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static final class ClientProbe {
        private final int skyBrightness;
        private final int blockBrightness;
        private final int rawBrightness;
        private final int skyNibble;
        private final int blockNibble;
        private final boolean chunkPresent;
        private final boolean sectionPresent;
        private final boolean sectionHasOnlyAir;
        private final List<String> lines;

        private ClientProbe(
                int skyBrightness,
                int blockBrightness,
                int rawBrightness,
                int skyNibble,
                int blockNibble,
                boolean chunkPresent,
                boolean sectionPresent,
                boolean sectionHasOnlyAir,
                List<String> lines) {
            this.skyBrightness = skyBrightness;
            this.blockBrightness = blockBrightness;
            this.rawBrightness = rawBrightness;
            this.skyNibble = skyNibble;
            this.blockNibble = blockNibble;
            this.chunkPresent = chunkPresent;
            this.sectionPresent = sectionPresent;
            this.sectionHasOnlyAir = sectionHasOnlyAir;
            this.lines = List.copyOf(lines);
        }

        private static ClientProbe capture(Minecraft mc, BlockPos pos) {
            Level level = mc.level;
            int chunkX = SectionPos.blockToSectionCoord(pos.getX());
            int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
            ChunkPos chunkPos = new ChunkPos(chunkX, chunkZ);
            SectionPos sectionPos = SectionPos.of(pos);
            int localX = pos.getX() & 15;
            int localY = pos.getY() & 15;
            int localZ = pos.getZ() & 15;
            LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
            LevelChunkSection section = sectionAt(chunk, sectionPos.y());
            DataLayer skyLayer = layer(level, LightLayer.SKY, sectionPos);
            DataLayer blockLayer = layer(level, LightLayer.BLOCK, sectionPos);
            int skyBrightness = level.getBrightness(LightLayer.SKY, pos);
            int blockBrightness = level.getBrightness(LightLayer.BLOCK, pos);
            int rawBrightness = level.getRawBrightness(pos, 0);
            int skyNibble = nibble(skyLayer, pos);
            int blockNibble = nibble(blockLayer, pos);
            String debugSky = level.getLightEngine().getDebugSectionType(LightLayer.SKY, sectionPos).name();
            String debugBlock = level.getLightEngine().getDebugSectionType(LightLayer.BLOCK, sectionPos).name();
            boolean chunkPresent = chunk != null;
            boolean sectionPresent = section != null;
            boolean sectionHasOnlyAir = section != null && section.hasOnlyAir();

            List<String> lines = new ArrayList<>();
            lines.add("client target pos=(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")"
                    + " dim=" + level.dimension().location()
                    + " chunk=(" + chunkPos.x + "," + chunkPos.z + ")"
                    + " section=(" + sectionPos.x() + "," + sectionPos.y() + "," + sectionPos.z() + ")"
                    + " local=(" + localX + "," + localY + "," + localZ + ")");
            lines.add("client light sky=" + skyBrightness
                    + " block=" + blockBrightness
                    + " raw=" + rawBrightness
                    + " skyLayer=" + (skyLayer != null ? "present" : "absent")
                    + " nibble=" + skyNibble
                    + " blockLayer=" + (blockLayer != null ? "present" : "absent")
                    + " nibble=" + blockNibble
                    + " debugSky=" + debugSky
                    + " debugBlock=" + debugBlock);
            long totalSections = mc.levelRenderer == null
                    ? -1L
                    : (long) mc.levelRenderer.getTotalSections();
            lines.add("client chunk present=" + chunkPresent
                    + " section present=" + sectionPresent
                    + " hasOnlyAir=" + sectionHasOnlyAir
                    + " loadedChunks=" + level.getChunkSource().getLoadedChunksCount()
                    + " totalSections=" + totalSections);

            return new ClientProbe(
                    skyBrightness,
                    blockBrightness,
                    rawBrightness,
                    skyNibble,
                    blockNibble,
                    chunkPresent,
                    sectionPresent,
                    sectionHasOnlyAir,
                    lines);
        }
    }

    private static final class ServerProbe {
        private final boolean available;
        private final String reason;
        private final int skyBrightness;
        private final int blockBrightness;
        private final int rawBrightness;
        private final int skyNibble;
        private final int blockNibble;
        private final boolean chunkPresent;
        private final boolean sectionPresent;
        private final boolean sectionHasOnlyAir;
        private final List<String> lines;

        private ServerProbe(
                boolean available,
                String reason,
                int skyBrightness,
                int blockBrightness,
                int rawBrightness,
                int skyNibble,
                int blockNibble,
                boolean chunkPresent,
                boolean sectionPresent,
                boolean sectionHasOnlyAir,
                List<String> lines) {
            this.available = available;
            this.reason = reason;
            this.skyBrightness = skyBrightness;
            this.blockBrightness = blockBrightness;
            this.rawBrightness = rawBrightness;
            this.skyNibble = skyNibble;
            this.blockNibble = blockNibble;
            this.chunkPresent = chunkPresent;
            this.sectionPresent = sectionPresent;
            this.sectionHasOnlyAir = sectionHasOnlyAir;
            this.lines = List.copyOf(lines);
        }

        private static ServerProbe unavailable(String reason) {
            return new ServerProbe(
                    false,
                    reason,
                    -1,
                    -1,
                    -1,
                    -1,
                    -1,
                    false,
                    false,
                    false,
                    List.of("server available=false reason=" + reason));
        }

        private static ServerProbe capture(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos) {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                return unavailable("dimension-not-loaded");
            }

            SectionRuntime runtime = SectionRuntime.get(level);
            int chunkX = SectionPos.blockToSectionCoord(pos.getX());
            int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
            ChunkPos chunkPos = new ChunkPos(chunkX, chunkZ);
            SectionPos sectionPos = SectionPos.of(pos);
            long sectionKey = sectionPos.asLong();
            int localX = pos.getX() & 15;
            int localY = pos.getY() & 15;
            int localZ = pos.getZ() & 15;
            LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
            LevelChunkSection section = sectionAt(chunk, sectionPos.y());
            DataLayer skyLayer = layer(level, LightLayer.SKY, sectionPos);
            DataLayer blockLayer = layer(level, LightLayer.BLOCK, sectionPos);
            int skyBrightness = level.getBrightness(LightLayer.SKY, pos);
            int blockBrightness = level.getBrightness(LightLayer.BLOCK, pos);
            int rawBrightness = level.getRawBrightness(pos, 0);
            int skyNibble = nibble(skyLayer, pos);
            int blockNibble = nibble(blockLayer, pos);
            String debugSky = level.getLightEngine().getDebugSectionType(LightLayer.SKY, sectionPos).name();
            String debugBlock = level.getLightEngine().getDebugSectionType(LightLayer.BLOCK, sectionPos).name();
            boolean chunkPresent = chunk != null;
            boolean sectionPresent = section != null;
            boolean sectionHasOnlyAir = section != null && section.hasOnlyAir();
            SectionHolder holder = runtime == null ? null : runtime.getSectionHolder(sectionKey);
            SectionData data = runtime == null ? null : runtime.getStore().get(sectionKey);
            SectionSkyLightSources sources = null;
            if (chunk != null
                    && ((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources maxySources) {
                sources = maxySources;
            }

            List<String> lines = new ArrayList<>();
            lines.add("server available=true dim=" + level.dimension().location()
                    + " chunk=(" + chunkPos.x + "," + chunkPos.z + ")"
                    + " section=(" + sectionPos.x() + "," + sectionPos.y() + "," + sectionPos.z() + ")"
                    + " local=(" + localX + "," + localY + "," + localZ + ")");
            lines.add("server light sky=" + skyBrightness
                    + " block=" + blockBrightness
                    + " raw=" + rawBrightness
                    + " skyLayer=" + (skyLayer != null ? "present" : "absent")
                    + " nibble=" + skyNibble
                    + " blockLayer=" + (blockLayer != null ? "present" : "absent")
                    + " nibble=" + blockNibble
                    + " debugSky=" + debugSky
                    + " debugBlock=" + debugBlock);
            lines.add("server state runtime=" + (runtime != null ? "present" : "absent")
                    + " sectionLoaded=" + (runtime != null && runtime.isSectionLoaded(sectionKey))
                    + " active=" + (runtime != null && runtime.isActive(sectionKey))
                    + " holder=" + describeHolder(holder)
                    + " chunk present=" + chunkPresent
                    + " section present=" + sectionPresent
                    + " hasOnlyAir=" + sectionHasOnlyAir);
            lines.add("server data "
                    + describeData(data)
                    + " skySources=" + describeSources(sources, localX, localZ));

            return new ServerProbe(
                    true,
                    "",
                    skyBrightness,
                    blockBrightness,
                    rawBrightness,
                    skyNibble,
                    blockNibble,
                    chunkPresent,
                    sectionPresent,
                    sectionHasOnlyAir,
                    lines);
        }

        private static String describeHolder(@Nullable SectionHolder holder) {
            if (holder == null) {
                return "none";
            }

            return "present status=" + holder.getFullStatus().name()
                    + " loaded=" + holder.isLoaded()
                    + " ticket=" + holder.getTicketLevel()
                    + " queue=" + holder.getQueueLevel()
                    + " refs=" + holder.getReferenceCount()
                    + " persisted=" + holder.getPersistedStatus().name();
        }

        private static String describeData(@Nullable SectionData data) {
            if (data == null) {
                return "sectionData=absent";
            }

            return "sectionData=present status=" + data.getStatus().name()
                    + " dataSky=" + data.hasSkyLight()
                    + " dataBlock=" + data.hasBlockLight();
        }

        private static String describeSources(
                @Nullable SectionSkyLightSources sources,
                int localX,
                int localZ) {
            if (sources == null) {
                return "none";
            }

            return "MaxY sourceY=" + sources.getLowestSourceY(localX, localZ)
                    + " highestLoadedSectionY=" + sources.getHighestLoadedSectionY();
        }
    }
}
