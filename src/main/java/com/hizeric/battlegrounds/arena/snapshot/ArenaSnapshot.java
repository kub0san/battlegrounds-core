package com.hizeric.battlegrounds.arena.snapshot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * A palette/index copy of a prepared arena plus the block entities (container contents, signs...)
 * that live inside it. Pure data: no Bukkit types, no I/O, no world access.
 *
 * <p>Layout and invariants (all enforced in the constructor, so a live instance is always sound):</p>
 * <ul>
 *   <li>Cells are stored per chunk as {@code short[]} palette indices (unsigned, so at most
 *       {@value #MAX_PALETTE} states) in ZXY order: Y outermost, X innermost, over the
 *       region-clipped footprint of that chunk.</li>
 *   <li>Chunks form a dense rectangular grid that fully covers the region; lookups are two array
 *       reads, with no hashing and no allocation.</li>
 *   <li>The palette is canonical (sorted, de-duplicated), so a capture and its decoded copy are
 *       equal, and {@link #contentFingerprint()} identifies the contents rather than the capture
 *       order.</li>
 *   <li>Every cell index is in range; the restore hot loop therefore never re-checks.</li>
 * </ul>
 */
public final class ArenaSnapshot {

    public static final String AIR = "minecraft:air";
    public static final int CHUNK_SIZE = 16;
    /** Palette indices are stored as unsigned shorts. */
    public static final int MAX_PALETTE = 65_535;

    /** A chunk coordinate in the snapshot's own grid. */
    public record ChunkPos(int x, int z) implements Comparable<ChunkPos> {
        @Override
        public int compareTo(ChunkPos other) {
            int byX = Integer.compare(x, other.x);
            return byX != 0 ? byX : Integer.compare(z, other.z);
        }
    }

    /**
     * Opaque serialized state of one block entity at a world position. The payload is produced and
     * interpreted by the restore layer's handlers; the snapshot only stores and transports it.
     * The array is shared, treat it as read-only.
     */
    public record BlockEntityRecord(int x, int y, int z, byte[] data) {
    }

    /** Read-only access to one chunk's palette indices; the backing array never escapes. */
    public static final class ChunkCells {
        private final short[] values;

        private ChunkCells(short[] values) {
            this.values = values;
        }

        public int size() {
            return values.length;
        }

        public int get(int index) {
            return values[index] & 0xFFFF;
        }

        /** Copies {@code length} cells starting at {@code from} into {@code destination}. */
        public void copyTo(int from, short[] destination, int length) {
            System.arraycopy(values, from, destination, 0, length);
        }
    }

    private final String mapId;
    private final String worldId;
    private final int minX, minY, minZ, maxX, maxY, maxZ;
    private final long capturedAt;
    private final List<String> palette;
    private final boolean[] airIndex;
    private final int minChunkX, minChunkZ, chunksX, chunksZ;
    private final short[][] grid;
    private final boolean[][] airLayers;
    private final List<ChunkPos> chunkPositions;
    private final List<BlockEntityRecord> blockEntities;
    private final Map<ChunkPos, List<BlockEntityRecord>> blockEntitiesByChunk;
    private final long contentFingerprint;

    /** Copying factory: the caller keeps ownership of every array it passes in. */
    public static ArenaSnapshot of(String mapId, String worldId,
                                   int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                   long capturedAt, List<String> palette, Map<ChunkPos, short[]> chunks,
                                   List<BlockEntityRecord> blockEntities) {
        return new ArenaSnapshot(mapId, worldId, minX, minY, minZ, maxX, maxY, maxZ, capturedAt,
                palette, chunks, blockEntities, true);
    }

    /** Adopting factory for decoders and capture: the arrays are taken over (and remapped in place). */
    public static ArenaSnapshot adopt(String mapId, String worldId,
                                      int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                      long capturedAt, List<String> palette, Map<ChunkPos, short[]> chunks,
                                      List<BlockEntityRecord> blockEntities) {
        return new ArenaSnapshot(mapId, worldId, minX, minY, minZ, maxX, maxY, maxZ, capturedAt,
                palette, chunks, blockEntities, false);
    }

    private ArenaSnapshot(String mapId, String worldId,
                          int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                          long capturedAt, List<String> sourcePalette, Map<ChunkPos, short[]> source,
                          List<BlockEntityRecord> blockEntitySource, boolean copy) {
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

        List<String> given = sourcePalette == null ? List.of() : sourcePalette;
        if (given.size() > MAX_PALETTE) {
            throw new IllegalArgumentException("arena snapshot palette has " + given.size()
                    + " states, max " + MAX_PALETTE);
        }
        List<String> sorted = new ArrayList<>(new TreeSet<>(given));
        int[] remap = null;
        if (!sorted.equals(given)) {
            remap = new int[given.size()];
            for (int i = 0; i < remap.length; i++) {
                remap[i] = Collections.binarySearch(sorted, given.get(i));
            }
        }
        this.palette = List.copyOf(sorted);
        this.airIndex = new boolean[sorted.size()];
        for (int i = 0; i < airIndex.length; i++) airIndex[i] = isAir(sorted.get(i));

        this.minChunkX = minX >> 4;
        this.minChunkZ = minZ >> 4;
        this.chunksX = (maxX >> 4) - minChunkX + 1;
        this.chunksZ = (maxZ >> 4) - minChunkZ + 1;
        Map<ChunkPos, short[]> input = source == null ? Map.of() : source;
        // The grid is sized from the provided chunks, never from the bounds alone, so a hostile
        // file cannot force a huge allocation with a tiny payload.
        if ((long) chunksX * chunksZ != input.size()) {
            throw new IllegalArgumentException("arena snapshot covers " + input.size()
                    + " chunks, the region needs " + ((long) chunksX * chunksZ));
        }
        this.grid = new short[chunksX * chunksZ][];
        this.airLayers = new boolean[chunksX * chunksZ][];

        int layers = maxY - minY + 1;
        long fingerprint = 0xcbf29ce484222325L;
        fingerprint = mix(fingerprint, sorted.size());
        for (String state : sorted) fingerprint = mix(fingerprint, state);

        List<ChunkPos> positions = new ArrayList<>(grid.length);
        for (int cx = minChunkX; cx < minChunkX + chunksX; cx++) {
            for (int cz = minChunkZ; cz < minChunkZ + chunksZ; cz++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                short[] cells = input.get(pos);
                if (cells == null) {
                    throw new IllegalArgumentException("arena snapshot is missing chunk " + pos);
                }
                int expected = cellCount(minX, minY, minZ, maxX, maxY, maxZ, cx, cz);
                if (cells.length != expected) {
                    throw new IllegalArgumentException("chunk " + pos + " has " + cells.length
                            + " cells, expected " + expected);
                }
                short[] own = copy ? Arrays.copyOf(cells, cells.length) : cells;
                int layerSize = expected / layers;
                boolean[] air = new boolean[layers];
                fingerprint = mix(fingerprint, cx);
                fingerprint = mix(fingerprint, cz);
                int paletteSize = sorted.size();
                for (int layer = 0; layer < layers; layer++) {
                    boolean allAir = true;
                    int base = layer * layerSize;
                    for (int i = base; i < base + layerSize; i++) {
                        int index = own[i] & 0xFFFF;
                        if (remap != null) {
                            if (index >= remap.length) {
                                throw new IllegalArgumentException("palette index " + index
                                        + " out of range at " + pos);
                            }
                            index = remap[index];
                            own[i] = (short) index;
                        } else if (index >= paletteSize) {
                            throw new IllegalArgumentException("palette index " + index
                                    + " out of range at " + pos);
                        }
                        if (!airIndex[index]) allAir = false;
                        fingerprint = mix(fingerprint, index);
                    }
                    air[layer] = allAir;
                }
                int slot = slot(cx, cz);
                grid[slot] = own;
                airLayers[slot] = air;
                positions.add(pos);
            }
        }
        this.chunkPositions = List.copyOf(positions);
        this.contentFingerprint = fingerprint;

        List<BlockEntityRecord> records = new ArrayList<>(
                blockEntitySource == null ? List.of() : blockEntitySource);
        records.sort((a, b) -> {
            int c = Integer.compare(a.x(), b.x());
            if (c == 0) c = Integer.compare(a.z(), b.z());
            if (c == 0) c = Integer.compare(a.y(), b.y());
            return c;
        });
        Map<ChunkPos, List<BlockEntityRecord>> byChunk = new HashMap<>();
        for (BlockEntityRecord record : records) {
            if (record.x() < minX || record.x() > maxX || record.y() < minY || record.y() > maxY
                    || record.z() < minZ || record.z() > maxZ) {
                throw new IllegalArgumentException("block entity outside the snapshot bounds at "
                        + record.x() + "," + record.y() + "," + record.z());
            }
            byChunk.computeIfAbsent(new ChunkPos(record.x() >> 4, record.z() >> 4),
                    k -> new ArrayList<>()).add(record);
        }
        byChunk.replaceAll((k, v) -> List.copyOf(v));
        this.blockEntities = List.copyOf(records);
        this.blockEntitiesByChunk = Map.copyOf(byChunk);
    }

    private int slot(int cx, int cz) {
        return (cx - minChunkX) * chunksZ + (cz - minChunkZ);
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

    /** The canonical (sorted, de-duplicated) palette. */
    public List<String> palette() {
        return palette;
    }

    public boolean isAirIndex(int paletteIndex) {
        return airIndex[paletteIndex];
    }

    /**
     * Stable identity of the palette and block cells only (no map id, world, bounds, capture time
     * or block entities). Two captures of identical block contents compare equal.
     */
    public long contentFingerprint() {
        return contentFingerprint;
    }

    public List<ChunkPos> chunkPositions() {
        return chunkPositions;
    }

    /** Every block entity record, sorted by (x, z, y). */
    public List<BlockEntityRecord> blockEntities() {
        return blockEntities;
    }

    public List<BlockEntityRecord> blockEntitiesIn(ChunkPos pos) {
        List<BlockEntityRecord> list = blockEntitiesByChunk.get(pos);
        return list == null ? List.of() : list;
    }

    public ChunkCells chunkCellsView(ChunkPos pos) {
        short[] values = rawCells(pos);
        return values == null ? null : new ChunkCells(values);
    }

    /** Codec/store access to the backing array. Never hand this out of the package. */
    short[] rawCells(ChunkPos pos) {
        int dx = pos.x() - minChunkX;
        int dz = pos.z() - minChunkZ;
        if (dx < 0 || dz < 0 || dx >= chunksX || dz >= chunksZ) return null;
        return grid[dx * chunksZ + dz];
    }

    /** True when every cell of the given absolute Y layer of this chunk is an air state. */
    public boolean isAirLayer(ChunkPos pos, int y) {
        int dx = pos.x() - minChunkX;
        int dz = pos.z() - minChunkZ;
        if (dx < 0 || dz < 0 || dx >= chunksX || dz >= chunksZ || y < minY || y > maxY) return false;
        return airLayers[dx * chunksZ + dz][y - minY];
    }

    public int cellsInChunk(ChunkPos pos) {
        return cellCount(minX, minY, minZ, maxX, maxY, maxZ, pos.x(), pos.z());
    }

    private static long mix(long hash, String value) {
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
        long x0 = Math.max((long) minX, baseX);
        long x1 = Math.min((long) maxX, baseX + CHUNK_SIZE - 1);
        long z0 = Math.max((long) minZ, baseZ);
        long z1 = Math.min((long) maxZ, baseZ + CHUNK_SIZE - 1);
        if (x1 < x0 || z1 < z0) return 0;
        long sy = (long) maxY - minY + 1L;
        if (sy <= 0) return 0;
        long cells = (x1 - x0 + 1L) * sy * (z1 - z0 + 1L);
        if (cells > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("arena snapshot chunk cell count overflows int: " + cells);
        }
        return (int) cells;
    }

    /** Palette index at a world block position, or -1 outside the snapshot. */
    public int paletteIndexAt(int x, int y, int z) {
        if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) return -1;
        int cx = x >> 4;
        int cz = z >> 4;
        short[] cells = grid[(cx - minChunkX) * chunksZ + (cz - minChunkZ)];
        int x0 = Math.max(minX, cx << 4);
        int x1 = Math.min(maxX, (cx << 4) + 15);
        int z0 = Math.max(minZ, cz << 4);
        int z1 = Math.min(maxZ, (cz << 4) + 15);
        int offset = ((y - minY) * (z1 - z0 + 1) + (z - z0)) * (x1 - x0 + 1) + (x - x0);
        return cells[offset] & 0xFFFF;
    }

    /** Target block-state string at a world block position, or {@code null} outside the snapshot. */
    public String stateAt(int x, int y, int z) {
        int index = paletteIndexAt(x, y, z);
        return index < 0 ? null : palette.get(index);
    }

    /** True only when the target state is a real block (air and cave/void air are clearable). */
    public boolean isSolidAt(int x, int y, int z) {
        int index = paletteIndexAt(x, y, z);
        return index >= 0 && !airIndex[index];
    }

    public static boolean isAir(String state) {
        return state == null || state.isEmpty() || AIR.equals(state)
                || state.endsWith(":air") || state.endsWith("_air");
    }
}
