package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkCells;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Pure, server-free comparison of one snapshot chunk against a read-only view of the world. It
 * never writes and never touches Bukkit, so it is safe to run on a worker thread against a
 * {@code ChunkSnapshot}-backed {@link CellComparer}.
 *
 * <p>Two shortcuts keep the cost proportional to what actually changed rather than to volume:</p>
 * <ul>
 *   <li>a world section that is entirely air while the snapshot's matching layers are entirely air
 *       is skipped without reading a single cell;</li>
 *   <li>a world section that is entirely air against a non-air target needs no reads either: every
 *       non-air target cell is a mismatch by definition.</li>
 * </ul>
 * Whenever a whole world section is air, any air state matches any air state (air, cave air and
 * void air are functionally identical).
 *
 * <p>Results are cell offsets in the chunk's ZXY layout, resolved to coordinates by {@link Layout}.</p>
 */
public final class ChunkDiff {

    /** World-side read seam. Implementations must be safe on the thread that calls {@link #scan}. */
    public interface CellComparer {
        /** True when the world cell at the absolute position holds the state of {@code paletteIndex}. */
        boolean matches(int x, int y, int z, int paletteIndex);

        /** True when the world section ({@code sectionIndex} counted from the world's min height) is all air. */
        boolean sectionEmpty(int sectionIndex);

        /**
         * True when the world block at this position is a block entity or point-of-interest block.
         * Called only for cells that mismatch the snapshot, so the cost follows the damage. A section
         * holding such a block must not be replaced wholesale, because swapping it out would leave
         * the block's entity or POI record behind.
         */
        default boolean specialAt(int x, int y, int z) {
            return false;
        }
    }

    /** Geometry of one snapshot chunk: turns ZXY offsets back into world coordinates. */
    public static final class Layout {
        private final int x0, z0, spanX, spanZ, minY;

        Layout(ArenaSnapshot snapshot, ChunkPos pos) {
            this.x0 = Math.max(snapshot.minX(), pos.x() * ArenaSnapshot.CHUNK_SIZE);
            this.z0 = Math.max(snapshot.minZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE);
            int x1 = Math.min(snapshot.maxX(), pos.x() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
            int z1 = Math.min(snapshot.maxZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
            this.spanX = x1 - x0 + 1;
            this.spanZ = z1 - z0 + 1;
            this.minY = snapshot.minY();
        }

        public int spanX() {
            return spanX;
        }

        public int spanZ() {
            return spanZ;
        }

        public int minY() {
            return minY;
        }

        public static Layout of(ArenaSnapshot snapshot, ChunkPos pos) {
            return new Layout(snapshot, pos);
        }

        public int x(int offset) {
            return x0 + offset % spanX;
        }

        public int z(int offset) {
            return z0 + (offset / spanX) % spanZ;
        }

        public int y(int offset) {
            return minY + offset / (spanX * spanZ);
        }
    }

    /** Mismatching cells of one chunk. {@link #offsets()} is shared: treat it as read-only. */
    public static final class Result {
        private final int[] offsets;
        private final int count;
        private final long cellsCompared;
        private final long cellsSkipped;
        private final BitSet specialSections;

        Result(int[] offsets, int count, long cellsCompared, long cellsSkipped, BitSet specialSections) {
            this.offsets = offsets;
            this.count = count;
            this.cellsCompared = cellsCompared;
            this.cellsSkipped = cellsSkipped;
            this.specialSections = specialSections;
        }

        /** World sections (counted from the world's min height) whose old contents held a special block at a mismatching cell. */
        public BitSet specialSections() {
            return specialSections;
        }

        public int[] offsets() {
            return offsets;
        }

        public int count() {
            return count;
        }

        /** Cells that needed an individual world read. */
        public long cellsCompared() {
            return cellsCompared;
        }

        /** Cells resolved by the section shortcuts without an individual read. */
        public long cellsSkipped() {
            return cellsSkipped;
        }
    }

    private ChunkDiff() {
    }

    public static Result scan(ArenaSnapshot snapshot, ChunkPos pos, int worldMinY, CellComparer world) {
        ChunkCells cells = snapshot.chunkCellsView(pos);
        if (cells == null) throw new IllegalArgumentException("snapshot has no chunk " + pos);
        Layout layout = Layout.of(snapshot, pos);
        int layerSize = layout.spanX * layout.spanZ;
        int minY = snapshot.minY();
        int maxY = snapshot.maxY();

        int[] out = new int[64];
        BitSet special = new BitSet();
        int count = 0;
        long compared = 0;
        long skipped = 0;

        int firstSection = (minY - worldMinY) >> 4;
        int lastSection = (maxY - worldMinY) >> 4;
        for (int section = firstSection; section <= lastSection; section++) {
            int yLo = Math.max(minY, worldMinY + (section << 4));
            int yHi = Math.min(maxY, worldMinY + (section << 4) + 15);
            boolean worldEmpty = world.sectionEmpty(section);
            for (int y = yLo; y <= yHi; y++) {
                int base = (y - minY) * layerSize;
                if (worldEmpty) {
                    if (snapshot.isAirLayer(pos, y)) {
                        skipped += layerSize;
                        continue;
                    }
                    for (int i = 0; i < layerSize; i++) {
                        if (!snapshot.isAirIndex(cells.get(base + i))) {
                            if (count == out.length) out = Arrays.copyOf(out, count << 1);
                            out[count++] = base + i;
                        }
                    }
                    skipped += layerSize;
                    continue;
                }
                int i = base;
                for (int z = layout.z0; z < layout.z0 + layout.spanZ; z++) {
                    for (int x = layout.x0; x < layout.x0 + layout.spanX; x++, i++) {
                        if (!world.matches(x, y, z, cells.get(i))) {
                            if (count == out.length) out = Arrays.copyOf(out, count << 1);
                            out[count++] = i;
                            if (!special.get(section) && world.specialAt(x, y, z)) special.set(section);
                        }
                    }
                }
                compared += layerSize;
            }
        }
        return new Result(out, count, compared, skipped, special);
    }
}
