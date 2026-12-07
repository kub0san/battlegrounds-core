package com.hizeric.battlegrounds.arena.snapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A palette/index copy of a prepared arena. Pure data: no Bukkit types, no I/O, no world access.
 *
 * <p>Cells are stored per chunk in ZXY order (Y outermost, X innermost) over the region-clipped Y
 * span. Air is a normal palette entry and is written like any other state, so a restore can erase
 * player-placed blocks, not just repaint them.</p>
 */
public final class ArenaSnapshot {

    public static final String AIR = "minecraft:air";
    public static final int CHUNK_SIZE = 16;

    /** A chunk coordinate in the snapshot's own grid, not a Minecraft region file coordinate. */
    public record ChunkPos(int x, int z) implements Comparable<ChunkPos> {
        @Override
        public int compareTo(ChunkPos other) {
            int byX = Integer.compare(x, other.x);
            return byX != 0 ? byX : Integer.compare(z, other.z);
        }
    }

    /** Read-only access to one chunk's palette indices; the backing array never escapes. */
    public static final class ChunkCells {
        private final int[] values;

        private ChunkCells(int[] values) {
            this.values = values;
        }

        public int size() {
            return values.length;
        }

        public int get(int index) {
            return values[index];
        }
    }

    private final String mapId;
    private final String worldId;
    private final int minX, minY, minZ, maxX, maxY, maxZ;
    private final long capturedAt;
    private final List<String> palette;
    private final Map<ChunkPos, int[]> chunks;
    private final List<ChunkPos> chunkPositions;
    private final long contentFingerprint;

    public ArenaSnapshot(String mapId, String worldId,
                         int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                         long capturedAt, List<String> palette, Map<ChunkPos, int[]> chunks) {
        validateBounds(minX, minY, minZ, maxX, maxY, maxZ);
        this.mapId = mapId == null ? "" : mapId;
        this.worldId = worldId == null ? "" : worldId;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.capturedAt = capturedAt;
        this.palette = palette == null ? List.of() : List.copyOf(palette);

        Map<ChunkPos, int[]> sourceChunks = chunks == null ? Map.of() : chunks;
        List<Map.Entry<ChunkPos, int[]>> sorted = new ArrayList<>(sourceChunks.entrySet());
        sorted.sort(Map.Entry.comparingByKey());
        Map<ChunkPos, int[]> copy = new TreeMap<>();
        long fingerprint = fingerprintPrefix();
        for (Map.Entry<ChunkPos, int[]> entry : sorted) {
            int[] source = entry.getValue();
            int[] cells = new int[source.length];
            fingerprint = mix(fingerprint, entry.getKey().x());
            fingerprint = mix(fingerprint, entry.getKey().z());
            fingerprint = mix(fingerprint, source.length);
            for (int index = 0; index < source.length; index++) {
                cells[index] = source[index];
                fingerprint = mix(fingerprint, source[index]);
            }
            copy.put(entry.getKey(), cells);
        }
        this.chunks = Collections.unmodifiableMap(copy);
        this.chunkPositions = List.copyOf(copy.keySet());
        this.contentFingerprint = fingerprint;
    }

    public String mapId() {
        return mapId;
    }

    public String worldId() {
        return worldId;
    }

    public int minX() {
        return minX;
    }

    public int minY() {
        return minY;
    }

    public int minZ() {
        return minZ;
    }

    public int maxX() {
        return maxX;
    }

    public int maxY() {
        return maxY;
    }

    public int maxZ() {
        return maxZ;
    }

    public long capturedAt() {
        return capturedAt;
    }

    public List<String> palette() {
        return palette;
    }

    /**
     * Stable identity of the palette and block cells only (no map id, world, bounds or capture
     * time), so two captures of identical contents compare equal.
     */
    public long contentFingerprint() {
        return contentFingerprint;
    }

    public List<ChunkPos> chunkPositions() {
        return chunkPositions;
    }

    /** Defensive copy of every chunk's cells. The restore hot loop uses {@link #chunkCellsView}. */
    public Map<ChunkPos, int[]> chunks() {
        Map<ChunkPos, int[]> copy = new TreeMap<>();
        for (Map.Entry<ChunkPos, int[]> entry : chunks.entrySet()) {
            int[] cells = entry.getValue();
            copy.put(entry.getKey(), java.util.Arrays.copyOf(cells, cells.length));
        }
        return Collections.unmodifiableMap(copy);
    }

