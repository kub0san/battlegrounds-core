package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.ArenaConfig;
import com.hizeric.battlegrounds.arena.ArenaIntegrity;
import com.hizeric.battlegrounds.arena.ArenaProtection;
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
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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

    @Test
    void corruptPrimaryRecoversFromRotatedBackup() throws IOException {
        world.getBlockAt(0, 64, 0).setType(Material.STONE);
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 64, 0), new BlockPosition(1, 65, 1));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        ArenaSnapshot first = store.capture("default", region);
        world.getBlockAt(0, 64, 0).setType(Material.DIRT);
        store.capture("default", region);
        assertTrue(Files.isRegularFile(store.snapshotPath("default").resolveSibling("snapshot.bin.bak1")));

        Files.writeString(store.snapshotPath("default"), "corrupt");

        assertEquals(first.contentFingerprint(), store.load("default").contentFingerprint());
    }

    @Test
    void corruptPrimaryWithoutBackupStillFails() throws IOException {
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 64, 0), new BlockPosition(1, 65, 1));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        store.capture("default", region);
        Files.writeString(store.snapshotPath("default"), "corrupt");

        assertThrows(IOException.class, () -> store.load("default"));
    }

    @Test
    void refusesOversizedStagedSnapshot() throws IOException {
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        Path staged = store.stagedPath("default");
        Files.createDirectories(staged.getParent());
        try (FileChannel channel = FileChannel.open(staged,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            channel.position(ArenaSnapshotStore.MAX_SNAPSHOT_BYTES);
            channel.write(ByteBuffer.wrap(new byte[]{0}));
        }

        assertThrows(IOException.class, () -> store.loadStaged("default"));
    }

    @Test
    void orphanStagedSnapshotIsDiscardedAtStartup() throws IOException {
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        Path staged = store.stagedPath("default");
        Files.createDirectories(staged.getParent());
        Files.write(staged, new byte[]{1, 2, 3});

        new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));

        assertFalse(Files.exists(staged));
    }

    @Test
    void preloadWarmsTheCacheSoLoadDoesNotRereadTheFile() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 64, 0), new BlockPosition(3, 65, 3));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        ArenaSnapshot captured = store.capture("default", region);

        store.preload("default").join();

        Path file = store.snapshotPath("default");
        long size = Files.size(file);
        FileTime modified = Files.getLastModifiedTime(file);
        // Same size and mtime, unreadable content: only the preloaded cache can serve this load.
        Files.write(file, new byte[(int) size]);
        Files.setLastModifiedTime(file, modified);

        assertEquals(captured.contentFingerprint(), store.load("default").contentFingerprint());
    }

    @Test
    void preloadOfMissingSnapshotLeavesLoadUnchanged() throws IOException {
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));

        store.preload("default").join();

        assertNull(store.load("default"));
    }

    @Test
    void preloadOfCorruptSnapshotDoesNotPoisonTheCache() throws IOException {
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 64, 0), new BlockPosition(1, 65, 1));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        store.capture("default", region);
        Files.writeString(store.snapshotPath("default"), "corrupt");

        store.preload("default").join();

        assertThrows(IOException.class, () -> store.load("default"));
    }

    @Test
    void concurrentDuplicatePreloadsAreSafe() throws IOException {
        world.getBlockAt(1, 64, 1).setType(Material.STONE);
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 64, 0), new BlockPosition(3, 65, 3));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        ArenaSnapshot captured = store.capture("default", region);

        CompletableFuture.allOf(store.preload("default"), store.preload("default"),
                store.preload("default")).join();

        assertEquals(captured.contentFingerprint(), store.load("default").contentFingerprint());
    }

    @Test
    void captureFreezesTheRegionWhileScanning() throws IOException {
        AtomicReference<ArenaProtection> protectionRef = new AtomicReference<>();
        AtomicBoolean frozenDuringScan = new AtomicBoolean();
        WorldMock frozenWorld = new WorldMock(Material.STONE, 128) {
            @Override
            public org.mockbukkit.mockbukkit.world.ChunkMock getChunkAt(int x, int z) {
                frozenDuringScan.set(protectionRef.get() != null
                        && protectionRef.get().isRestoreInProgress());
                return super.getChunkAt(x, z);
            }
        };
        server.addWorld(frozenWorld);
        ArenaRegion region = new ArenaRegion(frozenWorld.getUID(), frozenWorld.getName(),
                new BlockPosition(0, 60, 0), new BlockPosition(3, 65, 3));
        ArenaProtection protection = new ArenaProtection(
                () -> ArenaConfig.defaults(), () -> region, MockBukkit.createMockPlugin());
        protectionRef.set(protection);
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        store.setProtection(protection);

        store.snapshotRegion("default", region);

        assertTrue(frozenDuringScan.get(), "the scan must run while the restore freeze is active");
        assertFalse(protection.isRestoreInProgress(), "the freeze must be released after the scan");
    }

    @Test
    void captureMarksCleanOnlyWhenProtectionIsWired() throws IOException {
        ArenaIntegrity integrity = new ArenaIntegrity(tempDir, Logger.getLogger("test"));
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 64, 0), new BlockPosition(1, 65, 1));
        ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
        store.setIntegrity(integrity);
        integrity.markDirty("default");

        store.capture("default", region);
        assertTrue(integrity.needsRestore("default"),
                "an unfrozen capture must not declare the arena CLEAN");

        store.setProtection(new ArenaProtection(
                () -> ArenaConfig.defaults(), () -> region, MockBukkit.createMockPlugin()));
        store.capture("default", region);
        assertFalse(integrity.needsRestore("default"),
                "a frozen capture is the baseline and may be marked CLEAN");
    }
}
