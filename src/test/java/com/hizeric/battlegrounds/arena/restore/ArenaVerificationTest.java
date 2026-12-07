package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.util.BlockKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaVerificationTest {

    @Test
    void positionsViewEnumeratesRegionClippedCellsInZxyOrder() {
        ArenaSnapshot snapshot = snapshot();
        List<Long> positions = ArenaVerification.positionsView(snapshot, new ChunkPos(0, 0));

        assertEquals(6, positions.size());
        assertEquals(BlockKey.pack(0, 60, 0), positions.get(0));
        assertEquals(BlockKey.pack(1, 60, 0), positions.get(1));
        assertEquals(BlockKey.pack(2, 60, 0), positions.get(2));
        assertEquals(BlockKey.pack(0, 60, 1), positions.get(3));
    }

    @Test
    void chunkScanResumesAfterABudgetStop() {
        ArenaVerification.ChunkScan scan = new ArenaVerification.ChunkScan(snapshot(), new ChunkPos(0, 0));

        assertFalse(scan.step((x, y, z) -> "minecraft:air", () -> false, 0));
        assertFalse(scan.done());

        assertTrue(scan.step((x, y, z) -> "minecraft:air", () -> true, 0));
        assertTrue(scan.done());
        assertTrue(scan.mismatches().isEmpty());
    }

    @Test
    void chunkScanRecordsMismatches() {
        ArenaVerification.ChunkScan scan = new ArenaVerification.ChunkScan(snapshot(), new ChunkPos(0, 0));

        scan.step((x, y, z) -> x == 1 && y == 60 && z == 0 ? "minecraft:stone" : "minecraft:air",
                () -> true, 100);

        assertEquals(Set.of(BlockKey.pack(1, 60, 0)), scan.mismatches());
    }

    private static ArenaSnapshot snapshot() {
        return new ArenaSnapshot("default", "world", 0, 60, 0, 2, 60, 1, 1L,
                List.of("minecraft:air", "minecraft:stone"),
                Map.of(new ChunkPos(0, 0), new int[3 * 1 * 2]));
    }
}