    public int[] cells(ChunkPos pos) {
        int[] cells = chunks.get(pos);
        return cells == null ? null : java.util.Arrays.copyOf(cells, cells.length);
    }

    public ChunkCells chunkCellsView(ChunkPos pos) {
        int[] values = chunks.get(pos);
        return values == null ? null : new ChunkCells(values);
    }

    public int cellsInChunk(ChunkPos pos) {
        return cellCount(minX, minY, minZ, maxX, maxY, maxZ, pos.x(), pos.z());
    }

    private long fingerprintPrefix() {
        long hash = 0xcbf29ce484222325L;
        hash = mix(hash, palette.size());
        for (String state : palette) hash = mix(hash, state);
        return hash;
    }

    private static long mix(long hash, String value) {
        if (value == null) return mix(hash, -1);
        hash = mix(hash, value.length());
        for (int index = 0; index < value.length(); index++) {
            hash ^= value.charAt(index);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    private static long mix(long hash, int value) {
        return (hash ^ (value & 0xffff_ffffL)) * 0x100000001b3L;
    }

    /** Rejects inverted or overflow-sized bounds before any int cell-count arithmetic. */
    static void validateBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("arena snapshot bounds are inverted");
        }
        if (totalCells(minX, minY, minZ, maxX, maxY, maxZ) > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("arena snapshot bounds exceed the int cell limit");
        }
    }

    private static long totalCells(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        long sx = (long) maxX - minX + 1L;
        long sy = (long) maxY - minY + 1L;
        long sz = (long) maxZ - minZ + 1L;
        if (sx <= 0 || sy <= 0 || sz <= 0) return 0L;
        if (sx > Integer.MAX_VALUE || sy > Integer.MAX_VALUE || sz > Integer.MAX_VALUE) return Long.MAX_VALUE;
        long xy = sx * sy;
        if (xy > Integer.MAX_VALUE) return Long.MAX_VALUE;
        return xy * sz;
    }

    public static int cellCount(int minX, int minY, int minZ,
                                int maxX, int maxY, int maxZ, int chunkX, int chunkZ) {
        long baseX = (long) chunkX * CHUNK_SIZE;
        long baseZ = (long) chunkZ * CHUNK_SIZE;
        int x0 = (int) Math.max((long) minX, Math.min((long) maxX, baseX));
        int x1 = (int) Math.max((long) minX, Math.min((long) maxX, baseX + CHUNK_SIZE - 1));
        int z0 = (int) Math.max((long) minZ, Math.min((long) maxZ, baseZ));
        int z1 = (int) Math.max((long) minZ, Math.min((long) maxZ, baseZ + CHUNK_SIZE - 1));
        if (x1 < x0 || z1 < z0) return 0;
        long sy = (long) maxY - minY + 1L;
        if (sy <= 0) return 0;
        long cells = ((long) x1 - x0 + 1L) * sy * ((long) z1 - z0 + 1L);
        if (cells > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("arena snapshot chunk cell count overflows int: " + cells);
        }
        return (int) cells;
    }

    /** Target block-state string at a world block position, or {@code null} outside the snapshot. */
    public String stateAt(int x, int y, int z) {
        if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) return null;
        ChunkPos pos = new ChunkPos(x >> 4, z >> 4);
        int[] cells = chunks.get(pos);
        if (cells == null) return null;

        int x0 = Math.max(minX, pos.x() * CHUNK_SIZE);
        int x1 = Math.min(maxX, pos.x() * CHUNK_SIZE + CHUNK_SIZE - 1);
        int z0 = Math.max(minZ, pos.z() * CHUNK_SIZE);
        int z1 = Math.min(maxZ, pos.z() * CHUNK_SIZE + CHUNK_SIZE - 1);
        int offset = ((y - minY) * (z1 - z0 + 1) + (z - z0)) * (x1 - x0 + 1) + (x - x0);
        if (offset < 0 || offset >= cells.length) return null;
        int index = cells[offset];
        return index >= 0 && index < palette.size() ? palette.get(index) : null;
    }

    /** True only when the target state is a real block (air and cave/void air are clearable). */
    public boolean isSolidAt(int x, int y, int z) {
        return !isAir(stateAt(x, y, z));
    }

    public static boolean isAir(String state) {
        return state == null || state.isEmpty() || AIR.equals(state)
                || state.endsWith(":air") || state.endsWith("_air");
    }
}
