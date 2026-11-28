package com.maxy.selftest;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.mixin.ServerLevelAccessor;
import com.maxy.section.SectionEntityBridge;
import com.maxy.section.SectionRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.phys.AABB;

public final class MaxYPersistTest {
    public static final ResourceKey<Level> TALL_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));
    public static final int CENTER_X = 12008;
    public static final int CENTER_Y = 500;
    public static final int CENTER_Z = 12008;
    public static final int DIAMONDS = 3;
    public static final String ZOMBIE_NAME = "maxy-persist-zombie";
    public static final UUID ZOMBIE_UUID =
            UUID.nameUUIDFromBytes(ZOMBIE_NAME.getBytes(StandardCharsets.UTF_8));

    private static MinecraftServer preparedServer;

    private MaxYPersistTest() {
    }

    public static int setup(CommandSourceStack source) {
        if (!requirePlayer(source)) {
            return 0;
        }

        MinecraftServer server = source.getServer();
        ServerLevel level = server.getLevel(TALL_DIMENSION);
        if (level == null) {
            failure(source, "FAIL dimension maxy:maxy_tall is not loaded");
            return 0;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            failure(source, "FAIL no section runtime for maxy:maxy_tall");
            return 0;
        }

        ChunkPos chunkPos = chunkPos();
        long sectionPos = sectionPos();
        UUID viewId = UUID.randomUUID();
        boolean ticketAdded = false;
        boolean saved = false;
        try {
            level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
            ticketAdded = true;
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            awaitEntityLoad(level, chunkPos);
            runtime.updateView(viewId, sectionPos);
            runtime.tick();
            activate(level, sectionPos);
            // No wait: the write waits for its own section (SectionRuntime.loadForWrite) as vanilla setBlock does.

            clearScene(level, chunk);
            buildScene(level, chunk);
            activate(level, sectionPos);
            runtime.tick();

            List<String> problems = sceneProblems(level, chunk);
            if (!problems.isEmpty()) {
                failure(source, "FAIL could not build the test scene: " + String.join("; ", problems));
                return 0;
            }

            if (!server.saveEverything(true, true, true)) {
                failure(source, "FAIL save failed; setup is not complete");
                return 0;
            }

            saved = true;
            preparedServer = server;
            success(source, "setup complete, restart world then run /maxy persisttest check");
            return 1;
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY persisttest setup failed", throwable);
            failure(source, "FAIL " + describe(throwable));
            return 0;
        } finally {
            try {
                runtime.removeView(viewId);
                runtime.tick();
            } catch (Throwable throwable) {
                MaxYMod.LOGGER.error("MaxY persisttest view cleanup failed", throwable);
            }

            if (ticketAdded) {
                try {
                    level.getChunkSource().removeRegionTicket(
                            TicketType.START, chunkPos, 0, Unit.INSTANCE);
                } catch (Throwable throwable) {
                    MaxYMod.LOGGER.error("MaxY persisttest ticket cleanup failed", throwable);
                }
            }

            if (saved) {
                try {
                    level.getChunkSource().save(true);
                } catch (Throwable throwable) {
                    MaxYMod.LOGGER.error("MaxY persisttest save after dematerialization failed", throwable);
                }
            }
        }
    }

    public static int check(CommandSourceStack source) {
        if (!requirePlayer(source)) {
            return 0;
        }

        MinecraftServer server = source.getServer();
        ServerLevel level = server.getLevel(TALL_DIMENSION);
        if (level == null) {
            failure(source, "FAIL dimension maxy:maxy_tall is not loaded");
            return 0;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            failure(source, "FAIL no section runtime for maxy:maxy_tall");
            return 0;
        }

        if (preparedServer == server) {
            failure(source, "FAIL world was not restarted after setup; restart the world then run check");
            return 0;
        }

        ChunkPos chunkPos = chunkPos();
        long sectionPos = sectionPos();
        UUID viewId = UUID.randomUUID();
        boolean ticketAdded = false;
        try {
            level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
            ticketAdded = true;
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            awaitEntityLoad(level, chunkPos);
            runtime.updateView(viewId, sectionPos);
            runtime.tick();
            activate(level, sectionPos);

            List<String> problems = sceneProblems(level, chunk);
            if (!problems.isEmpty()) {
                failure(source, "FAIL missing: " + String.join("; ", problems));
                return 0;
            }

            success(source, "PASS");
            return 1;
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY persisttest check failed", throwable);
            failure(source, "FAIL " + describe(throwable));
            return 0;
        } finally {
            try {
                runtime.removeView(viewId);
                runtime.tick();
            } catch (Throwable throwable) {
                MaxYMod.LOGGER.error("MaxY persisttest view cleanup failed", throwable);
            }

            if (ticketAdded) {
                try {
                    level.getChunkSource().removeRegionTicket(
                            TicketType.START, chunkPos, 0, Unit.INSTANCE);
                } catch (Throwable throwable) {
                    MaxYMod.LOGGER.error("MaxY persisttest ticket cleanup failed", throwable);
                }
            }
        }
    }

    public static int clear(CommandSourceStack source) {
        if (!requirePlayer(source)) {
            return 0;
        }

        MinecraftServer server = source.getServer();
        ServerLevel level = server.getLevel(TALL_DIMENSION);
        if (level == null) {
            failure(source, "FAIL dimension maxy:maxy_tall is not loaded");
            return 0;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            failure(source, "FAIL no section runtime for maxy:maxy_tall");
            return 0;
        }

        ChunkPos chunkPos = chunkPos();
        long sectionPos = sectionPos();
        UUID viewId = UUID.randomUUID();
        boolean ticketAdded = false;
        boolean saved = false;
        try {
            level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
            ticketAdded = true;
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            awaitEntityLoad(level, chunkPos);
            runtime.updateView(viewId, sectionPos);
            runtime.tick();
            activate(level, sectionPos);

            clearScene(level, chunk);
            activate(level, sectionPos);
            runtime.tick();

            preparedServer = null;
            if (!server.saveEverything(true, true, true)) {
                failure(source, "FAIL cleanup complete but save failed");
                return 0;
            }

            saved = true;
            success(source, "clear complete");
            return 1;
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY persisttest clear failed", throwable);
            failure(source, "FAIL " + describe(throwable));
            return 0;
        } finally {
            try {
                runtime.removeView(viewId);
                runtime.tick();
            } catch (Throwable throwable) {
                MaxYMod.LOGGER.error("MaxY persisttest view cleanup failed", throwable);
            }

            if (ticketAdded) {
                try {
                    level.getChunkSource().removeRegionTicket(
                            TicketType.START, chunkPos, 0, Unit.INSTANCE);
                } catch (Throwable throwable) {
                    MaxYMod.LOGGER.error("MaxY persisttest ticket cleanup failed", throwable);
                }
            }

            if (saved) {
                try {
                    level.getChunkSource().save(true);
                } catch (Throwable throwable) {
                    MaxYMod.LOGGER.error("MaxY persisttest save after dematerialization failed", throwable);
                }
            }
        }
    }

    private static boolean requirePlayer(CommandSourceStack source) {
        if (source.getPlayer() != null) {
            return true;
        }

        failure(source, "FAIL this command must be run by a player");
        return false;
    }

    private static void buildScene(ServerLevel level, LevelChunk chunk) {
        level.setBlock(stonePos(), Blocks.STONE.defaultBlockState(), 3);
        level.setBlock(chestPos(), Blocks.CHEST.defaultBlockState(), 3);
        BlockEntity chestEntity = chunk.getBlockEntity(chestPos());
        if (!(chestEntity instanceof ChestBlockEntity chest)) {
            throw new IllegalStateException("chest block entity was not created at " + format(chestPos()));
        }

        chest.setItem(0, new ItemStack(Items.DIAMOND, DIAMONDS));
        chest.setChanged();
        level.setBlock(zombiePos(), Blocks.AIR.defaultBlockState(), 3);

        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            throw new IllegalStateException("could not create the persist zombie");
        }

        zombie.moveTo(CENTER_X + 0.5D, CENTER_Y + 2.0D, CENTER_Z + 0.5D, 0.0F, 0.0F);
        zombie.setUUID(UUID.randomUUID());
        zombie.setCustomName(Component.literal(ZOMBIE_NAME));
        zombie.setCustomNameVisible(false);
        zombie.setNoAi(true);
        zombie.setNoGravity(true);
        zombie.setPersistenceRequired();
        zombie.setInvulnerable(true);
        if (!level.addFreshEntity(zombie)) {
            throw new IllegalStateException("could not add the persist zombie to the level");
        }

        MaxYMod.LOGGER.info("MaxY persisttest setup zombie uuid={}", zombie.getUUID());
    }

    private static void clearScene(ServerLevel level, LevelChunk chunk) {
        BlockEntity chestEntity = chunk.getBlockEntity(chestPos());
        if (chestEntity instanceof ChestBlockEntity chest) {
            chest.clearContent();
        }

        level.setBlock(stonePos(), Blocks.AIR.defaultBlockState(), 3);
        level.setBlock(chestPos(), Blocks.AIR.defaultBlockState(), 3);
        level.setBlock(zombiePos(), Blocks.AIR.defaultBlockState(), 3);

        Entity marker = level.getEntity(ZOMBIE_UUID);
        if (marker != null) {
            marker.discard();
        }

        for (Zombie zombie : level.getEntitiesOfClass(Zombie.class, area())) {
            if (isNamedZombie(zombie)) {
                zombie.discard();
            }
        }
    }

    private static List<String> sceneProblems(ServerLevel level, LevelChunk chunk) {
        List<String> problems = new ArrayList<>();
        if (!level.getBlockState(stonePos()).is(Blocks.STONE)) {
            problems.add("stone missing at " + format(stonePos()));
        }

        if (!level.getBlockState(chestPos()).is(Blocks.CHEST)) {
            problems.add("chest missing at " + format(chestPos()));
        } else {
            BlockEntity blockEntity = chunk.getBlockEntity(chestPos());
            if (!(blockEntity instanceof ChestBlockEntity chest)) {
                problems.add("chest block entity missing at " + format(chestPos()));
            } else {
                ItemStack stack = chest.getItem(0);
                if (!stack.is(Items.DIAMOND) || stack.getCount() != DIAMONDS) {
                    problems.add("chest has " + stack.getCount() + "x" + stack.getItem()
                            + ", expected " + DIAMONDS + "x" + Items.DIAMOND);
                }
            }
        }

        Entity zombie = findZombie(level);
        if (zombie == null) {
            problems.add("named zombie '" + ZOMBIE_NAME + "' is missing");
        } else if (!isNamedZombie(zombie)) {
            Component name = zombie.getCustomName();
            problems.add("zombie has name '" + (name == null ? "" : name.getString())
                    + "', expected '" + ZOMBIE_NAME + "'");
        }

        return problems;
    }

    private static Entity findZombie(ServerLevel level) {
        for (Zombie zombie : level.getEntitiesOfClass(Zombie.class, area())) {
            if (isNamedZombie(zombie)) {
                return zombie;
            }
        }

        return null;
    }

    private static boolean isNamedZombie(Entity entity) {
        Component name = entity.getCustomName();
        return entity instanceof Zombie && name != null && ZOMBIE_NAME.equals(name.getString());
    }

    private static void activate(ServerLevel level, long sectionPos) {
        SectionEntityBridge.updateVisibility(level, sectionPos, Visibility.TICKING);
        entityManager(level).tick();
    }

    private static void awaitEntityLoad(ServerLevel level, ChunkPos chunkPos) {
        PersistentEntitySectionManager<Entity> manager = entityManager(level);
        long chunkKey = chunkPos.toLong();
        SectionEntityBridge.queueChunkEntityLoad(level, chunkKey);
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (!manager.areEntitiesLoaded(chunkKey) && System.nanoTime() < deadline) {
            manager.tick();
            try {
                Thread.sleep(20L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        manager.tick();
    }

    private static PersistentEntitySectionManager<Entity> entityManager(ServerLevel level) {
        return ((ServerLevelAccessor) level).maxy$getEntityManager();
    }

    private static ChunkPos chunkPos() {
        return new ChunkPos(
                SectionPos.blockToSectionCoord(CENTER_X),
                SectionPos.blockToSectionCoord(CENTER_Z));
    }

    private static long sectionPos() {
        ChunkPos chunkPos = chunkPos();
        return SectionPos.asLong(
                chunkPos.x,
                SectionPos.blockToSectionCoord(CENTER_Y),
                chunkPos.z);
    }

    private static BlockPos stonePos() {
        return new BlockPos(CENTER_X, CENTER_Y, CENTER_Z);
    }

    private static BlockPos chestPos() {
        return stonePos().above();
    }

    private static BlockPos zombiePos() {
        return stonePos().above(2);
    }

    private static AABB area() {
        return new AABB(
                CENTER_X - 16.0D,
                CENTER_Y - 16.0D,
                CENTER_Z - 16.0D,
                CENTER_X + 16.0D,
                CENTER_Y + 32.0D,
                CENTER_Z + 16.0D);
    }

    private static String format(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }

    private static void success(CommandSourceStack source, String message) {
        MaxYMod.LOGGER.info("MaxY persisttest: {}", message);
        source.sendSuccess(() -> Component.literal("MaxY persisttest: " + message), false);
    }

    private static void failure(CommandSourceStack source, String message) {
        MaxYMod.LOGGER.warn("MaxY persisttest: {}", message);
        source.sendFailure(Component.literal("MaxY persisttest: " + message));
    }

    private static String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return throwable.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
