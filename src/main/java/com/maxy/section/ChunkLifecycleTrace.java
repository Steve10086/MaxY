package com.maxy.section;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkMapStopAccessor;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;

/**
 * TEMP (12.59): per-holder lifetime in the chunk map's lists. Samples every SAMPLE ticks, records the first tick at
 * which each position appears in updatingChunkMap / toDrop / pendingUnloads and the age since then, and reports the
 * oldest entries with their coordinates every REPORT ticks. Read-only. Remove after the investigation.
 */
public final class ChunkLifecycleTrace {
    private static final int SAMPLE = 5;
    private static final int REPORT = 400;
    private static final String[] NAMES = {"updating", "toDrop", "pending"};
    private static final Long2IntOpenHashMap[] SINCE = {new Long2IntOpenHashMap(), new Long2IntOpenHashMap(),
        new Long2IntOpenHashMap()};
    private static long tick;
    /** Every dimension's ChunkMap ticks; only the one holding the most holders (the overworld in the walk) is sampled. */
    private static ChunkMap target;
    private static int targetSize = -1;

    private ChunkLifecycleTrace() {
    }

    public static synchronized void sample(ChunkMap map) {
        ChunkMapStopAccessor access = (ChunkMapStopAccessor) (Object) map;
        int size = access.maxy$updatingChunkMap().size();
        if (map != target) {
            if (size <= targetSize) {
                return;
            }
            target = map;
            for (Long2IntOpenHashMap since : SINCE) {
                since.clear();
            }
            tick = 0;
        }
        targetSize = size;
        tick++;
        if (tick % SAMPLE != 0) {
            return;
        }
        LongSet[] now = {access.maxy$updatingChunkMap().keySet(), access.maxy$toDrop(),
            access.maxy$pendingUnloads().keySet()};
        for (int i = 0; i < 3; i++) {
            Long2IntOpenHashMap since = SINCE[i];
            LongArrayList gone = new LongArrayList();
            for (long key : since.keySet()) {
                if (!now[i].contains(key)) {
                    gone.add(key);
                }
            }
            for (long key : gone) {
                since.remove(key);
            }
            for (long key : now[i]) {
                since.putIfAbsent(key, (int) tick);
            }
        }
        if (tick % REPORT == 0) {
            report(map, access, now);
        }
    }

    private static void report(ChunkMap map, ChunkMapStopAccessor access, LongSet[] now) {
        StringBuilder line = new StringBuilder("LIFE tick=" + tick + " unloadQueue=" + access.maxy$unloadQueue().size());
        for (int i = 0; i < 3; i++) {
            Long2IntOpenHashMap since = SINCE[i];
            int old = 0;
            int oldest1000 = 0;
            for (long key : since.keySet()) {
                int age = (int) (tick - since.get(key));
                if (age >= 1000) {
                    oldest1000++;
                }
                if (age >= 400) {
                    old++;
                }
            }
            line.append(' ').append(NAMES[i]).append("=").append(now[i].size())
                    .append("(>=400t:").append(old).append(",>=1000t:").append(oldest1000).append(')');
        }
        MaxYMod.LOGGER.info("{}", line);
        // Ticket levels of the holders in updatingChunkMap, and where the loaded threshold sits.
        int[] hist = new int[64];
        for (ChunkHolder holder : access.maxy$updatingChunkMap().values()) {
            hist[Math.min(63, Math.max(0, holder.getTicketLevel()))]++;
        }
        StringBuilder hs = new StringBuilder("LIFE hist");
        for (int lv = 0; lv < 64; lv++) {
            if (hist[lv] > 0) {
                hs.append(' ').append(lv).append(':').append(hist[lv]);
            }
        }
        hs.append(" MAX_LEVEL=").append(ChunkLevel.MAX_LEVEL).append(" isLoaded44=")
                .append(ChunkLevel.isLoaded(44)).append(" isLoaded45=").append(ChunkLevel.isLoaded(45))
                .append(" isLoaded46=").append(ChunkLevel.isLoaded(46));
        MaxYMod.LOGGER.info("{}", hs);
        PlayerTicketTrace.report();
        // The oldest entries of the lists, with coordinates and the holder state where it exists.
        for (int i = 0; i < 3; i++) {
            Long2IntOpenHashMap since = SINCE[i];
            java.util.List<Long> keys = new java.util.ArrayList<>(since.keySet());
            keys.sort(java.util.Comparator.comparingInt((Long key) -> since.get(key.longValue())));
            for (int k = 0; k < Math.min(8, keys.size()); k++) {
                long key = keys.get(k);
                ChunkHolder holder = access.maxy$updatingHolder(key);
                String state = holder == null ? "no-holder"
                        : "level=" + holder.getTicketLevel() + " refs=" + holder.getGenerationRefCount()
                                + " ready=" + holder.isReadyForSaving();
                MaxYMod.LOGGER.info("LIFE {} {} age={} {} inUpdating={} inToDrop={} inPending={}", NAMES[i],
                        new ChunkPos(key), tick - since.get(key), state,
                        access.maxy$updatingChunkMap().containsKey(key), access.maxy$toDrop().contains(key),
                        access.maxy$pendingUnloads().containsKey(key));
            }
        }
    }
}
