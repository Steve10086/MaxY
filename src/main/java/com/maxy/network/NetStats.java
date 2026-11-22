package com.maxy.network;

import java.util.concurrent.atomic.AtomicLong;

import com.maxy.MaxYMod;

/**
 * Debug counters for section network traffic, on when the JVM runs with {@code -Dmaxy.netstat=true}
 * (the dev run configs pass it through {@code -PmaxyNetStat}). One line per flush on the server,
 * one per client batch with its handling time; off, every call is a flag check.
 */
public final class NetStats {
    public static final boolean ENABLED = Boolean.getBoolean("maxy.netstat");

    public static final AtomicLong BATCH_PACKETS = new AtomicLong();
    public static final AtomicLong BATCH_COLUMNS = new AtomicLong();
    public static final AtomicLong BATCH_BYTES = new AtomicLong();
    public static final AtomicLong LIGHT_PACKETS = new AtomicLong();

    private NetStats() {
    }

    public static void batchSent(int columns, int bytes) {
        BATCH_PACKETS.incrementAndGet();
        BATCH_COLUMNS.addAndGet(columns);
        BATCH_BYTES.addAndGet(bytes);
    }

    public static void lightSent() {
        LIGHT_PACKETS.incrementAndGet();
    }

    /** Logs the totals since the last call and resets them (once per flush). */
    public static void logFlush(String who) {
        if (!ENABLED) {
            return;
        }
        long packets = BATCH_PACKETS.getAndSet(0);
        long columns = BATCH_COLUMNS.getAndSet(0);
        long bytes = BATCH_BYTES.getAndSet(0);
        long light = LIGHT_PACKETS.getAndSet(0);
        if (packets + light > 0) {
            MaxYMod.LOGGER.info("MaxY netstat {}: batches={} columns={} bytes={} ({} KB/col) lightPackets={}",
                    who, packets, columns, bytes, columns == 0 ? 0 : bytes / columns / 1024.0, light);
        }
    }
}
