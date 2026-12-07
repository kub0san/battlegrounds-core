package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkCells;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;

import java.util.AbstractList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Pure, read-only snapshot helpers for the reconcile.
 *
 * <p>{@link #positionsView} is a lazy view of a chunk's region-clipped cells; {@link ChunkScan} is a
 * resumable world-vs-snapshot comparison of one chunk that never writes and reaches a verdict only
 * after every cell has been compared.</p>
 */
public final class ArenaVerification {

    @FunctionalInterface
    public interface StateProbe {
        String stateAt(int x, int y, int z);
    }

    private ArenaVerification() {
    }

    /** Immutable, lazily computed view of every region-clipped position in one chunk, in ZXY order. */
    public static List<Long> positionsView(ArenaSnapshot snapshot, ChunkPos pos) {
        if (snapshot == null || pos == null) return List.of();
        int x0 = Math.max(snapshot.minX(), pos.x() * ArenaSnapshot.CHUNK_SIZE);
        int x1 = Math.min(snapshot.maxX(), pos.x() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
        int z0 = Math.max(snapshot.minZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE);
        int z1 = Math.min(snapshot.maxZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
        int spanX = x1 - x0 + 1;
        int spanZ = z1 - z0 + 1;
        int minY = snapshot.minY();
        int size = snapshot.cellsInChunk(pos);
        return new AbstractList<>() {
            @Override
            public Long get(int index) {
                Objects.checkIndex(index, size);
                int x = x0 + index % spanX;
                int z = z0 + (index / spanX) % spanZ;
                int y = minY + index / (spanX * spanZ);
                return com.hizeric.battlegrounds.util.BlockKey.pack(x, y, z);
            }

            @Override
            public int size() {
                return size;
            }
        };
    }

    /** Resumable world-vs-snapshot comparison of one chunk. Main thread only. */
    public static final class ChunkScan {
        private final int x0, x1, z0, z1, y1;
        private final int minY, spanX, spanZ;
        private final ChunkCells cells;
        private final List<String> palette;
        private final Set<Long> mismatches = new LinkedHashSet<>();
        private int x, y, z;
        private boolean done;

        public ChunkScan(ArenaSnapshot snapshot, ChunkPos chunk) {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(chunk, "chunk");
            this.x0 = Math.max(snapshot.minX(), chunk.x() * ArenaSnapshot.CHUNK_SIZE);
            this.x1 = Math.min(snapshot.maxX(), chunk.x() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
            this.z0 = Math.max(snapshot.minZ(), chunk.z() * ArenaSnapshot.CHUNK_SIZE);
            this.z1 = Math.min(snapshot.maxZ(), chunk.z() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
            this.y1 = snapshot.maxY();
            this.minY = snapshot.minY();
            this.spanX = x1 - x0 + 1;
            this.spanZ = z1 - z0 + 1;
            this.cells = snapshot.chunkCellsView(chunk);
            this.palette = snapshot.palette();
            this.x = x0;
            this.y = minY;
            this.z = z0;
            this.done = x1 < x0 || z1 < z0 || spanX <= 0 || spanZ <= 0;
        }

        /**
         * Advances the scan.
         *
         * @param guaranteedBlocks cells compared before {@code mayContinue} is consulted at all,
         *                         so a nearly exhausted budget still makes forward progress
         * @return true when every cell has been compared (the verdict is final)
         */
        public boolean step(StateProbe world, BooleanSupplier mayContinue, int guaranteedBlocks) {
            if (done) return true;
            Objects.requireNonNull(world, "world");
            int sinceCheck = 0;
            int budgetFree = Math.max(0, guaranteedBlocks);
            while (!done) {
                if (budgetFree > 0) {
                    budgetFree--;
                } else if (mayContinue != null && (sinceCheck++ & 63) == 0
                        && !mayContinue.getAsBoolean()) {
                    return false;
                }
                if (!Objects.equals(targetAtCursor(), world.stateAt(x, y, z))) {
                    mismatches.add(com.hizeric.battlegrounds.util.BlockKey.pack(x, y, z));
                }
                if (++x > x1) {
                    x = x0;
                    if (++z > z1) {
                        z = z0;
                        if (++y > y1) done = true;
                    }
                }
            }
            return true;
        }

        private String targetAtCursor() {
            int offset = ((y - minY) * spanZ + (z - z0)) * spanX + (x - x0);
            if (cells == null || offset < 0 || offset >= cells.size()) return null;
            int paletteIndex = cells.get(offset);
            return paletteIndex >= 0 && paletteIndex < palette.size() ? palette.get(paletteIndex) : null;
        }

        public boolean done() {
            return done;
        }

        public Set<Long> mismatches() {
            return mismatches;
        }
    }
}
