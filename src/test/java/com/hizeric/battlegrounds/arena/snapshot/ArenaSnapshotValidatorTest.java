package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotValidator.WorldInfo;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaSnapshotValidatorTest {

    private static final WorldInfo WORLD = new WorldInfo(
            UUID.fromString("00000000-0000-0000-0000-000000000001"), "arena", -64, 320);

    @Test
    void acceptsACompleteSnapshot() {
        assertTrue(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), WORLD).valid());
    }

    @Test
    void rejectsMapIdMismatch() {
        assertFalse(validate("other", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), WORLD).valid());
    }

    @Test
    void rejectsRecreatedWorldWithTheSameName() {
        WorldInfo recreated = new WorldInfo(UUID.randomUUID(), "arena", -64, 320);
        assertFalse(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), recreated).valid());
    }

    @Test
    void rejectsBoundsMismatchAfterRegionEdit() {
        assertFalse(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 16, 61, 15), WORLD).valid());
    }

    @Test
    void rejectsMaxYAtTheExclusiveWorldLimit() {
        WorldInfo tiny = new WorldInfo(WORLD.id(), "arena", 0, 62);
        assertFalse(validate("default", snapshot(0, 60, 0, 15, 62, 15), region(0, 60, 0, 15, 62, 15), tiny).valid());
    }

    // Incomplete coverage and out-of-range indices are now structural: the snapshot
    // constructor refuses them, so they can never reach the validator.
    @Test
    void rejectsIncompleteChunkCoverage() {
        int cells = ArenaSnapshot.cellCount(0, 60, 0, 16, 61, 1, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> ArenaSnapshot.of("default", WORLD.id().toString(),
                0, 60, 0, 16, 61, 1, 1L, List.of("minecraft:air"),
                Map.of(new ChunkPos(0, 0), new short[cells]), List.of()));
    }

    @Test
    void rejectsOutOfRangePaletteIndex() {
        assertThrows(IllegalArgumentException.class, () -> ArenaSnapshot.of("default", WORLD.id().toString(),
                0, 60, 0, 0, 60, 0, 1L, List.of("minecraft:air"),
                Map.of(new ChunkPos(0, 0), new short[]{7}), List.of()));
    }

    @Test
    void rejectsUnparseablePaletteEntry() {
        assertFalse(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), WORLD,
                state -> !state.equals("minecraft:air")).valid());
    }

    // ------------------------------------------------------------------ helpers

    private static ArenaRegion region(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return new ArenaRegion(WORLD.id(), WORLD.name(),
                new BlockPosition(minX, minY, minZ), new BlockPosition(maxX, maxY, maxZ));
    }

    private static ArenaSnapshot snapshot(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        Map<ChunkPos, short[]> chunks = new TreeMap<>();
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                chunks.put(new ChunkPos(cx, cz),
                        new short[ArenaSnapshot.cellCount(minX, minY, minZ, maxX, maxY, maxZ, cx, cz)]);
            }
        }
        return ArenaSnapshot.of("default", WORLD.id().toString(), minX, minY, minZ, maxX, maxY, maxZ,
                1L, List.of("minecraft:air"), chunks, List.of());
    }

    private static ArenaSnapshotValidator.ValidationResult validate(
            String mapId, ArenaSnapshot snapshot, ArenaRegion region, WorldInfo world) {
        return validate(mapId, snapshot, region, world, state -> true);
    }

    private static ArenaSnapshotValidator.ValidationResult validate(
            String mapId, ArenaSnapshot snapshot, ArenaRegion region, WorldInfo world,
            Function<String, Boolean> paletteParses) {
        return ArenaSnapshotValidator.validate(mapId, snapshot, region.min(), region.max(), world,
                paletteParses == null ? null : state -> Boolean.TRUE.equals(paletteParses.apply(state)));
    }
}
