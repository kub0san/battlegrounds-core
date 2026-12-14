package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.ItemFrame;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaCaptureServiceTest {

    private ServerMock server;
    private WorldMock world;
    private ArenaRegion region;
    private ArenaSnapshotStore store;
    private ArenaCaptureService service;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("arena");
        region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 60, 0), new BlockPosition(15, 70, 15));
        Path arenaRoot = tempDir.resolve("arena");
        store = new ArenaSnapshotStore(arenaRoot, Logger.getLogger("test"));
        service = new ArenaCaptureService(store, new ArenaIntegrity(arenaRoot, Logger.getLogger("test")),
                60_000L);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void stagedConfirmTagsFurnitureAndKeepsItThroughSweep() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        ItemFrame frame = world.spawn(new Location(world, 3, 61, 3), ItemFrame.class);

        service.stage("default", region, false);
        service.confirm("default");

        assertTrue(EntitySweeper.isFurniture(frame));
        assertEquals("minecraft:stone", store.load("default").stateAt(1, 64, 1));

        EntitySweeper.sweep(region);

        assertTrue(frame.isValid(), "captured furniture must survive the next sweep");
    }

    @Test
    void failedPromoteKeepsTheCaptureConfirmable() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        service.stage("default", region, false);

        // A non-empty directory where the baseline belongs makes the promote fail.
        Path baseline = store.snapshotPath("default");
        Path blocker = baseline.resolve("blocker");
        Files.createDirectories(blocker);

        assertThrows(IOException.class, () -> service.confirm("default"));
        assertTrue(service.pending("default") != null, "a failed promote must keep the pending entry");

        Files.delete(blocker);
        Files.delete(baseline);
        service.confirm("default");

        assertEquals("minecraft:stone", store.load("default").stateAt(1, 64, 1));
    }

    @Test
    void cancelDiscardsTheStagedCandidateWithoutTouchingTheBaseline() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        service.stage("default", region, false);

        service.cancel("default");

        assertNull(service.pending("default"));
        assertFalse(store.exists("default"));
        assertFalse(Files.exists(store.stagedPath("default")));
    }

    @Test
    void pendingEntryExpiresAndDropsTheStagedFile() throws IOException {
        ArenaCaptureService expiring = new ArenaCaptureService(store,
                new ArenaIntegrity(tempDir.resolve("arena"), Logger.getLogger("test")), 0L);
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        expiring.stage("default", region, false);
        assertTrue(Files.exists(store.stagedPath("default")));

        assertNull(expiring.pending("default"), "a zero-length window means the entry is already expired");
        assertFalse(Files.exists(store.stagedPath("default")));
        assertThrows(IllegalStateException.class, () -> expiring.confirm("default"));
    }

    @Test
    void pendingEntrySurvivesUntilItsWindowCloses() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        ArenaCaptureService.Pending staged = service.stage("default", region, false);

        assertEquals(staged, service.pending("default"));
        service.confirm("default");
        assertNull(service.pending("default"));
    }

    @Test
    void stageRefusesADirtyArenaUnlessForced() throws IOException {
        ArenaIntegrity integrity = new ArenaIntegrity(tempDir.resolve("arena"), Logger.getLogger("test"));
        integrity.markDirty("default");
        ArenaCaptureService guarded = new ArenaCaptureService(store, integrity, 60_000L);

        assertThrows(IllegalStateException.class, () -> guarded.stage("default", region, false));
        assertTrue(guarded.stage("default", region, true) != null);
    }

    @Test
    void stageRefusesPlayersInsideUnlessForced() throws IOException {
        PlayerMock player = server.addPlayer();
        player.teleport(new Location(world, 2, 64, 2));

        assertThrows(IllegalStateException.class, () -> service.stage("default", region, false));
        assertTrue(service.stage("default", region, true) != null);
    }

    @Test
    void restageReplacesThePendingCandidate() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        service.stage("default", region, false);
        world.getBlockAt(1, 64, 1).setType(Material.DIRT);
        ArenaCaptureService.Pending second = service.stage("default", region, false);

        assertEquals(second, service.pending("default"));
        service.confirm("default");
        assertEquals("minecraft:dirt", store.load("default").stateAt(1, 64, 1));
    }

    @Test
    void confirmWithoutAStageThrowsAndCancelIsHarmless() throws IOException {
        assertThrows(IllegalStateException.class, () -> service.confirm("default"));
        service.cancel("default");
        assertNull(service.pending("default"));
    }

    @Test
    void confirmLeavesTheIntegrityStateUntouched() throws IOException {
        ArenaIntegrity integrity = new ArenaIntegrity(tempDir.resolve("arena"), Logger.getLogger("test"));
        integrity.markDirty("default");
        ArenaCaptureService forced = new ArenaCaptureService(store, integrity, 60_000L);

        forced.stage("default", region, true);
        forced.confirm("default");

        assertTrue(integrity.needsRestore("default"),
                "confirming a forced capture must not declare the arena verified");
    }
}
