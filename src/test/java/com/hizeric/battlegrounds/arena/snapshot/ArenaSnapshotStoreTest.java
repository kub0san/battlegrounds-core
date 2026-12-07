package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.BlockPosition;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaSnapshotStoreTest {

    private ServerMock server;
    private WorldMock world;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("arena");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void capturesAndReloadsTheSameBlocks() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        world.getBlockAt(2, 64, 2).setType(Material.AIR);
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 64, 0), new BlockPosition(3, 65, 3));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));

        ArenaSnapshot captured = store.capture("default", region);

        assertEquals("minecraft:stone", captured.stateAt(1, 64, 1));
        assertEquals("minecraft:air", captured.stateAt(2, 64, 2));
        assertTrue(store.exists("default"));
        assertEquals(captured.contentFingerprint(), store.load("default").contentFingerprint());
    }

    @Test
    void refusesRegionOutsideTheBuildHeight() {
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, world.getMaxHeight(), 0),
                new BlockPosition(1, world.getMaxHeight() + 5, 1));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));

        assertThrows(IOException.class, () -> store.capture("default", region));
        assertFalse(store.exists("default"));
    }

    @Test
    void refusesOversizedVolumeBeforeScanning() {
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 0, 0), new BlockPosition(20_000, 255, 20_000));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));

        assertThrows(IOException.class, () -> store.capture("default", region));
        assertFalse(store.exists("default"));
    }

    @Test
    void missingSnapshotLoadsNothing() throws IOException {
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        assertNull(store.load("default"));
    }

    @Test
    void unsafeMapIdIsRejected() {
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        assertThrows(IllegalArgumentException.class, () -> store.snapshotPath("../escape"));
    }
}
