package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaStatusTest {

    private ServerMock server;
    private JavaPlugin plugin;
    private WorldMock world;
    private ArenaStore store;
    private ArenaSnapshotStore snapshots;
    private ArenaStatus status;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
        world = server.addSimpleWorld("arena");
        store = new ArenaStore(plugin, tempDir.resolve("battleground").toFile());
        store.load();
        snapshots = new ArenaSnapshotStore(tempDir.resolve("arena"), Logger.getLogger("test"));
        status = new ArenaStatus(store, snapshots);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void unconfiguredArenaIsUnconfigured() {
        assertEquals(ArenaReadiness.UNCONFIGURED, status.refresh());
    }

    @Test
    void missingSnapshotIsNotReady() {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        assertEquals(ArenaReadiness.NEEDS_SNAPSHOT, status.refresh());
    }

    @Test
    void readyOnlyWhenSnapshotMatchesTheRegion() throws IOException {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        store.setSpawn("default", new org.bukkit.Location(world, 1, 62, 1));
        snapshots.capture("default", store.region());
        assertEquals(ArenaReadiness.READY, status.refresh());
    }

    @Test
    void deploySpawnOutsideTheRegionIsNotReady() throws IOException {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        snapshots.capture("default", store.region());
        // Same world, but outside the footprint: starting a round there would drop players out.
        store.setSpawn("default", new org.bukkit.Location(world, 50, 64, 50));

        assertEquals(ArenaReadiness.INVALID, status.refresh());
    }

    @Test
    void movingTheSpawnInvalidatesCachedReadiness() throws IOException {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        store.setSpawn("default", new org.bukkit.Location(world, 1, 62, 1));
        snapshots.capture("default", store.region());
        assertEquals(ArenaReadiness.READY, status.readiness());

        store.setSpawn("default", new org.bukkit.Location(world, 2, 62, 2));

        // The cache key includes the spawn, so readiness is recomputed rather than stale.
        assertEquals(ArenaReadiness.READY, status.readiness());
        store.setSpawn("default", new org.bukkit.Location(world, 50, 62, 50));
        assertEquals(ArenaReadiness.INVALID, status.readiness());
    }

    @Test
    void regionChangeMakesTheMapInvalid() throws IOException {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        snapshots.capture("default", store.region());
        status.refresh();

        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(5, 63, 5));

        assertEquals(ArenaReadiness.INVALID, status.readiness());
    }

    @Test
    void recreatedWorldWithTheSameNameIsInvalid() throws IOException {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        ArenaSnapshot base = snapshots.capture("default", store.region());
        java.util.Map<ArenaSnapshot.ChunkPos, short[]> chunks = new java.util.TreeMap<>();
        for (ArenaSnapshot.ChunkPos pos : base.chunkPositions()) {
            short[] cells = new short[base.cellsInChunk(pos)];
            for (int i = 0; i < cells.length; i++) cells[i] = (short) base.chunkCellsView(pos).get(i);
            chunks.put(pos, cells);
        }
        snapshots.save("default", ArenaSnapshot.of(base.mapId(), UUID.randomUUID().toString(),
                base.minX(), base.minY(), base.minZ(), base.maxX(), base.maxY(), base.maxZ(),
                base.capturedAt(), base.palette(), chunks, base.blockEntities()));

        assertEquals(ArenaReadiness.INVALID, status.refresh());
    }

    @Test
    void worldLoadAfterUnloadedInvalidIsReevaluatedWithoutReload() throws IOException {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        store.setSpawn("default", new org.bukkit.Location(world, 1, 62, 1));
        snapshots.capture("default", store.region());
        assertTrue(server.removeWorld(world));

        // The unloaded world is a temporary condition, so its INVALID result must not be cached.
        assertEquals(ArenaReadiness.INVALID, status.readiness());

        server.addWorld(world);

        assertEquals(ArenaReadiness.READY, status.readiness());
    }

    @Test
    void deploySpawnInAnotherWorldIsNotReady() throws IOException {
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        snapshots.capture("default", store.region());
        store.setSpawn("default", new org.bukkit.Location(server.addSimpleWorld("elsewhere"), 1, 64, 1));

        assertEquals(ArenaReadiness.INVALID, status.refresh());
    }
}
