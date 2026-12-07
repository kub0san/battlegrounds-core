package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure, server-free work queue: one persistent per-chunk record (phase + cursor), one progress metric. */
final class ArenaRestoreQueue {

    enum Phase { RECONCILE, VERIFY, COMPLETE, FAILED }

    record Dispatch(ChunkPos pos, List<Long> writes) { }

    /** One persistent per-chunk work record: phase plus a cursor over the chunk positions. */
    static final class Chunk {
        final ChunkPos pos;
        final List<Long> positions;
        int cursor;
        Phase phase = Phase.RECONCILE;

        Chunk(ChunkPos pos, List<Long> positions) {
            this.pos = pos;
            this.positions = positions;
        }
    }

    private final Map<ChunkPos, Chunk> chunks = new LinkedHashMap<>();
    private int verified;
    private int totalPositions;
    private boolean failed;
    private boolean cancelled;

    void reset() {
        chunks.clear();
        verified = 0;
        totalPositions = 0;
        failed = false;
        cancelled = false;
    }

    /** Enqueues one chunk's snapshot cells. Call once per chunk, before any dispatch. */
    void enqueue(ChunkPos pos, Collection<Long> positions) {
        if (pos == null || positions == null || positions.isEmpty()) return;
        List<Long> pending = positions instanceof List<Long> list ? list : new ArrayList<>(positions);
        if (chunks.containsKey(pos)) return;
        chunks.put(pos, new Chunk(pos, pending));
        totalPositions += pending.size();
    }

    /**
     * Picks the next bounded slice for the first chunk that may dispatch: a RECONCILE-phase chunk
     * whose cursor is not exhausted and that has no in-flight load. The slice is a view of the
     * chunk position list from the cursor; the cursor only advances for done cells.
     */
    Dispatch next(int blockCap, Set<ChunkPos> busyChunks) {
        if (failed || cancelled) return null;
        int cap = Math.max(1, blockCap);
        for (Chunk chunk : chunks.values()) {
            if (chunk.phase != Phase.RECONCILE || chunk.cursor >= chunk.positions.size()) continue;
            if (busyChunks != null && busyChunks.contains(chunk.pos)) continue;
            long endLong = Math.min((long) chunk.positions.size(), (long) chunk.cursor + cap);
            return new Dispatch(chunk.pos, chunk.positions.subList(chunk.cursor, (int) endLong));
        }
        return null;
    }

    /** True when some chunk can still take a reconcile dispatch slice. */
    boolean hasDispatchable(Set<ChunkPos> busyChunks) {
        if (failed || cancelled) return false;
        for (Chunk chunk : chunks.values()) {
            if (chunk.phase != Phase.RECONCILE || chunk.cursor >= chunk.positions.size()) continue;
            if (busyChunks != null && busyChunks.contains(chunk.pos)) continue;
            return true;
        }
        return false;
    }

    /**
     * Advances the cursor by the cells whose compare/write work is done. A cell is done only
     * after its state was read and its write decision was taken; a budget deferral leaves the
     * cursor where it is.
     */
    void advance(ChunkPos pos, int count) {
        Chunk chunk = chunks.get(pos);
        if (chunk == null || chunk.phase != Phase.RECONCILE || count <= 0) return;
        int remaining = chunk.positions.size() - chunk.cursor;
        if (count > remaining) count = remaining;
        chunk.cursor += count;
        if (chunk.cursor >= chunk.positions.size()) chunk.phase = Phase.VERIFY;
    }

    /**
     * Records a chunk reaching COMPLETE: its cells count toward progress exactly once. Only
     * reachable after the whole chunk (every position reconciled and a clean verify pass).
     */
    void recordChunkDone(ChunkPos pos) {
        Chunk chunk = chunks.get(pos);
        if (chunk == null || chunk.phase != Phase.VERIFY) return;
        chunk.phase = Phase.COMPLETE;
        verified += chunk.positions.size();
    }

    void fail() {
        failed = true;
    }

    Phase phaseOf(ChunkPos pos) {
        Chunk chunk = chunks.get(pos);
        return chunk == null ? null : chunk.phase;
    }

    boolean allChunksComplete() {
        for (Chunk chunk : chunks.values()) {
            if (chunk.phase != Phase.COMPLETE) return false;
        }
        return true;
    }

    int verifiedCount() {
        return verified;
    }

    int totalPositions() {
        return totalPositions;
    }

    boolean failed() {
        return failed;
    }

    boolean cancelled() {
        return cancelled;
    }

    void cancel() {
        cancelled = true;
    }

    /** Verified over all snapshot cells, never above 100. Failures cap below 100. */
    int progressPercent() {
        int percent = (int) Math.min(100L, verified * 100L / Math.max(1L, totalPositions));
        return failed ? Math.min(99, percent) : percent;
    }
}
