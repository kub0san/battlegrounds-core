package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.config.PluginSettings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Pure budget and ticket seams for the restore engine. Nothing here touches Bukkit.
 */
public final class ArenaChunkWork {

    private ArenaChunkWork() {
    }

    /** Snapshot of the live restore tuning, derived once per restore step. */
    public record Policy(int msPerTick, int blocksPerTick, int chunksPerTick) {
        public static Policy from(PluginSettings config) {
            PluginSettings live = config == null ? PluginSettings.defaults() : config;
            return new Policy(
                    Math.max(1, live.restoreMsPerTick()),
                    Math.max(1, live.restoreBlocksPerTick()),
                    Math.max(1, live.restoreChunksPerTick()));
        }
    }

    /** Per-tick millisecond guard plus independent block and chunk caps. */
    public static final class WorkBudget {
        private final long maxNanos;
        private final int blockCap;
        private final int chunkCap;
        private final LongSupplier nanoClock;
        private long tickStart;
        private int blocks;
        private int chunks;

        public WorkBudget(int msPerTick, int blocksPerTick, int chunksPerTick, LongSupplier nanoClock) {
            this.maxNanos = Math.max(1, msPerTick) * 1_000_000L;
            this.blockCap = Math.max(1, blocksPerTick);
            this.chunkCap = Math.max(1, chunksPerTick);
            this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
        }

        public void beginTick() {
            tickStart = nanoClock.getAsLong();
            blocks = 0;
            chunks = 0;
        }

        public boolean canContinue() {
            return nanoClock.getAsLong() - tickStart < maxNanos;
        }

        public boolean canWriteBlock() {
            return blocks < blockCap && canContinue();
        }

        public void recordBlock() {
            blocks++;
        }

        public boolean canStartChunk() {
            return chunks < chunkCap && canContinue();
        }

        public void recordChunk() {
            chunks++;
        }

        public int blocksThisTick() {
            return blocks;
        }

        public int chunksThisTick() {
            return chunks;
        }
    }

    /** A ticket ledger that acquires and releases keyed tickets, one lease per acquire. */
    public static final class TicketLedger<K> {

        /** A ticket lease: closing it releases exactly the ticket(s) it acquired. */
        public interface Lease {
            void close();
        }

        private final Consumer<K> acquire;
        private final Consumer<K> release;
        private final Map<K, Integer> refCounts = new HashMap<>();
        private final Set<TicketLease> openLeases = new LinkedHashSet<>();

        public TicketLedger(Consumer<K> acquire, Consumer<K> release) {
            this.acquire = acquire;
            this.release = release;
        }

        /** Acquires one ticket for {@code key}; the returned lease closes only this acquisition. */
        public Lease acquire(K key) {
            if (key == null) throw new NullPointerException("key");
            int count = refCounts.getOrDefault(key, 0);
            if (count == 0) acquire.accept(key);
            refCounts.put(key, count + 1);
            TicketLease lease = new TicketLease(key);
            openLeases.add(lease);
            return lease;
        }

        public void release(Lease lease) {
            if (lease != null) lease.close();
        }

        /**
         * Closes every open lease, attempting each one even after a failure.
         *
         * @return keys whose release failed; those leases stay tracked so a retry is possible and
         * {@link #heldCount()} never claims a failed release succeeded
         */
        public List<K> releaseAll() {
            List<K> failed = new ArrayList<>();
            for (TicketLease lease : new ArrayList<>(openLeases)) {
                try {
                    lease.close();
                } catch (RuntimeException e) {
                    failed.add(lease.key);
                }
            }
            return failed;
        }

        public int heldCount() {
            return openLeases.size();
        }

        public boolean holds(K key) {
            return refCounts.getOrDefault(key, 0) > 0;
        }

        private void close(TicketLease lease) {
            if (lease.closed) return;
            int count = refCounts.getOrDefault(lease.key, 0);
            if (count <= 1) {
                release.accept(lease.key); // may throw: state stays intact for a retry
                refCounts.remove(lease.key);
            } else {
                refCounts.put(lease.key, count - 1);
            }
            lease.closed = true;
            openLeases.remove(lease);
        }

        private final class TicketLease implements Lease {
            private final K key;
            private boolean closed;

            private TicketLease(K key) {
                this.key = key;
            }

            @Override
            public void close() {
                ArenaChunkWork.TicketLedger.this.close(this);
            }
        }
    }
}
