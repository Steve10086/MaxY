package com.maxy.selftest;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.store.SectionData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class MaxYSelfTest {
    private static final ResourceKey<Level> TALL_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));
    private static final String ZOMBIE_NAME = "maxy-selftest-zombie";
    private static final int CENTER_X = 10008;
    private static final int CENTER_Z = 10008;
    private static final int PLATFORM_Y = 500;
    private static final int MIN_DORMANT_GAP = 200;
    private static final int TICKET_RADIUS = 0;
    private static final int MAX_RUNNING_TICKS = 1200;
    private static final long GUARD_INTERVAL_TICKS = 5L;
    private static final ArrayDeque<ScheduledStep> SCHEDULED_STEPS = new ArrayDeque<>();
    private static boolean running;
    private static MinecraftServer runningServer;
    private static int runningSinceTick;

    private final MinecraftServer server;
    private final ServerPlayer player;
    private final ServerLevel originalLevel;
    private final double originalX;
    private final double originalY;
    private final double originalZ;
    private final float originalYaw;
    private final float originalPitch;
    private final ServerLevel level;
    private final SectionRuntime runtime;
    private final ChunkPos chunkPos;
    private final long chunkKey;
    private final BlockPos platformCenter;
    private final BlockPos chestPos;
    private final BlockPos furnacePos;
    private final BlockPos torchPos;
    private final long platformSectionPos;
    private final int dormantY;
    private final BlockPos dormantPadCenter;
    private final long dormantSectionPos;
    private final int forcedChunkX;
    private final int forcedChunkZ;
    private final List<UUID> loadProofViewIds = new ArrayList<>();
    private LevelChunk chunk;
    private UUID zombieId;
    private boolean ticketAdded;
    private boolean sceneReady;
    private boolean pinning;
    private double pinX;
    private double pinY;
    private double pinZ;
    private boolean forcedTestActive;
    private boolean forcedTestReleased;
    private int forcedViewsBefore;
    private int passed;
    private int failed;
    private int skipped;
    private boolean finished;

    private MaxYSelfTest(MinecraftServer server, ServerPlayer player, ServerLevel level, SectionRuntime runtime) {
        this.server = server;
        this.player = player;
        this.originalLevel = player.serverLevel();
        this.originalX = player.getX();
        this.originalY = player.getY();
        this.originalZ = player.getZ();
        this.originalYaw = player.getYRot();
        this.originalPitch = player.getXRot();
        this.level = level;
        this.runtime = runtime;
        this.chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(CENTER_X),
                SectionPos.blockToSectionCoord(CENTER_Z));
        this.chunkKey = this.chunkPos.toLong();
        this.platformCenter = new BlockPos(CENTER_X, PLATFORM_Y, CENTER_Z);
        this.chestPos = this.platformCenter.offset(1, 1, 0);
        this.furnacePos = this.platformCenter.offset(-1, 1, 0);
        this.torchPos = this.platformCenter.offset(0, 1, 1);
        this.platformSectionPos = SectionPos.asLong(this.platformCenter);
        this.dormantY = computeDormantY(level);
        this.dormantPadCenter = new BlockPos(CENTER_X, this.dormantY - 1, CENTER_Z);
        this.dormantSectionPos = SectionPos.asLong(this.dormantPadCenter);
        this.forcedChunkX = this.chunkPos.x + 1;
        this.forcedChunkZ = this.chunkPos.z;
    }

    public static int start(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("MaxY selftest: this command must be run by a player."));
            return 0;
        }

        MinecraftServer server = source.getServer();
        if (running) {
            boolean stale = runningServer == null
                    || runningServer != server
                    || !runningServer.isRunning()
                    || server.getTickCount() - runningSinceTick > MAX_RUNNING_TICKS;
            if (!stale) {
                failTo(player, "another selftest is already running.");
                summaryTo(player, 0, 1);
                return 0;
            }

            running = false;
            runningServer = null;
            SCHEDULED_STEPS.clear();
        }

        ServerLevel level = server.getLevel(TALL_DIMENSION);
        if (level == null) {
            failTo(player, "dimension maxy:maxy_tall is not loaded.");
            summaryTo(player, 0, 1);
            return 0;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            failTo(player, "section runtime for maxy:maxy_tall is not available.");
            summaryTo(player, 0, 1);
            return 0;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            failTo(player, "sectionLifecycleEnabled is false; enable it before running the selftest.");
            summaryTo(player, 0, 1);
            return 0;
        }

        BlockPos platformCenter = new BlockPos(CENTER_X, PLATFORM_Y, CENTER_Z);
        BlockPos dormantCenter = new BlockPos(CENTER_X, computeDormantY(level), CENTER_Z);
        if (player.serverLevel() == level
                && (player.blockPosition().distSqr(platformCenter) < 128 * 128
                        || player.blockPosition().distSqr(dormantCenter) < 128 * 128)) {
            failTo(player, "move away from the selftest area around " + CENTER_X + ", " + PLATFORM_Y + ", "
                    + CENTER_Z + " and run the command again.");
            summaryTo(player, 0, 1);
            return 0;
        }

        SCHEDULED_STEPS.clear();
        running = true;
        runningServer = server;
        runningSinceTick = server.getTickCount();
        try {
            new MaxYSelfTest(server, player, level, runtime).begin();
        } catch (Throwable throwable) {
            SCHEDULED_STEPS.clear();
            running = false;
            runningServer = null;
            MaxYMod.LOGGER.error("MaxY selftest could not start", throwable);
            failTo(player, "could not start: " + describe(throwable));
            summaryTo(player, 0, 1);
            return 0;
        }

        return 1;
    }

    private void begin() {
        MaxYMod.LOGGER.info("MaxY selftest started for {}", this.player.getGameProfile().getName());
        scheduleGuard();
        schedule(Stage.WARMUP);
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (!running || runningServer == null || runningServer != server) {
            return;
        }

        long tick = server.getTickCount();
        int pending = SCHEDULED_STEPS.size();
        for (int index = 0; index < pending && running; index++) {
            ScheduledStep step = SCHEDULED_STEPS.pollFirst();
            if (step == null) {
                return;
            }

            if (step.targetTick() > tick) {
                SCHEDULED_STEPS.addLast(step);
                continue;
            }

            try {
                step.action().run();
            } catch (Throwable throwable) {
                MaxYMod.LOGGER.error("MaxY selftest scheduled step failed", throwable);
            }
        }
    }

    private void schedule(Stage stage) {
        scheduleIn(this.server.getTickCount() + stage.delayTicks, () -> runStage(stage));
    }

    private static void scheduleIn(long targetTick, Runnable action) {
        SCHEDULED_STEPS.addLast(new ScheduledStep(targetTick, action));
    }

    private void runStage(Stage stage) {
        if (this.finished) {
            return;
        }

        try {
            switch (stage) {
                case WARMUP -> warmup();
                case DORMANT_CHECK -> dormantCheck(false);
                case TELEPORT_UP -> teleportUp();
                case ACTIVE_CHECK -> activeCheck(false);
                case TELEPORT_DOWN -> teleportDown();
                case DORMANT_CHECK_2 -> dormantCheck(true);
                case TELEPORT_UP_2 -> teleportUp();
                case ACTIVE_CHECK_2 -> activeCheck(true);
                case COMPAT_CHECK -> compatCheck();
                case LOAD_PROOF -> loadProof();
                case FORCED_START -> forcedStart();
                case FORCED_CHECK -> forcedCheck();
                case FORCED_RELEASE -> forcedRelease();
                case FORCED_RELEASE_CHECK -> forcedReleaseCheck();
                case CLEANUP -> cleanup();
            }
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY selftest stage {} failed", stage, throwable);
            fail("stage " + stage.name() + " failed: " + describe(throwable));
        } finally {
            if (!this.finished) {
                scheduleNext(stage);
            }
        }
    }

    private void scheduleNext(Stage stage) {
        if (stage == Stage.CLEANUP) {
            complete();
            return;
        }

        Stage next = Stage.values()[stage.ordinal() + 1];
        if ((!this.sceneReady && next != Stage.CLEANUP) || this.player.hasDisconnected()) {
            next = Stage.CLEANUP;
        }

        schedule(next);
    }

    private void scheduleGuard() {
        if (this.finished || !running || runningServer != this.server) {
            return;
        }

        scheduleIn(this.server.getTickCount() + GUARD_INTERVAL_TICKS, () -> {
            if (this.finished || !running || runningServer != this.server) {
                return;
            }

            try {
                if (this.player.hasDisconnected()) {
                    stopForDisconnect();
                    return;
                }

                if (this.pinning) {
                    pinPlayer(this.pinX, this.pinY, this.pinZ);
                }
            } finally {
                scheduleGuard();
            }
        });
    }

    private void stopForDisconnect() {
        MaxYMod.LOGGER.info(
                "MaxY selftest stopping because {} disconnected",
                this.player.getGameProfile().getName());
        if (this.sceneReady) {
            cleanup();
            return;
        }

        try {
            releaseTicket();
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY selftest ticket cleanup failed", throwable);
        }
        complete();
    }

    private void warmup() {
        this.level.getChunkSource().addRegionTicket(TicketType.START, this.chunkPos, TICKET_RADIUS, Unit.INSTANCE);
        this.ticketAdded = true;
        this.chunk = this.level.getChunk(this.chunkPos.x, this.chunkPos.z);
        if (this.runtime.isCompatColumn(this.chunkKey)) {
            fail("test chunk unexpectedly entered compat mode before preparation; exiting it");
            this.runtime.exitCompatMode(this.chunk);
        }

        buildScene();
        this.runtime.extractInactiveSections(this.chunk);
        this.sceneReady = true;
        pass("prepared test area at maxy:maxy_tall " + CENTER_X + ", " + PLATFORM_Y + ", " + CENTER_Z
                + " (dormant y=" + this.dormantY + ")");
        materializeSection(this.dormantSectionPos);
        ensurePad();
        setPinTarget(CENTER_X + 0.5D, this.dormantY, CENTER_Z + 0.5D);
        releaseOriginalView();
        pinPlayer(this.pinX, this.pinY, this.pinZ);
    }

    private void buildScene() {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, PLATFORM_Y, CENTER_Z + dz),
                        Blocks.STONE.defaultBlockState(),
                        3);
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, this.dormantY - 1, CENTER_Z + dz),
                        Blocks.STONE.defaultBlockState(),
                        3);
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, this.dormantY, CENTER_Z + dz),
                        Blocks.AIR.defaultBlockState(),
                        3);
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, this.dormantY + 1, CENTER_Z + dz),
                        Blocks.AIR.defaultBlockState(),
                        3);
            }
        }

        this.level.setBlock(this.chestPos, Blocks.CHEST.defaultBlockState(), 3);
        BlockEntity chestEntity = this.chunk.getBlockEntity(this.chestPos);
        if (chestEntity instanceof ChestBlockEntity chest) {
            chest.setItem(0, new ItemStack(Items.DIAMOND, 3));
            chest.setChanged();
        } else {
            fail("could not create the chest block entity");
        }

        this.level.setBlock(this.furnacePos, Blocks.FURNACE.defaultBlockState(), 3);
        BlockEntity furnaceEntity = this.chunk.getBlockEntity(this.furnacePos);
        if (furnaceEntity instanceof FurnaceBlockEntity furnace) {
            furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
            furnace.setItem(1, new ItemStack(Items.COAL, 4));
            furnace.setChanged();
        } else {
            fail("could not create the furnace block entity");
        }

        this.level.setBlock(this.torchPos, Blocks.TORCH.defaultBlockState(), 3);

        if (entitiesEnabled()) {
            spawnZombie();
        }

        check(platformIntact(),
                "test platform built",
                "failed to build the test platform");
        check(this.level.getBlockState(this.dormantPadCenter).is(Blocks.STONE),
                "dormant pad built",
                "failed to build the dormant pad");
    }

    private void spawnZombie() {
        Zombie zombie = EntityType.ZOMBIE.create(this.level);
        if (zombie == null) {
            fail("could not create the test zombie");
            return;
        }

        zombie.moveTo(CENTER_X + 0.5D, PLATFORM_Y + 1.0D, CENTER_Z - 0.5D, 0.0F, 0.0F);
        zombie.setCustomName(Component.literal(ZOMBIE_NAME));
        zombie.setCustomNameVisible(false);
        zombie.setNoAi(true);
        zombie.setNoGravity(true);
        zombie.setPersistenceRequired();
        zombie.setInvulnerable(true);
        if (!this.level.addFreshEntity(zombie)) {
            fail("could not add the test zombie to the level");
            return;
        }

        this.zombieId = zombie.getUUID();
    }

    private void dormantCheck(boolean second) {
        String cycle = second ? "second sleep" : "sleep";
        check(!this.runtime.isActive(this.platformSectionPos),
                "platform section inactive after " + cycle,
                "platform section is still active after " + cycle);

        if (blocksEnabled()) {
            SectionData data = this.runtime.getStore().get(this.platformSectionPos);
            boolean sectionStored = data != null
                    && ((data.getSection() != null && !data.getSection().hasOnlyAir())
                            || (data.getAccess() != null && !data.getAccess().isEmpty()));
            boolean readThroughIntact = dormantReadThroughIntact();
            check(sectionStored && readThroughIntact,
                    "dormant section stored and read-through intact after " + cycle,
                    "dormant section/read-through mismatch after " + cycle
                            + " (stored=" + sectionStored + ", readThrough=" + readThroughIntact + ")");

            boolean blockEntitiesStored = data != null
                    && data.hasBlockEntities()
                    && data.getBlockEntities().containsKey(this.chestPos)
                    && data.getBlockEntities().containsKey(this.furnacePos);
            boolean blockEntitiesNotInChunk = !this.chunk.getBlockEntities().containsKey(this.chestPos)
                    && !this.chunk.getBlockEntities().containsKey(this.furnacePos);
            check(blockEntitiesStored && blockEntitiesNotInChunk,
                    "block entities extracted and stored after " + cycle,
                    "block entities not fully extracted after " + cycle
                            + " (stored=" + blockEntitiesStored
                            + ", absentFromChunk=" + blockEntitiesNotInChunk + ")");
        } else {
            skip("block dematerialization (" + cycle + "): sectionBlockMaterializationEnabled=false");
        }

        if (entitiesEnabled()) {
            boolean zombieGone = this.zombieId != null && this.level.getEntity(this.zombieId) == null;
            check(zombieGone,
                    "zombie extracted after " + cycle,
                    this.zombieId == null
                            ? "test zombie was never created"
                            : "test zombie is still in the level after " + cycle);
        } else {
            skip("entity extraction (" + cycle + "): sectionEntityMaterializationEnabled=false");
        }
    }

    private void teleportUp() {
        materializeSection(this.platformSectionPos);
        ensurePlatform();
        setPinTarget(CENTER_X + 0.5D, PLATFORM_Y + 1.0D, CENTER_Z + 0.5D);
        pinPlayer(this.pinX, this.pinY, this.pinZ);
    }

    private void activeCheck(boolean second) {
        String cycle = second ? "second return" : "return";
        check(this.runtime.isActive(this.platformSectionPos),
                "platform section active after " + cycle,
                "platform section is inactive after " + cycle);

        if (blocksEnabled()) {
            check(platformIntact(),
                    "stone platform restored after " + cycle,
                    "stone platform missing after " + cycle);

            BlockEntity chestEntity = this.chunk.getBlockEntity(this.chestPos);
            boolean chestOk = chestEntity instanceof ChestBlockEntity chest
                    && chest.getItem(0).is(Items.DIAMOND)
                    && chest.getItem(0).getCount() == 3;
            check(chestOk,
                    "chest restored with 3 diamonds after " + cycle,
                    "chest contents did not survive " + cycle + ": " + describeChest(chestEntity));

            BlockEntity furnaceEntity = this.chunk.getBlockEntity(this.furnacePos);
            boolean furnaceOk = furnaceEntity instanceof FurnaceBlockEntity furnace
                    && furnace.getItem(0).is(Items.RAW_IRON)
                    && furnace.getItem(0).getCount() == 2
                    && furnace.getItem(1).is(Items.COAL)
                    && !furnace.getItem(1).isEmpty();
            check(furnaceOk,
                    "furnace restored with fuel and input after " + cycle,
                    "furnace contents did not survive " + cycle + ": " + describeFurnace(furnaceEntity));

            check(this.level.getBlockState(this.torchPos).is(Blocks.TORCH),
                    "torch restored after " + cycle,
                    "torch missing after " + cycle);
        } else {
            skip("block restoration (" + cycle + "): sectionBlockMaterializationEnabled=false");
        }

        if (entitiesEnabled()) {
            Entity entity = this.zombieId == null ? null : this.level.getEntity(this.zombieId);
            boolean zombieOk = entity instanceof Zombie zombie
                    && zombie.getCustomName() != null
                    && ZOMBIE_NAME.equals(zombie.getCustomName().getString());
            check(zombieOk,
                    "zombie restored with CustomName '" + ZOMBIE_NAME + "' after " + cycle,
                    "zombie did not survive " + cycle + ": " + describeEntity(entity));
        } else {
            skip("entity restoration (" + cycle + "): sectionEntityMaterializationEnabled=false");
        }
    }

    private void teleportDown() {
        materializeSection(this.dormantSectionPos);
        ensurePad();
        setPinTarget(CENTER_X + 0.5D, this.dormantY, CENTER_Z + 0.5D);
        pinPlayer(this.pinX, this.pinY, this.pinZ);
    }

    private void compatCheck() {
        if (!Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            skip("compat mode: sectionGetSectionsCompatEnabled=false");
            return;
        }

        if (this.runtime.isCompatColumn(this.chunkKey)) {
            this.runtime.exitCompatMode(this.chunk);
        }

        this.runtime.enterCompatMode(this.chunk);
        check(this.runtime.isCompatColumn(this.chunkKey),
                "compat mode entered for the test chunk",
                "compat mode did not activate for the test chunk");

        boolean exited = this.runtime.exitCompatMode(this.chunk);
        check(exited && !this.runtime.isCompatColumn(this.chunkKey),
                "compat mode exited for the test chunk",
                "compat mode did not exit for the test chunk");

        boolean survived = this.runtime.isActive(this.platformSectionPos)
                && (!blocksEnabled() || platformIntact());
        check(survived,
                "active section survived compat exit",
                "active section was damaged by compat exit");
    }

    private void loadProof() {
        this.loadProofViewIds.clear();
        for (int sectionY = this.level.getMinSection(); sectionY < this.level.getMaxSection(); sectionY++) {
            UUID viewId = UUID.randomUUID();
            this.loadProofViewIds.add(viewId);
            this.runtime.updateView(
                    viewId,
                    SectionPos.asLong(this.chunkPos.x, sectionY, this.chunkPos.z));
        }

        this.runtime.tick();
        SectionRuntime.LoadProof proof = this.runtime.getLoadProof();
        MaxYMod.LOGGER.info(
                "MaxY selftest load proof: sectionsCount={} maxPerColumn={} columnsAtCapacity={} "
                        + "guardHits={} compatColumns={} activeColumns={}",
                proof.sectionsCount(),
                proof.maxActiveSectionsPerColumn(),
                proof.columnsAtCapacity(),
                proof.columnGuardHits(),
                proof.compatColumns(),
                proof.activeColumns());
        check(proof.maxActiveSectionsPerColumn() < proof.sectionsCount(),
                "load proof: maxPerColumn=" + proof.maxActiveSectionsPerColumn() + "/" + proof.sectionsCount()
                        + " columnsAtCapacity=" + proof.columnsAtCapacity()
                        + " guardHits=" + proof.columnGuardHits()
                        + " compatColumns=" + proof.compatColumns(),
                "load proof failed: maxPerColumn=" + proof.maxActiveSectionsPerColumn()
                        + "/" + proof.sectionsCount()
                        + " columnsAtCapacity=" + proof.columnsAtCapacity()
                        + " guardHits=" + proof.columnGuardHits()
                        + " compatColumns=" + proof.compatColumns());

        for (UUID viewId : this.loadProofViewIds) {
            this.runtime.removeView(viewId);
        }
        this.loadProofViewIds.clear();
        this.runtime.tick();

        String benchmark = benchmarkSummary(this.level);
        MaxYMod.LOGGER.info("MaxY selftest BENCHMARK {}", benchmark);
        send("[MaxY selftest] BENCHMARK " + benchmark);
    }

    public static String benchmarkSummary(ServerLevel level) {
        SectionRuntime runtime = SectionRuntime.get(level);
        StringBuilder summary = new StringBuilder(192);
        summary.append("dimension=").append(level.dimension().location())
                .append(" minBuildHeight=").append(level.getMinBuildHeight())
                .append(" height=").append(level.getHeight())
                .append(" sectionsCount=").append(level.getSectionsCount())
                .append(" baseline1024=")
                .append(level.getHeight() == 1024 && level.getMinBuildHeight() == -64 ? "yes" : "no");
        if (runtime == null) {
            summary.append(" runtime=absent");
            return summary.toString();
        }

        SectionRuntime.SectionStats stats = runtime.snapshot();
        SectionRuntime.LoadProof proof = runtime.getLoadProof();
        summary.append(" active=").append(stats.activeSections())
                .append(" maxPerColumn=").append(proof.maxActiveSectionsPerColumn())
                .append('/').append(proof.sectionsCount())
                .append(" columnsAtCapacity=").append(proof.columnsAtCapacity())
                .append(" guardHits=").append(proof.columnGuardHits())
                .append(" compatColumns=").append(stats.compatColumns())
                .append(" lastTickNanos=").append(stats.lastTickNanos())
                .append(" lastTickMs=").append(String.format(Locale.ROOT, "%.3f", stats.lastTickNanos() / 1_000_000.0D))
                .append(" randomTickCalls=").append(stats.randomTickCalls())
                .append(" randomTickSections=").append(stats.randomTickSections())
                .append(" holders=").append(stats.holders())
                .append(" visible=").append(stats.visibleHolders())
                .append(" storeSections=").append(stats.storeSections())
                .append(" maxVerticalRadius=")
                .append(SectionRuntime.maxVerticalRadius(level.getSectionsCount()));
        return summary.toString();
    }

    private void forcedStart() {
        this.forcedViewsBefore = this.runtime.snapshot().forcedViews();
        if (!this.level.setChunkForced(this.forcedChunkX, this.forcedChunkZ, true)) {
            skip("forced chunk view (adjacent chunk was already forced)");
            return;
        }

        this.forcedTestActive = true;
    }

    private void forcedCheck() {
        if (!this.forcedTestActive) {
            return;
        }

        int forcedViews = this.runtime.snapshot().forcedViews();
        check(forcedViews == this.forcedViewsBefore + 1,
                "forced chunk raised forcedViews from " + this.forcedViewsBefore + " to " + forcedViews,
                "forced chunk did not raise forcedViews: " + this.forcedViewsBefore + " -> " + forcedViews);
    }

    private void forcedRelease() {
        if (!this.forcedTestActive) {
            return;
        }

        this.level.setChunkForced(this.forcedChunkX, this.forcedChunkZ, false);
        this.forcedTestActive = false;
        this.forcedTestReleased = true;
    }

    private void forcedReleaseCheck() {
        if (!this.forcedTestReleased) {
            return;
        }

        int forcedViews = this.runtime.snapshot().forcedViews();
        check(forcedViews == this.forcedViewsBefore,
                "forced chunk removal restored forcedViews to " + forcedViews,
                "forcedViews did not return to " + this.forcedViewsBefore + ": " + forcedViews);
    }

    private void cleanup() {
        this.finished = true;
        SCHEDULED_STEPS.clear();
        try {
            if (this.runtime.isCompatColumn(this.chunkKey)) {
                if (this.chunk == null) {
                    this.runtime.exitCompatMode(this.chunkKey);
                } else {
                    this.runtime.exitCompatMode(this.chunk);
                }
            }

            if (this.forcedTestActive) {
                this.level.setChunkForced(this.forcedChunkX, this.forcedChunkZ, false);
                this.forcedTestActive = false;
            }

            for (UUID viewId : this.loadProofViewIds) {
                this.runtime.removeView(viewId);
            }
            this.loadProofViewIds.clear();

            this.runtime.materializeSection(this.platformSectionPos);
            this.runtime.materializeSection(this.dormantSectionPos);
            if (this.chunk != null) {
                removeTestZombies();
                clearTestBlocks();
            }

            this.runtime.removeView(this.player.getUUID());
            if (this.chunk != null && !this.runtime.isCompatColumn(this.chunkKey)) {
                this.runtime.extractInactiveSections(this.chunk);
            }

            releaseTicket();
            restorePlayer();
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY selftest cleanup failed", throwable);
            fail("cleanup failed: " + describe(throwable));
            try {
                releaseTicket();
            } catch (Throwable ignored) {
                MaxYMod.LOGGER.error("MaxY selftest ticket cleanup failed", ignored);
            }
            try {
                restorePlayer();
            } catch (Throwable ignored) {
                MaxYMod.LOGGER.error("MaxY selftest player restore failed", ignored);
            }
        } finally {
            complete();
        }
    }

    private void removeTestZombies() {
        if (this.zombieId != null) {
            Entity entity = this.level.getEntity(this.zombieId);
            if (entity != null) {
                entity.discard();
            }
        }

        AABB area = new AABB(
                CENTER_X - 16.0D,
                this.dormantY - 16.0D,
                CENTER_Z - 16.0D,
                CENTER_X + 16.0D,
                PLATFORM_Y + 16.0D,
                CENTER_Z + 16.0D);
        for (Zombie zombie : this.level.getEntitiesOfClass(Zombie.class, area)) {
            Component name = zombie.getCustomName();
            if (name != null && ZOMBIE_NAME.equals(name.getString())) {
                zombie.discard();
            }
        }
    }

    private void clearTestBlocks() {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, PLATFORM_Y, CENTER_Z + dz),
                        Blocks.AIR.defaultBlockState(),
                        3);
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, PLATFORM_Y + 1, CENTER_Z + dz),
                        Blocks.AIR.defaultBlockState(),
                        3);
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, this.dormantY - 1, CENTER_Z + dz),
                        Blocks.AIR.defaultBlockState(),
                        3);
            }
        }
    }

    private void releaseTicket() {
        if (!this.ticketAdded) {
            return;
        }

        this.level.getChunkSource().removeRegionTicket(
                TicketType.START,
                this.chunkPos,
                TICKET_RADIUS,
                Unit.INSTANCE);
        this.ticketAdded = false;
    }

    private void releaseOriginalView() {
        SectionRuntime originalRuntime = SectionRuntime.get(this.originalLevel);
        if (originalRuntime != null && originalRuntime != this.runtime) {
            originalRuntime.removeView(this.player.getUUID());
        }
    }

    private void restorePlayer() {
        if (this.player.hasDisconnected() || this.player.isRemoved()) {
            return;
        }

        ServerLevel target = this.server.getLevel(this.originalLevel.dimension());
        if (target == null) {
            target = this.originalLevel;
        }

        this.player.teleportTo(
                target,
                this.originalX,
                this.originalY,
                this.originalZ,
                this.originalYaw,
                this.originalPitch);
        this.player.setDeltaMovement(Vec3.ZERO);
        this.player.resetFallDistance();
    }

    private boolean platformIntact() {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!this.level.getBlockState(new BlockPos(CENTER_X + dx, PLATFORM_Y, CENTER_Z + dz))
                        .is(Blocks.STONE)) {
                    return false;
                }
            }
        }

        return true;
    }

    private boolean dormantReadThroughIntact() {
        return platformIntact()
                && this.level.getBlockState(this.chestPos).is(Blocks.CHEST)
                && this.level.getBlockState(this.furnacePos).is(Blocks.FURNACE)
                && this.level.getBlockState(this.torchPos).is(Blocks.TORCH);
    }

    private void materializeSection(long sectionPos) {
        if (blocksEnabled() || entitiesEnabled()) {
            this.runtime.materializeSection(sectionPos);
        }
    }

    private void ensurePlatform() {
        if (this.level.getBlockState(this.platformCenter).is(Blocks.STONE)) {
            return;
        }

        fail("platform did not materialize before teleport; placing a safety block");
        this.level.setBlock(this.platformCenter, Blocks.STONE.defaultBlockState(), 3);
    }

    private void ensurePad() {
        if (this.level.getBlockState(this.dormantPadCenter).is(Blocks.STONE)) {
            return;
        }

        fail("dormant pad did not materialize before teleport; placing a safety pad");
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                this.level.setBlock(
                        new BlockPos(CENTER_X + dx, this.dormantY - 1, CENTER_Z + dz),
                        Blocks.STONE.defaultBlockState(),
                        3);
            }
        }
    }

    private void setPinTarget(double x, double y, double z) {
        this.pinX = x;
        this.pinY = y;
        this.pinZ = z;
        this.pinning = true;
    }

    private void pinPlayer(double x, double y, double z) {
        if (this.player.hasDisconnected() || this.player.isRemoved()) {
            return;
        }

        this.player.teleportTo(this.level, x, y, z, this.player.getYRot(), this.player.getXRot());
        this.player.setDeltaMovement(Vec3.ZERO);
        this.player.resetFallDistance();
    }

    private void check(boolean condition, String passMessage, String failMessage) {
        if (condition) {
            pass(passMessage);
        } else {
            fail(failMessage);
        }
    }

    private void pass(String message) {
        this.passed++;
        MaxYMod.LOGGER.info("MaxY selftest PASS {}", message);
        send("[MaxY selftest] PASS " + message);
    }

    private void fail(String message) {
        this.failed++;
        MaxYMod.LOGGER.warn("MaxY selftest FAIL {}", message);
        send("[MaxY selftest] FAIL " + message);
    }

    private void skip(String message) {
        this.skipped++;
        MaxYMod.LOGGER.info("MaxY selftest SKIP {}", message);
        send("[MaxY selftest] SKIP " + message);
    }

    private void send(String message) {
        if (this.player.hasDisconnected()) {
            return;
        }

        try {
            this.player.sendSystemMessage(Component.literal(message));
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.warn("MaxY selftest could not send a chat message", throwable);
        }
    }

    private void complete() {
        this.finished = true;
        SCHEDULED_STEPS.clear();
        running = false;
        runningServer = null;
        MaxYMod.LOGGER.info(
                "MaxY selftest finished: {} passed, {} failed, {} skipped",
                this.passed,
                this.failed,
                this.skipped);
        MaxYMod.LOGGER.info("MaxY selftest: {} passed, {} failed", this.passed, this.failed);
        if (this.skipped > 0) {
            send("[MaxY selftest] " + this.skipped + " check(s) skipped");
        }
        send("MaxY selftest: " + this.passed + " passed, " + this.failed + " failed");
    }

    private static void failTo(ServerPlayer player, String message) {
        MaxYMod.LOGGER.warn("MaxY selftest FAIL {}", message);
        player.sendSystemMessage(Component.literal("[MaxY selftest] FAIL " + message));
    }

    private static void summaryTo(ServerPlayer player, int passed, int failed) {
        MaxYMod.LOGGER.info("MaxY selftest: {} passed, {} failed", passed, failed);
        player.sendSystemMessage(Component.literal(
                "MaxY selftest: " + passed + " passed, " + failed + " failed"));
    }

    private static String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return throwable.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static String describeChest(BlockEntity blockEntity) {
        if (!(blockEntity instanceof ChestBlockEntity chest)) {
            return String.valueOf(blockEntity);
        }

        ItemStack stack = chest.getItem(0);
        return stack.getCount() + "x" + stack.getItem();
    }

    private static String describeFurnace(BlockEntity blockEntity) {
        if (!(blockEntity instanceof FurnaceBlockEntity furnace)) {
            return String.valueOf(blockEntity);
        }

        ItemStack input = furnace.getItem(0);
        ItemStack fuel = furnace.getItem(1);
        return "input=" + input.getCount() + "x" + input.getItem()
                + ", fuel=" + fuel.getCount() + "x" + fuel.getItem();
    }

    private static String describeEntity(Entity entity) {
        if (entity == null) {
            return "missing";
        }

        Component name = entity.getCustomName();
        return entity.getType() + (name == null ? "" : " named '" + name.getString() + "'");
    }

    private static int computeDormantY(ServerLevel level) {
        int horizontalRadius = Math.max(0, level.getServer().getPlayerList().getViewDistance());
        int verticalRadius = Math.min(horizontalRadius, SectionRuntime.maxVerticalRadius(level.getSectionsCount()));
        int gap = Math.max(MIN_DORMANT_GAP, (verticalRadius + 2) * SectionPos.SECTION_SIZE);
        return Math.max(level.getMinBuildHeight() + 16, PLATFORM_Y - gap);
    }

    private static boolean blocksEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get();
    }

    private static boolean entitiesEnabled() {
        return Config.SECTION_LIFECYCLE_ENABLED.get() && Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get();
    }

    private record ScheduledStep(long targetTick, Runnable action) {
    }

    private enum Stage {
        WARMUP(10),
        DORMANT_CHECK(30),
        TELEPORT_UP(10),
        ACTIVE_CHECK(20),
        TELEPORT_DOWN(10),
        DORMANT_CHECK_2(30),
        TELEPORT_UP_2(10),
        ACTIVE_CHECK_2(20),
        COMPAT_CHECK(10),
        LOAD_PROOF(15),
        FORCED_START(10),
        FORCED_CHECK(15),
        FORCED_RELEASE(15),
        FORCED_RELEASE_CHECK(15),
        CLEANUP(0);

        private final int delayTicks;

        Stage(int delayTicks) {
            this.delayTicks = delayTicks;
        }
    }
}
