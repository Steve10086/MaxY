package com.maxy.client;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;
import com.maxy.section.SectionTable;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * TEMP diagnostics (far-ring flicker): samples what the client chunk cache really holds, whatever path put it there
 * (section batch, chunk packet, drop), per section as absent (0), held but only air (1) or held with blocks (2). A
 * section that had blocks and then is absent or air is a loss: absent with its column gone is a drop, absent with the
 * column held is a section released, air is a section replaced by an empty one. Client thread only.
 */
public final class ClientHeldProbe {
    private static final int RADIUS = 27;
    private static final int SAMPLE_TICKS = 2;

    private record Column(int[] ys, byte[] states) {
    }

    private static ClientLevel level;
    private static final Long2ObjectOpenHashMap<Column> HELD = new Long2ObjectOpenHashMap<>();
    private static final Long2IntOpenHashMap LOST = new Long2IntOpenHashMap();
    private static final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap LOST_AT = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private static long rapid;
    private static long lostReleased;
    private static long lostDropped;
    private static long lostToAir;
    private static long regained;
    private static int tick;
    private static long lastReport;
    private static long started;

    private ClientHeldProbe() {
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            level = null;
            return;
        }
        if (level != mc.level) {
            level = mc.level;
            HELD.clear();
            LOST.clear();
            LOST_AT.clear();
            rapid = 0;
            lostReleased = 0;
            lostDropped = 0;
            lostToAir = 0;
            regained = 0;
            started = System.currentTimeMillis();
        }
        if (USER_FLOW) {
            userFlow(mc);
        }
        if (++tick % SAMPLE_TICKS != 0) {
            return;
        }
        ChunkPos center = mc.player.chunkPosition();
        int playerY = SectionPos.blockToSectionCoord(mc.player.getY());
        for (int dz = -RADIUS; dz <= RADIUS; dz++) {
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                int x = center.x + dx;
                int z = center.z + dz;
                long key = ChunkPos.asLong(x, z);
                Column before = HELD.get(key);
                Column now = null;
                boolean columnPresent = false;
                if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) instanceof ChunkAccess chunk) {
                    columnPresent = true;
                    SectionTable table = ColumnSections.table(chunk);
                    if (table != null) {
                        int[] ys = table.ys();
                        byte[] states = new byte[ys.length];
                        for (int i = 0; i < ys.length; i++) {
                            var section = table.get(ys[i]);
                            states[i] = (byte) (section == null ? 0 : section.hasOnlyAir() ? 1 : 2);
                        }
                        now = new Column(ys, states);
                    }
                }
                if (before == null && now == null) {
                    continue;
                }
                diff(x, z, before, now, columnPresent, center, playerY);
                if (now == null || now.ys.length == 0) {
                    HELD.remove(key);
                } else {
                    HELD.put(key, now);
                }
            }
        }
        report();
        renderReport(center, playerY);
        serverDiff(mc);
    }

    private static void diff(int x, int z, Column before, Column now, boolean columnPresent, ChunkPos center, int playerY) {
        int[] beforeYs = before == null ? new int[0] : before.ys;
        int[] nowYs = now == null ? new int[0] : now.ys;
        int i = 0;
        int j = 0;
        while (i < beforeYs.length || j < nowYs.length) {
            int y;
            int was = 0;
            int is = 0;
            if (j >= nowYs.length || (i < beforeYs.length && beforeYs[i] < nowYs[j])) {
                y = beforeYs[i];
                was = before.states[i++];
            } else if (i >= beforeYs.length || nowYs[j] < beforeYs[i]) {
                y = nowYs[j];
                is = now.states[j++];
            } else {
                y = nowYs[j];
                was = before.states[i++];
                is = now.states[j++];
            }
            long pos = SectionPos.asLong(x, y, z);
            if (was == 2 && is < 2) {
                int count = LOST.addTo(pos, 1) + 1;
                String how;
                if (is == 1) {
                    lostToAir++;
                    how = "replaced by air";
                } else if (columnPresent) {
                    lostReleased++;
                    how = "released, column held";
                } else {
                    lostDropped++;
                    how = "column gone";
                }
                long nowMs = System.currentTimeMillis();
                long previous = LOST_AT.put(pos, nowMs);
                if (previous != 0 && nowMs - previous < 8_000) {
                    rapid++;
                    if (rapid <= 200 || rapid % 500 == 0) {
                        MaxYMod.LOGGER.info("RAPIDLOSS section {},{},{} lost again after {} ms (#{}, {}), player section {},{},{}", x, y, z,
                                nowMs - previous, count, how, center.x, playerY, center.z);
                    }
                }
            } else if (was < 2 && is == 2 && LOST.containsKey(pos)) {
                regained++;
            }
        }
    }

    private static long lastDiff;

    /** TEMP: the integrated server's holdings against what this client really holds. */
    private static void serverDiff(Minecraft mc) {
        long now = System.currentTimeMillis();
        net.minecraft.server.MinecraftServer server = mc.getSingleplayerServer();
        if (now - lastDiff < 10_000 || server == null || mc.player == null) {
            return;
        }
        lastDiff = now;
        java.util.UUID id = mc.player.getUUID();
        ClientLevel clientLevel = level;
        server.execute(() -> {
            for (net.minecraft.server.level.ServerLevel serverLevel : server.getAllLevels()) {
                com.maxy.section.SectionRuntime runtime = com.maxy.section.SectionRuntime.get(serverLevel);
                if (runtime == null || serverLevel.getPlayerByUUID(id) == null) {
                    continue;
                }
                MaxYMod.LOGGER.info(runtime.farRangeAudit(id));
                MaxYMod.LOGGER.info(runtime.clientDiffReport(id,
                        pos -> {
                            if (clientLevel.getChunkSource().getChunk(SectionPos.x(pos), SectionPos.z(pos), ChunkStatus.FULL, false)
                                    instanceof ChunkAccess chunk) {
                                return ColumnSections.peek(chunk, SectionPos.y(pos)) != null;
                            }
                            return false;
                        },
                        pos -> clientLevel.getChunkSource().getChunk(SectionPos.x(pos), SectionPos.z(pos), ChunkStatus.FULL, false) != null));
            }
        });
    }

    private static final boolean USER_FLOW = Boolean.getBoolean("maxy.userflow");
    private static int flowTicks;

    /**
     * TEMP: what the player does by hand, through the real input path: joins and waits, closes the video settings with
     * inner 3 (what leaving the screen does: options broadcast, rings sent), then flies forward, up and down.
     */
    private static void userFlow(Minecraft mc) {
        int t = ++flowTicks;
        var options = mc.options;
        if (t == 1800) {
            MaxYMod.LOGGER.info("USERFLOW video settings closed with inner 3");
            options.renderDistance().set(3);
            options.save();
            options.broadcastOptions();
            ViewRingSettings.sendToServer();
        } else if (t == 2400) {
            MaxYMod.LOGGER.info("USERFLOW creative flight on");
            mc.player.connection.sendCommand("gamemode creative");
        } else if (t == 2440) {
            mc.player.getAbilities().flying = true;
            mc.player.onUpdateAbilities();
        }
        boolean forward = (t >= 99999 && t < 2900) || (t >= 3900 && t < 4300);
        boolean up = (t >= 2900 && t < 3100) || (t >= 3300 && t < 3500) || (t >= 4300 && t < 4500);
        boolean down = (t >= 3100 && t < 3300) || (t >= 3500 && t < 3700) || (t >= 4500 && t < 4700);
        if (t >= 99999) {
            options.keyUp.setDown(forward);
            options.keyJump.setDown(up);
            options.keyShift.setDown(down);
        }
        if (t == 40) {
            mc.player.connection.sendCommand("tp @s 782.8 153.6 469.2 0 0");
        }
        int[][] views = {{800, 0}, {1000, 90}, {1200, 180}, {1400, 270}, {2000, 0}, {2150, 90}, {2300, 180}, {2450, 270}};
        for (int[] view : views) {
            if (t == view[0]) {
                mc.player.setYRot(view[1]);
                mc.player.setXRot(0.0F);
            }
            if (t == view[0] + 60) {
                final int shot = t;
                final int yaw = view[1];
                net.minecraft.client.Screenshot.grab(mc.gameDirectory, "userflow_" + shot + "_yaw" + yaw + ".png", mc.getMainRenderTarget(),
                        message -> MaxYMod.LOGGER.info("USERFLOW screenshot {} yaw {}", shot, yaw));
            }
        }
        if (t == 2510 || t == 2900 || t == 3100 || t == 3900 || t == 4300 || t == 4500 || t == 4800) {
            MaxYMod.LOGGER.info("USERFLOW t={} pos={}", t, mc.player.position());
        }
    }

    private static long lastRender;

    /** TEMP: held sections with blocks that Sodium has no render section for, by Chebyshev distance of the column. */
    private static void renderReport(ChunkPos center, int playerY) {
        long now = System.currentTimeMillis();
        if (now - lastRender < 10_000) {
            return;
        }
        lastRender = now;
        int[] heldByDist = new int[40];
        int[] unrenderedByDist = new int[40];
        StringBuilder samples = new StringBuilder();
        int shown = 0;
        for (var entry : HELD.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int x = ChunkPos.getX(key);
            int z = ChunkPos.getZ(key);
            int dist = Math.min(39, Math.max(Math.abs(x - center.x), Math.abs(z - center.z)));
            int[] rendered = SodiumSections.renderedSections(x, z);
            Column column = entry.getValue();
            for (int i = 0; i < column.ys.length; i++) {
                if (column.states[i] != 2) {
                    continue;
                }
                heldByDist[dist]++;
                boolean has = false;
                if (rendered != null) {
                    for (int y : rendered) {
                        if (y == column.ys[i]) {
                            has = true;
                            break;
                        }
                    }
                }
                if (!has) {
                    unrenderedByDist[dist]++;
                    if (shown++ < 6) {
                        samples.append(" (").append(x).append(',').append(column.ys[i]).append(',').append(z).append(')');
                    }
                }
            }
        }
        // TEMP: what Sodium's cull draws this frame, of the held sections in front of the camera (a 40 degree cone).
        var look = Minecraft.getInstance().player.getLookAngle();
        var eye = Minecraft.getInstance().player.getEyePosition();
        int[] cone = new int[3];
        int[] drawn = new int[3];
        for (var entry : HELD.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int x = ChunkPos.getX(key);
            int z = ChunkPos.getZ(key);
            int dist = Math.max(Math.abs(x - center.x), Math.abs(z - center.z));
            int band = dist <= 3 ? 0 : dist <= 12 ? 1 : 2;
            Column column = entry.getValue();
            for (int i = 0; i < column.ys.length; i++) {
                if (column.states[i] != 2) {
                    continue;
                }
                double dx = x * 16 + 8 - eye.x;
                double dy = column.ys[i] * 16 + 8 - eye.y;
                double dz = z * 16 + 8 - eye.z;
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (len < 1 || (dx * look.x + dy * look.y + dz * look.z) / len < 0.77) {
                    continue;
                }
                cone[band]++;
                if (SodiumSections.visible(x, column.ys[i], z)) {
                    drawn[band]++;
                }
            }
        }
        MaxYMod.LOGGER.info("DRAWN player y={} pos={} yaw={} inCone near/mid/far={}/{}/{} drawnOfThose={}/{}/{} {}", playerY,
                Minecraft.getInstance().player.blockPosition(), Minecraft.getInstance().player.getYRot(), cone[0], cone[1], cone[2],
                drawn[0], drawn[1], drawn[2], SodiumSections.distances());
        int held = 0;
        int unrendered = 0;
        StringBuilder far = new StringBuilder();
        for (int d = 0; d < 40; d++) {
            held += heldByDist[d];
            unrendered += unrenderedByDist[d];
            if (unrenderedByDist[d] > 0) {
                far.append(' ').append(d).append(':').append(unrenderedByDist[d]).append('/').append(heldByDist[d]);
            }
        }
        MaxYMod.LOGGER.info("RENDERGAP player y={} heldWithBlocks={} noRenderSection={} byDistance{} samples{}", playerY, held, unrendered,
                far, samples);
    }

    private static void report() {
        long now = System.currentTimeMillis();
        if (now - lastReport < 10_000 || LOST.isEmpty()) {
            return;
        }
        lastReport = now;
        int max = 0;
        int twice = 0;
        for (int count : LOST.values()) {
            max = Math.max(max, count);
            if (count >= 2) {
                twice++;
            }
        }
        int held = 0;
        for (Column column : HELD.values()) {
            held += column.ys.length;
        }
        MaxYMod.LOGGER.info("CLIENTHELD t={}s held={} lostAtLeastOnce={} lostTwice={} maxLost={} released={} replacedByAir={} columnGone={} regained={} rapidLosses={}",
                (now - started) / 1000, held, LOST.size(), twice, max, lostReleased, lostToAir, lostDropped, regained, rapid);
    }
}
