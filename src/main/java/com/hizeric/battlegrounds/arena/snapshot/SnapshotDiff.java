package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.BlockEntityRecord;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure comparison of two snapshots over identical bounds. Used to preview a staged capture before
 * it replaces the baseline: how many blocks would change, where, and into what.
 */
public final class SnapshotDiff {

    public record Transition(String from, String to, long count) {
    }

    /** Block entities keyed by position: {@code added} exist only in the new snapshot, etc. */
    public record BlockEntityDelta(int added, int removed, int changed) {
    }

    public record Report(long changedBlocks, BlockPosition changedMin, BlockPosition changedMax,
                         List<Transition> topTransitions, BlockEntityDelta blockEntities) {

        public boolean identical() {
            return changedBlocks == 0 && blockEntities.added() == 0
                    && blockEntities.removed() == 0 && blockEntities.changed() == 0;
        }
    }

    private SnapshotDiff() {
    }

    public static Report compare(ArenaSnapshot before, ArenaSnapshot after, int topN) {
        if (before.minX() != after.minX() || before.minY() != after.minY() || before.minZ() != after.minZ()
                || before.maxX() != after.maxX() || before.maxY() != after.maxY() || before.maxZ() != after.maxZ()) {
            throw new IllegalArgumentException("snapshots cover different bounds; compare requires identical regions");
        }
        // Map each state of the new palette to the equivalent index in the old palette (or -1). A cell
        // changed exactly when that mapped index differs from the old cell: pure integer work, no strings.
        Map<String, Integer> beforeIndex = new HashMap<>();
        for (int i = 0; i < before.palette().size(); i++) beforeIndex.put(before.palette().get(i), i);
        int[] equivalent = new int[after.palette().size()];
        for (int j = 0; j < equivalent.length; j++) {
            Integer index = beforeIndex.get(after.palette().get(j));
            equivalent[j] = index == null ? -1 : index;
        }

        long changed = 0;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        Map<Long, long[]> counts = new HashMap<>();

        for (ChunkPos pos : after.chunkPositions()) {
            ArenaSnapshot.ChunkCells a = before.chunkCellsView(pos);
            ArenaSnapshot.ChunkCells b = after.chunkCellsView(pos);
            int x0 = Math.max(after.minX(), pos.x() * ArenaSnapshot.CHUNK_SIZE);
            int z0 = Math.max(after.minZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE);
            int xSpan = Math.min(after.maxX(), pos.x() * ArenaSnapshot.CHUNK_SIZE + 15) - x0 + 1;
            int zSpan = Math.min(after.maxZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE + 15) - z0 + 1;
            int layer = xSpan * zSpan;
            for (int i = 0; i < b.size(); i++) {
                int fromIndex = a.get(i);
                int toIndex = b.get(i);
                if (equivalent[toIndex] == fromIndex) continue;
                changed++;
                int x = x0 + i % xSpan;
                int z = z0 + (i / xSpan) % zSpan;
                int y = after.minY() + i / layer;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                if (z < minZ) minZ = z;
                if (z > maxZ) maxZ = z;
                counts.computeIfAbsent(((long) fromIndex << 32) | toIndex, k -> new long[1])[0]++;
            }
        }

        List<Transition> top = new ArrayList<>();
        counts.entrySet().stream()
                .sorted((x, y) -> Long.compare(y.getValue()[0], x.getValue()[0]))
                .limit(Math.max(0, topN))
                .forEach(e -> top.add(new Transition(
                        before.palette().get((int) (e.getKey() >> 32)),
                        after.palette().get((int) (long) e.getKey()),
                        e.getValue()[0])));

        return new Report(changed,
                changed == 0 ? null : new BlockPosition(minX, minY, minZ),
                changed == 0 ? null : new BlockPosition(maxX, maxY, maxZ),
                List.copyOf(top),
                blockEntityDelta(before, after));
    }

    private static BlockEntityDelta blockEntityDelta(ArenaSnapshot before, ArenaSnapshot after) {
        Map<String, BlockEntityRecord> old = new HashMap<>();
        for (BlockEntityRecord r : before.blockEntities()) old.put(key(r), r);
        int added = 0, changed = 0;
        for (BlockEntityRecord r : after.blockEntities()) {
            BlockEntityRecord previous = old.remove(key(r));
            if (previous == null) added++;
            else if (!Arrays.equals(previous.data(), r.data())) changed++;
        }
        return new BlockEntityDelta(added, old.size(), changed);
    }

    private static String key(BlockEntityRecord r) {
        return r.x() + "," + r.y() + "," + r.z();
    }
}
