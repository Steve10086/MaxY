package com.maxy.section;

import com.maxy.MaxYMod;

import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * TEMP (12.60): records every player-type ticket add and remove, by position and by caller, and reports the live
 * tickets (net adds per position), their distance to the nearest player, and the top callers. Read-only.
 */
public final class PlayerTicketTrace {
    private static final Long2IntOpenHashMap NET = new Long2IntOpenHashMap();
    private static final Map<String, long[]> CALLERS = new HashMap<>();
    private static long adds;
    private static long removes;

    private PlayerTicketTrace() {
    }

    public static synchronized void record(boolean add, long pos, String ticketType) {
        if (!"player".equals(ticketType)) {
            return;
        }
        if (add) {
            adds++;
            NET.addTo(pos, 1);
        } else {
            removes++;
            NET.addTo(pos, -1);
        }
        String key = (add ? "+" : "-") + callerKey();
        CALLERS.computeIfAbsent(key, k -> new long[1])[0]++;
    }

    /** The first three frames that are not the ticket methods themselves or the trace. */
    private static String callerKey() {
        StringBuilder key = new StringBuilder();
        int frames = 0;
        for (StackTraceElement element : Thread.currentThread().getStackTrace()) {
            String cls = element.getClassName();
            String method = element.getMethodName();
            if (cls.startsWith("java.") || cls.contains("PlayerTicketTrace") || cls.contains(".mixin.")
                    || method.equals("addTicket") || method.equals("removeTicket") || method.equals("getStackTrace")
                    || method.startsWith("maxy$") || cls.startsWith("org.spongepowered")) {
                continue;
            }
            if (frames > 0) {
                key.append(" < ");
            }
            key.append(cls.replaceAll("^.*\\.", "")).append('.').append(method).append(':').append(element.getLineNumber());
            frames++;
            if (frames == 3) {
                break;
            }
        }
        return key.toString();
    }

    /** Reports the live player tickets; called from the lifecycle report every 400 ticks. */
    public static synchronized void report() {
        int live = 0;
        int duplicates = 0;
        int negative = 0;
        int[] bins = new int[5]; // distance to the nearest player: 0-8, 9-14, 15-20, 21-32, 33+
        List<ServerPlayer> players = new ArrayList<>();
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            players.addAll(server.getPlayerList().getPlayers());
        }
        for (Long2IntMap.Entry entry : NET.long2IntEntrySet()) {
            int net = entry.getIntValue();
            if (net < 0) {
                negative++;
                continue;
            }
            if (net == 0) {
                continue;
            }
            live++;
            if (net > 1) {
                duplicates++;
            }
            long pos = entry.getLongKey();
            int cx = ChunkPos.getX(pos);
            int cz = ChunkPos.getZ(pos);
            int nearest = Integer.MAX_VALUE;
            for (ServerPlayer player : players) {
                ChunkPos at = player.chunkPosition();
                nearest = Math.min(nearest, Math.max(Math.abs(cx - at.x), Math.abs(cz - at.z)));
            }
            int bin = nearest <= 8 ? 0 : nearest <= 14 ? 1 : nearest <= 20 ? 2 : nearest <= 32 ? 3 : 4;
            bins[bin]++;
        }
        MaxYMod.LOGGER.info("PTICKET adds={} removes={} live={} duplicates={} negative={} players={} dist[0-8]={} [9-14]={} [15-20]={} [21-32]={} [33+]={}",
                adds, removes, live, duplicates, negative, players.size(), bins[0], bins[1], bins[2], bins[3], bins[4]);
        List<Map.Entry<String, long[]>> top = new ArrayList<>(CALLERS.entrySet());
        top.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        for (int i = 0; i < Math.min(6, top.size()); i++) {
            MaxYMod.LOGGER.info("PTICKET caller {} count={}", top.get(i).getKey(), top.get(i).getValue()[0]);
        }
    }
}
