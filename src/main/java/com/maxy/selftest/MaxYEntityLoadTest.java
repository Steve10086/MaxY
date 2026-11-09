package com.maxy.selftest;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;
import com.maxy.section.store.SectionData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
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
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class MaxYEntityLoadTest {
    public static final String ENTITY_NAME = "maxy-loadtest-zombie";
    public static final int DEFAULT_COUNT = 500;
    public static final int MIN_COUNT = 1;
    public static final int MAX_COUNT = 2000;

    private static final ResourceKey<Level> TALL_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));
    private static final int CENTER_X = 14008;
    private static final int PLATFORM_Y = 500;
    private static final int CENTER_Z = 14008;
    private static final int MIN_OUT_GAP = 200;
    private static final int TICKET_RADIUS = 0;
    private static final int PLATFORM_RADIUS = 2;
    private static final int SPAWN_WIDTH = 14;
    private static final int SPAWN_CELLS = SPAWN_WIDTH * SPAWN_WIDTH;
    private static final int MEASURE_TICKS = 40;
    private static final int MAX_RUNNING_TICKS = 1600;
    private static final long GUARD_INTERVAL_TICKS = 5L;
    private static final ArrayDeque<ScheduledStep> SCHEDULED_STEPS = new ArrayDeque<>();
    private static boolean running;
    private static MinecraftServer runningServer;
    private static int runningSinceTick;
    private static MaxYEntityLoadTest activeTest;
    private static boolean sampling;
    private static long sampleStartNanos;
    private static long sampleTotalNanos;
    private static long sampleCount;

    private final MinecraftServer server;
    private final ServerPlayer player;
    private final ServerLevel originalLevel;
    private final double originalX;
    private final double originalY;
    private final double originalZ;
    private final float originalYaw;
    private final float originalPitch;
    private final int count;
    private final ServerLevel level;
    private final SectionRuntime runtime;
    private final ChunkPos chunkPos;
    private final long chunkKey;
    private final long sectionPos;
    private final int outY;
    private final List<UUID> zombieIds = new ArrayList<>();
    private final Map<BlockPos, BlockState> platformBackup = new HashMap<>();
    private LevelChunk chunk;
    private UUID testViewId;
    private boolean ticketAdded;
    private boolean sceneReady;
    private boolean pinning;
    private double pinX;
    private double pinY;
    private double pinZ;
    private boolean aborting;
    private boolean finished;
    private int failures;
    private int activeEntities = -1;
    private boolean activeSectionActive;
    private double activeAvgMs = Double.NaN;
    private int outEntities = -1;
    private boolean outSectionActive;
    private double outAvgMs = Double.NaN;
    private int restoredEntities = -1;
    private boolean restoredSectionActive;
    private double restoredAvgMs = Double.NaN;
    private SectionRuntime.LoadProof loadProof;

    private MaxYEntityLoadTest(
            MinecraftServer server,
            ServerPlayer player,
            ServerLevel level,
            SectionRuntime runtime,
            int count) {
        this.server = server;
        this.player = player;
        this.originalLevel = player.serverLevel();
        this.originalX = player.getX();
        this.originalY = player.getY();
        this.originalZ = player.getZ();
        this.originalYaw = player.getYRot();
        this.originalPitch = player.getXRot();
        this.count = count;
        this.level = level;
        this.runtime = runtime;
        this.chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(CENTER_X),
                SectionPos.blockToSectionCoord(CENTER_Z));
        this.chunkKey = this.chunkPos.toLong();
        this.sectionPos = SectionPos.asLong(
                this.chunkPos.x,
                SectionPos.blockToSectionCoord(PLATFORM_Y),
                this.chunkPos.z);
        this.outY = computeOutY(level);
    }

    public static int start(CommandSourceStack source, int requestedCount) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            failure(source, "this command must be run by a player.");
            return 0;
        }

        MinecraftServer server = source.getServer();
        if (running) {
            boolean stale = runningServer == null
                    || runningServer != server
                    || !runningServer.isRunning()
                    || server.getTickCount() - runningSinceTick > MAX_RUNNING_TICKS;
            if (!stale) {
                failure(source, "another loadtest is already running.");
                return 0;
            }

            running = false;
            runningServer = null;
            activeTest = null;
            SCHEDULED_STEPS.clear();
            stopSampling();
        }

        int count = clampCount(requestedCount);
        if (count != requestedCount) {
            String message = "count " + requestedCount + " clamped to " + count
                    + " (range " + MIN_COUNT + ".." + MAX_COUNT + ").";
            source.sendSuccess(() -> Component.literal("MaxY loadtest: " + message), false);
            MaxYMod.LOGGER.info("MaxY loadtest: {}", message);
        }

        ServerLevel level = server.getLevel(TALL_DIMENSION);
        if (level == null) {
            failure(source, "dimension maxy:maxy_tall is not loaded.");
            return 0;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            failure(source, "section runtime for maxy:maxy_tall is not available.");
            return 0;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get()) {
            failure(source, "sectionLifecycleEnabled and sectionEntityMaterializationEnabled must both be true.");
            return 0;
        }

        SCHEDULED_STEPS.clear();
        resetTickSampler();
        sampling = false;
        running = true;
        runningServer = server;
        runningSinceTick = server.getTickCount();
        try {
            MaxYEntityLoadTest test = new MaxYEntityLoadTest(server, player, level, runtime, count);
            activeTest = test;
            test.begin();
        } catch (Throwable throwable) {
            SCHEDULED_STEPS.clear();
            running = false;
            runningServer = null;
            activeTest = null;
            sampling = false;
            MaxYMod.LOGGER.error("MaxY loadtest could not start", throwable);
            failure(source, "could not start: " + describe(throwable));
            return 0;
        }

        return 1;
    }

    public static void onServerTickPre(ServerTickEvent.Pre event) {
        if (!sampling) {
            return;
        }

        sampleStartNanos = System.nanoTime();
    }

    public static void onServerTickPost(ServerTickEvent.Post event) {
        if (sampling) {
            sampleTickEnd();
        }

        MinecraftServer server = event.getServer();
        if (!running || runningServer == null || runningServer != server) {
            return;
        }

        MaxYEntityLoadTest test = activeTest;
        if (test == null) {
            return;
        }

        long tick = server.getTickCount();
        if (tick - runningSinceTick > MAX_RUNNING_TICKS) {
            test.abort("timed out after " + MAX_RUNNING_TICKS + " ticks");
            return;
        }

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
                MaxYMod.LOGGER.error("MaxY loadtest scheduled step failed", throwable);
                if (activeTest != null) {
                    activeTest.abort("scheduled step failed: " + describe(throwable));
                }
            }
        }
    }

    public static void resetTickSampler() {
        sampleStartNanos = 0L;
        sampleTotalNanos = 0L;
        sampleCount = 0L;
    }

    public static double averageTickMs() {
        if (sampleCount <= 0L) {
            return Double.NaN;
        }

        return sampleTotalNanos / 1_000_000.0D / sampleCount;
    }

    private static void sampleTickEnd() {
        if (sampleStartNanos == 0L) {
            return;
        }

        long now = System.nanoTime();
        sampleTotalNanos += now - sampleStartNanos;
        sampleCount++;
        sampleStartNanos = 0L;
    }

    private static void stopSampling() {
        sampling = false;
        resetTickSampler();
    }

    private void begin() {
        MaxYMod.LOGGER.info(
                "MaxY loadtest started for {} with count={} at maxy:maxy_tall {}, {}, {} (out y={})",
                this.player.getGameProfile().getName(),
                this.count,
                CENTER_X,
                PLATFORM_Y,
                CENTER_Z,
                this.outY);
        send("MaxY loadtest started: count=" + this.count + ", test area=maxy:maxy_tall "
                + CENTER_X + ", " + PLATFORM_Y + ", " + CENTER_Z + ".");
        scheduleGuard();
        schedule(Stage.WARMUP);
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
                case MEASURE_ACTIVE, MEASURE_OUT, MEASURE_RESTORED -> startMeasurement(stage);
                case MEASURE_ACTIVE_DONE, MEASURE_OUT_DONE, MEASURE_RESTORED_DONE -> finishMeasurement(stage);
                case TELEPORT_OUT -> teleportOut();
                case TELEPORT_BACK -> teleportBack();
                case WAIT_OUT, WAIT_BACK -> {
                }
                case CLEANUP -> cleanup();
            }
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY loadtest stage {} failed", stage, throwable);
            abort("stage " + stage.name() + " failed: " + describe(throwable));
        } finally {
            if (!this.finished && !this.aborting) {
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
        if (!this.sceneReady || this.player.hasDisconnected()) {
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
                    abort("player disconnected.");
                    return;
                }

                if (this.pinning) {
                    pinPlayer(this.pinX, this.pinY, this.pinZ);
                }
            } catch (Throwable throwable) {
                abort("guard failed: " + describe(throwable));
            } finally {
                scheduleGuard();
            }
        });
    }

    private void abort(String message) {
        if (this.aborting || this.finished) {
            return;
        }

        this.aborting = true;
        fail(message);
        SCHEDULED_STEPS.clear();
        scheduleIn(this.server.getTickCount(), () -> runStage(Stage.CLEANUP));
    }

    private void warmup() {
        this.level.getChunkSource().addRegionTicket(
                TicketType.START,
                this.chunkPos,
                TICKET_RADIUS,
                Unit.INSTANCE);
        this.ticketAdded = true;
        this.chunk = this.level.getChunk(this.chunkPos.x, this.chunkPos.z);

        this.testViewId = UUID.randomUUID();
        this.runtime.updateView(this.testViewId, this.sectionPos);
        this.runtime.tick();
        buildPlatform();
        this.runtime.updateView(this.testViewId, this.sectionPos);
        this.runtime.tick();

        setPinTarget(CENTER_X + 0.5D, PLATFORM_Y, CENTER_Z + 0.5D);
        pinPlayer(this.pinX, this.pinY, this.pinZ);
        spawnEntities();

        this.loadProof = this.runtime.getLoadProof();
        this.sceneReady = true;
        MaxYMod.LOGGER.info(
                "MaxY loadtest warmup: spawned {} entities, sectionActive={}",
                this.zombieIds.size(),
                this.runtime.isActive(this.sectionPos));
        send("warmup: spawned " + this.zombieIds.size() + " zombies; active="
                + this.runtime.isActive(this.sectionPos) + ".");
    }

    private void buildPlatform() {
        for (int dx = -PLATFORM_RADIUS; dx <= PLATFORM_RADIUS; dx++) {
            for (int dz = -PLATFORM_RADIUS; dz <= PLATFORM_RADIUS; dz++) {
                BlockPos pos = new BlockPos(CENTER_X + dx, PLATFORM_Y - 1, CENTER_Z + dz);
                this.platformBackup.put(pos.immutable(), this.level.getBlockState(pos));
                this.level.setBlock(pos, Blocks.STONE.defaultBlockState(), 3);
            }
        }
    }

    private void spawnEntities() {
        for (int index = 0; index < this.count; index++) {
            Zombie zombie = EntityType.ZOMBIE.create(this.level);
            if (zombie == null) {
                throw new IllegalStateException("could not create load test zombie " + index);
            }

            BlockPos pos = spawnPos(index);
            zombie.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, 0.0F, 0.0F);
            zombie.setUUID(UUID.randomUUID());
            zombie.setCustomName(Component.literal(ENTITY_NAME));
            zombie.setCustomNameVisible(false);
            zombie.setNoAi(true);
            zombie.setNoGravity(true);
            zombie.setPersistenceRequired();
            zombie.setInvulnerable(true);
            if (!this.level.addFreshEntity(zombie)) {
                throw new IllegalStateException(
                        "could not add load test zombie " + index + " at " + format(pos));
            }

            this.zombieIds.add(zombie.getUUID());
        }
    }

    private BlockPos spawnPos(int index) {
        int cell = index % SPAWN_CELLS;
        int layer = index / SPAWN_CELLS;
        int dx = 1 + cell % SPAWN_WIDTH;
        int dz = 1 + cell / SPAWN_WIDTH;
        return new BlockPos(
                this.chunkPos.getMinBlockX() + dx,
                PLATFORM_Y + 1 + layer,
                this.chunkPos.getMinBlockZ() + dz);
    }

    private void startMeasurement(Stage measureStage) {
        resetTickSampler();
        sampling = true;

        switch (measureStage) {
            case MEASURE_ACTIVE -> {
                this.activeEntities = countTestEntities();
                this.activeSectionActive = this.runtime.isActive(this.sectionPos);
                this.loadProof = this.runtime.getLoadProof();
            }
            case MEASURE_OUT -> {
                this.outEntities = countTestEntities();
                this.outSectionActive = this.runtime.isActive(this.sectionPos);
            }
            case MEASURE_RESTORED -> {
                this.restoredEntities = countTestEntities();
                this.restoredSectionActive = this.runtime.isActive(this.sectionPos);
            }
            default -> throw new IllegalStateException("not a measurement stage: " + measureStage);
        }

        MaxYMod.LOGGER.info(
                "MaxY loadtest measuring {} for {} ticks",
                measureStage,
                MEASURE_TICKS);
    }

    private void finishMeasurement(Stage doneStage) {
        switch (doneStage) {
            case MEASURE_ACTIVE_DONE -> {
                this.activeAvgMs = averageTickMs();
                sampling = false;
                boolean ok = this.activeEntities == this.count && this.activeSectionActive;
                report("active: entities=" + this.activeEntities
                        + " sectionActive=" + this.activeSectionActive
                        + " avgTickMs=" + formatMs(this.activeAvgMs), ok);
            }
            case MEASURE_OUT_DONE -> {
                this.outAvgMs = averageTickMs();
                sampling = false;
                boolean ok = this.outEntities == 0 && !this.outSectionActive;
                report("moved-out: entities=" + this.outEntities
                        + " sectionActive=" + this.outSectionActive
                        + " avgTickMs=" + formatMs(this.outAvgMs), ok);
            }
            case MEASURE_RESTORED_DONE -> {
                this.restoredAvgMs = averageTickMs();
                sampling = false;
                boolean ok = this.restoredEntities == this.count && this.restoredSectionActive;
                report("restored: entities=" + this.restoredEntities
                        + " sectionActive=" + this.restoredSectionActive
                        + " avgTickMs=" + formatMs(this.restoredAvgMs), ok);
            }
            default -> throw new IllegalStateException("not a finished measurement stage: " + doneStage);
        }
    }

    private void teleportOut() {
        if (this.testViewId != null) {
            this.runtime.removeView(this.testViewId);
            this.testViewId = null;
        }

        setPinTarget(CENTER_X + 0.5D, this.outY, CENTER_Z + 0.5D);
        pinPlayer(this.pinX, this.pinY, this.pinZ);
        this.runtime.tick();
        send("moved player out of the test section to y=" + this.outY
                + " (gap=" + (PLATFORM_Y - this.outY) + ").");
    }

    private void teleportBack() {
        this.testViewId = UUID.randomUUID();
        this.runtime.updateView(this.testViewId, this.sectionPos);
        setPinTarget(CENTER_X + 0.5D, PLATFORM_Y, CENTER_Z + 0.5D);
        pinPlayer(this.pinX, this.pinY, this.pinZ);
        this.runtime.tick();
        send("moved player back to the test section at y=" + PLATFORM_Y + ".");
    }

    private int countTestEntities() {
        int found = 0;
        for (UUID id : this.zombieIds) {
            if (this.level.getEntity(id) != null) {
                found++;
            }
        }

        return found;
    }

    private void cleanup() {
        if (this.finished) {
            return;
        }

        this.finished = true;
        SCHEDULED_STEPS.clear();
        stopSampling();
        try {
            this.runtime.ensureSection(this.sectionPos, FullSectionStatus.FULL);
            discardTestEntities();
            restorePlatform();
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY loadtest scene cleanup failed", throwable);
            fail("scene cleanup failed: " + describe(throwable));
        }

        try {
            if (this.testViewId != null) {
                this.runtime.removeView(this.testViewId);
                this.testViewId = null;
            }
            this.runtime.removeView(this.player.getUUID());
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY loadtest view cleanup failed", throwable);
            fail("view cleanup failed: " + describe(throwable));
        }

        try {
            restorePlayer();
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY loadtest player restore failed", throwable);
        }

        try {
            this.runtime.tick();
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.warn("MaxY loadtest world tick after view removal failed", throwable);
        }

        try {
            clearStoredTestEntities();
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.warn("MaxY loadtest stored entity cleanup failed", throwable);
        }

        try {
            releaseTicket();
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY loadtest ticket cleanup failed", throwable);
        }

        complete();
    }

    private void discardTestEntities() {
        for (UUID id : this.zombieIds) {
            Entity entity = this.level.getEntity(id);
            if (entity != null) {
                entity.discard();
            }
        }

        AABB area = new AABB(
                this.chunkPos.getMinBlockX(),
                PLATFORM_Y - 8.0D,
                this.chunkPos.getMinBlockZ(),
                this.chunkPos.getMaxBlockX() + 1.0D,
                PLATFORM_Y + 32.0D,
                this.chunkPos.getMaxBlockZ() + 1.0D);
        for (Zombie zombie : this.level.getEntitiesOfClass(Zombie.class, area)) {
            if (isTestZombie(zombie)) {
                zombie.discard();
            }
        }
    }

    private void restorePlatform() {
        for (Map.Entry<BlockPos, BlockState> entry : this.platformBackup.entrySet()) {
            this.level.setBlock(entry.getKey(), entry.getValue(), 3);
        }
        this.platformBackup.clear();
    }

    private void clearStoredTestEntities() {
        for (SectionData data : this.runtime.getStore().getByChunk(this.chunkKey)) {
            boolean changed = false;
            for (UUID id : new ArrayList<>(data.getEntities().keySet())) {
                CompoundTag tag = data.getEntities().get(id);
                if (this.zombieIds.contains(id) || isTestEntityTag(tag)) {
                    data.removeEntity(id);
                    changed = true;
                }
            }

            if (changed) {
                data.markDirty();
            }
        }
    }

    private static boolean isTestEntityTag(CompoundTag tag) {
        return tag != null && tag.getString("CustomName").contains(ENTITY_NAME);
    }

    private static boolean isTestZombie(Entity entity) {
        Component name = entity.getCustomName();
        return entity instanceof Zombie && name != null && ENTITY_NAME.equals(name.getString());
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

    private void report(String message, boolean ok) {
        if (ok) {
            pass(message);
        } else {
            fail(message);
        }
    }

    private void pass(String message) {
        MaxYMod.LOGGER.info("MaxY loadtest PASS {}", message);
        send("[MaxY loadtest] PASS " + message);
    }

    private void fail(String message) {
        this.failures++;
        MaxYMod.LOGGER.warn("MaxY loadtest FAIL {}", message);
        send("[MaxY loadtest] FAIL " + message);
    }

    private void send(String message) {
        if (this.player.hasDisconnected()) {
            return;
        }

        try {
            this.player.sendSystemMessage(Component.literal(message));
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.warn("MaxY loadtest could not send a chat message", throwable);
        }
    }

    private void complete() {
        this.finished = true;
        SCHEDULED_STEPS.clear();
        running = false;
        runningServer = null;
        if (activeTest == this) {
            activeTest = null;
        }
        stopSampling();

        boolean pass = this.failures == 0
                && this.activeEntities == this.count
                && this.activeSectionActive
                && this.outEntities == 0
                && !this.outSectionActive
                && this.restoredEntities == this.count
                && this.restoredSectionActive;
        String verdict = pass ? "PASS" : "FAIL";
        String summary = "count=" + this.count
                + " active: entities=" + this.activeEntities + "/" + this.count
                + " sectionActive=" + this.activeSectionActive
                + " avgTickMs=" + formatMs(this.activeAvgMs)
                + "; moved-out: entities=" + this.outEntities
                + " sectionActive=" + this.outSectionActive
                + " avgTickMs=" + formatMs(this.outAvgMs)
                + "; restored: entities=" + this.restoredEntities + "/" + this.count
                + " sectionActive=" + this.restoredSectionActive
                + " avgTickMs=" + formatMs(this.restoredAvgMs)
                + "; " + formatLoadProof(this.loadProof);

        MaxYMod.LOGGER.info("MaxY loadtest: {} {}", verdict, summary);
        send("MaxY loadtest: " + verdict);
        send("[MaxY loadtest] " + summary);
    }

    private static String formatLoadProof(SectionRuntime.LoadProof proof) {
        if (proof == null) {
            return "load proof: unavailable";
        }

        return "load proof: maxPerColumn=" + proof.maxActiveSectionsPerColumn()
                + "/" + proof.sectionsCount()
                + " columnsAtCapacity=" + proof.columnsAtCapacity()
                + " guardHits=" + proof.columnGuardHits();
    }

    private static String formatMs(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.3f", value) : "n/a";
    }

    private static int clampCount(int requestedCount) {
        return Math.max(MIN_COUNT, Math.min(MAX_COUNT, requestedCount));
    }

    private static int computeOutY(ServerLevel level) {
        int horizontalRadius = Math.max(0, level.getServer().getPlayerList().getViewDistance());
        int verticalRadius = Math.min(horizontalRadius, SectionRuntime.maxVerticalRadius(level.getSectionsCount()));
        int gap = Math.max(MIN_OUT_GAP, (verticalRadius + 2) * SectionPos.SECTION_SIZE);
        return Math.max(level.getMinBuildHeight() + 16, PLATFORM_Y - gap);
    }

    private static String format(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }

    private static String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return throwable.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static void failure(CommandSourceStack source, String message) {
        MaxYMod.LOGGER.warn("MaxY loadtest FAIL {}", message);
        source.sendFailure(Component.literal("MaxY loadtest: FAIL " + message));
    }

    private record ScheduledStep(long targetTick, Runnable action) {
    }

    private enum Stage {
        WARMUP(0),
        MEASURE_ACTIVE(20),
        MEASURE_ACTIVE_DONE(40),
        TELEPORT_OUT(0),
        WAIT_OUT(20),
        MEASURE_OUT(0),
        MEASURE_OUT_DONE(40),
        TELEPORT_BACK(0),
        WAIT_BACK(20),
        MEASURE_RESTORED(0),
        MEASURE_RESTORED_DONE(40),
        CLEANUP(0);

        private final int delayTicks;

        Stage(int delayTicks) {
            this.delayTicks = delayTicks;
        }
    }
}
