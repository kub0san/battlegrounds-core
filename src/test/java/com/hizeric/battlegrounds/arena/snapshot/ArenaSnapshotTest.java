package com.hizeric.battlegrounds.arena.snapshot;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ArenaSnapshotTest {

    @Test
    void stateAtWalksTheChunkGridInZxyOrder() {
        int[] cells = {0, 1, 2, 3, 4, 5, 6, 7}; // y outer, z middle, x inner for a 2x2x2 region
        ArenaSnapshot snapshot = new ArenaSnapshot("default", "world", 0, 60, 0, 1, 61, 1, 123L,
                List.of("minecraft:air", "minecraft:stone", "minecraft:dirt", "minecraft:grass_block",
                        "minecraft:sand", "minecraft:water", "minecraft:lava", "minecraft:glass"),
                Map.of(new ArenaSnapshot.ChunkPos(0, 0), cells));

        assertEquals("minecraft:air", snapshot.stateAt(0, 60, 0));
        assertEquals("minecraft:dirt", snapshot.stateAt(0, 60, 1));
        assertEquals("minecraft:glass", snapshot.stateAt(1, 61, 1));
        assertNull(snapshot.stateAt(2, 61, 1));
    }

    @Test
    void rejectsInvertedBounds() {
        assertThrows(IllegalArgumentException.class, () -> new ArenaSnapshot("m", "w",
                10, 60, 0, 0, 61, 1, 0L, List.of("minecraft:air"),
                Map.of(new ArenaSnapshot.ChunkPos(0, 0), new int[]{1})));
    }

    @Test
    void contentFingerprintIgnoresCaptureTime() {
        assertEquals(snapshotAt(100L).contentFingerprint(), snapshotAt(999L).contentFingerprint());
    }

    @Test
    void nonSolidBlocksAreNotAir() {
        ArenaSnapshot snapshot = new ArenaSnapshot("default", "world", 0, 60, 0, 0, 60, 0, 1L,
                List.of("minecraft:torch"), Map.of(new ArenaSnapshot.ChunkPos(0, 0), new int[]{0}));

        assertEquals(true, snapshot.isSolidAt(0, 60, 0));
        assertEquals(false, ArenaSnapshot.isAir("minecraft:torch"));
    }

    private static ArenaSnapshot snapshotAt(long capturedAt) {
        return new ArenaSnapshot("default", "world", 0, 60, 0, 1, 60, 0, capturedAt,
                List.of("minecraft:air", "minecraft:stone"),
                Map.of(new ArenaSnapshot.ChunkPos(0, 0), new int[]{0, 1}));
    }
}
