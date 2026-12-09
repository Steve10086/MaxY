package com.maxy.selftest;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.mojang.authlib.GameProfile;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dev, on a fresh world: {@code /maxy ringorder <blockX> <blockY> <blockZ> <boxRadius> <stages>}. One fake player goes
 * through the stages {@code offsetChunks/inner/outer/far,...} (east of the target, with those rings), each until its
 * view stops changing. The first stage logs what every ring generated ({@code RINGAUDIT}); after the last one the
 * sections within boxRadius of the target are hashed ({@code RINGORDER total}). Two runs on copies of one world, one
 * straight to the inner ring and one through the far and outer rings first, must print the same hash.
 */
public final class MaxYRingOrder {
    private static final int STABLE_TICKS = 400;
    private static final int MAX_STAGE_TICKS = 12_000;

    private static MinecraftServer server;
    private static ServerLevel level;
    private static SectionRuntime runtime;
    private static ServerPlayer player;
    private static String[] stages;
    private static int stage;
    private static int[] rings;
    private static int x;
    private static int y;
    private static int z;
    private static int radius;
    private static long stageStart;
    private static long lastChange;
    private static String signature = "";

    private MaxYRingOrder() {
    }

    public static boolean active() {
        return player != null;
    }

    public static int start(CommandSourceStack source, int blockX, int blockY, int blockZ, int boxRadius, String list) {
        level = source.getLevel();
        runtime = SectionRuntime.get(level);
        if (runtime == null || active()) {
            source.sendFailure(Component.literal("RINGORDER needs a section level and no other run"));
            return 0;
        }
        server = source.getServer();
        // Fluid, random and scheduled ticks off: what is compared is generation, not what ran afterwards.
        server.tickRateManager().setFrozen(true);
        server.getPlayerList().setViewDistance(32);
        x = blockX;
        y = blockY;
        z = blockZ;
        radius = boxRadius;
        stages = list.split(",");
        stage = 0;
        player = FakePlayerFactory.get(level, new GameProfile(
                UUID.nameUUIDFromBytes("maxy-ringorder".getBytes(StandardCharsets.UTF_8)), "MaxYRingOrder"));
        enterStage(true);
        return 1;
    }

    private static void enterStage(boolean add) {
        String[] parts = stages[stage].trim().split("/");
        rings = new int[] {Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3])};
        MaxYViewTest.setRequestedViewDistance(player, rings[2]);
        player.setPos(x + 16 * Integer.parseInt(parts[0]) + 0.5D, y, z + 0.5D);
        if (add) {
            level.addNewPlayer(player);
        } else {
            level.getChunkSource().move(player);
        }
        runtime.setClientViewRings(player.getUUID(), rings[0], rings[1], rings[2]);
        stageStart = lastChange = server.getTickCount();
        signature = "";
        log("RINGORDER stage " + stage + " " + stages[stage]);
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        if (player == null || event.getServer() != server || server.getTickCount() % 10 != 0) {
            return;
        }
        long now = server.getTickCount();
        SectionRuntime.ViewReport report = runtime.viewReport(player.getUUID());
        SectionRuntime.FrontStats front = runtime.frontStats();
        long completed;
        synchronized (runtime.deferredWriteBus()) {
            completed = runtime.deferredWriteBus().marks().completedCount();
        }
        String next = report + " " + front.inFlightTotal() + " " + front.waitingView() + " " + completed;
        if (!next.equals(signature)) {
            signature = next;
            lastChange = now;
        }
        boolean settled = now - lastChange >= STABLE_TICKS && report != null && report.pendingFarColumns() == 0
                && front.inFlightTotal() == 0 && front.waitingView() == 0;
        if (!settled && now - stageStart < MAX_STAGE_TICKS) {
            return;
        }
        log("RINGORDER stage " + stage + (settled ? " settled" : " TIMEOUT") + " box completed " + completedInBox()
                + "/" + (long) Math.pow(2 * radius + 1, 3) + " " + report);
        if (stage == 0) {
            log("RINGAUDIT " + runtime.ringAudit(player.getUUID()));
        }
        if (++stage < stages.length) {
            enterStage(false);
        } else {
            finish();
        }
    }

    private static int completedInBox() {
        int[] count = {0};
        forBox((sx, sy, sz) -> {
            synchronized (runtime.deferredWriteBus()) {
                count[0] += runtime.deferredWriteBus().marks().completed(SectionPos.asLong(sx, sy, sz)) ? 1 : 0;
            }
        });
        return count[0];
    }

    private interface SectionVisitor {
        void visit(int sx, int sy, int sz);
    }

    private static void forBox(SectionVisitor visitor) {
        for (int sx = (x >> 4) - radius; sx <= (x >> 4) + radius; sx++) {
            for (int sz = (z >> 4) - radius; sz <= (z >> 4) + radius; sz++) {
                for (int sy = (y >> 4) - radius; sy <= (y >> 4) + radius; sy++) {
                    visitor.visit(sx, sy, sz);
                }
            }
        }
    }

    private static void finish() {
        long[] total = {0, 0, 0};
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        forBox((sx, sy, sz) -> {
            long hash = 1125899906842597L;
            for (int i = 0; i < 4096; i++) {
                pos.set(sx * 16 + (i & 15), sy * 16 + (i >> 8), sz * 16 + (i >> 4 & 15));
                int id = Block.BLOCK_STATE_REGISTRY.getId(level.getBlockState(pos));
                hash = hash * 1099511628211L + id;
                total[2] += level.getBlockState(pos).isAir() ? 0 : 1;
            }
            log("RINGORDER section " + sx + " " + sy + " " + sz + " " + Long.toHexString(hash));
            total[0] = total[0] * 31 + hash;
            total[1]++;
        });
        log("RINGORDER total " + total[1] + " sections " + total[2] + " blocks hash " + Long.toHexString(total[0]));
        runtime.removeView(player.getUUID());
        level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        server.tickRateManager().setFrozen(false);
        player = null;
    }

    private static void log(String line) {
        MaxYMod.LOGGER.info(line);
    }
}
