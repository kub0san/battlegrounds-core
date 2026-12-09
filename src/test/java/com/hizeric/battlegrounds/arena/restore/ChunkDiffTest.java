package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ChunkDiff against a brute-force oracle, lifted from the rewrite's ArenaCoreSelfTest. */
class ChunkDiffTest {

    private static final List<String> PALETTE = List.of("minecraft:air", "minecraft:stone",
            "minecraft:cave_air", "minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]",
            "minecraft:chest[facing=east,type=single,waterlogged=false]", "minecraft:dirt");

    @Test
    void scanMatchesBruteForce() {
        Random rnd = new Random(11);
        int worldMinY = -64;
        for (int round = 0; round < 12; round++) {
            int minX = -8, minY = -50 + rnd.nextInt(10), minZ = 3;
            int maxX = 12, maxY = 40 + rnd.nextInt(30), maxZ = 25;
            ArenaSnapshot snapshot = randomSnapshot(rnd, minX, minY, minZ, maxX, maxY, maxZ);
            int sections = 24;
            for (ChunkPos pos : snapshot.chunkPositions()) {
                ChunkDiff.Layout layout = ChunkDiff.Layout.of(snapshot, pos);
                int n = snapshot.cellsInChunk(pos);
                int[] truth = new int[n];
                for (int i = 0; i < n; i++) truth[i] = snapshot.chunkCellsView(pos).get(i);
                for (int d = 0; d < 20; d++) truth[rnd.nextInt(n)] = rnd.nextInt(PALETTE.size());
                for (int section = 0; section < sections; section++) {
                    if (rnd.nextInt(3) == 0) {
                        int yLo = worldMinY + section * 16;
                        for (int i = 0; i < n; i++) {
                            int y = layout.y(i);
                            if (y >= yLo && y < yLo + 16) truth[i] = rnd.nextBoolean() ? 0 : 2; // any air
                        }
                    }
                }
                Map<String, Integer> cells = new HashMap<>();
                for (int i = 0; i < n; i++) {
                    cells.put(layout.x(i) + "," + layout.y(i) + "," + layout.z(i), truth[i]);
                }
                boolean[] airSection = new boolean[sections];
                for (int section = 0; section < sections; section++) {
                    int yLo = worldMinY + section * 16;
                    boolean allAir = true;
                    for (int i = 0; i < n; i++) {
                        int y = layout.y(i);
                        if (y >= yLo && y < yLo + 16 && !snapshot.isAirIndex(truth[i])) allAir = false;
                    }
                    airSection[section] = allAir;
                }
                ChunkDiff.CellComparer world = new ChunkDiff.CellComparer() {
                    @Override public boolean matches(int x, int y, int z, int paletteIndex) {
                        return cells.getOrDefault(x + "," + y + "," + z, 0) == paletteIndex;
                    }
                    @Override public boolean sectionEmpty(int sectionIndex) {
                        return airSection[sectionIndex];
                    }
                };

                ChunkDiff.Result result = ChunkDiff.scan(snapshot, pos, worldMinY, world);
                Set<Integer> expected = new HashSet<>();
                for (int i = 0; i < n; i++) {
                    int section = (layout.y(i) - worldMinY) >> 4;
                    int target = snapshot.chunkCellsView(pos).get(i);
                    boolean mismatch = airSection[section]
                            ? !snapshot.isAirIndex(target)
                            : truth[i] != target;
                    if (mismatch) expected.add(i);
                }
                Set<Integer> actual = new HashSet<>();
                int previous = -1;
                for (int i = 0; i < result.count(); i++) {
                    assertTrue(result.offsets()[i] > previous, "offsets ascending");
                    previous = result.offsets()[i];
                    actual.add(result.offsets()[i]);
                }
                assertEquals(expected, actual, "diff equals brute force (round " + round + ", " + pos + ")");
                assertEquals(n, result.cellsCompared() + result.cellsSkipped(), "every cell accounted for");
            }
        }
    }

    @Test
    void layoutRoundTrips() {
        ArenaSnapshot snapshot = randomSnapshot(new Random(2), -21, -3, -9, 30, 10, 22);
        for (ChunkPos pos : snapshot.chunkPositions()) {
            ChunkDiff.Layout layout = ChunkDiff.Layout.of(snapshot, pos);
            for (int i = 0; i < snapshot.cellsInChunk(pos); i += 7) {
                assertEquals(snapshot.chunkCellsView(pos).get(i),
                        snapshot.paletteIndexAt(layout.x(i), layout.y(i), layout.z(i)));
            }
        }
    }

    private static ArenaSnapshot randomSnapshot(Random rnd, int minX, int minY, int minZ,
                                                int maxX, int maxY, int maxZ) {
        Map<ChunkPos, short[]> chunks = new TreeMap<>();
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                short[] cells = new short[ArenaSnapshot.cellCount(minX, minY, minZ, maxX, maxY, maxZ, cx, cz)];
                short run = 0;
                for (int i = 0; i < cells.length; i++) {
                    if (rnd.nextInt(6) == 0) run = (short) rnd.nextInt(PALETTE.size());
                    cells[i] = run;
                }
                chunks.put(new ChunkPos(cx, cz), cells);
            }
        }
        return ArenaSnapshot.of("m", "w", minX, minY, minZ, maxX, maxY, maxZ, 123L, PALETTE, chunks, List.of());
    }
}
