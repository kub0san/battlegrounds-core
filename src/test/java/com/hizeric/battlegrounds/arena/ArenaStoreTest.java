package com.hizeric.battlegrounds.arena;

import org.bukkit.Location;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaStoreTest {

    private ServerMock server;
    private JavaPlugin plugin;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void malformedWorldIdDisablesTheMap() {
        server.addSimpleWorld("arena");
        var registry = new ArenaMapRegistry(java.util.logging.Logger.getLogger("test"));
        var root = new org.bukkit.configuration.file.YamlConfiguration();
        root.set("active", "default");
        root.set("maps.default.world", "arena");
        root.set("maps.default.world-id", "not-a-uuid");
        root.set("maps.default.min.x", 0);
        root.set("maps.default.min.y", 60);
        root.set("maps.default.min.z", 0);
        root.set("maps.default.max.x", 15);
        root.set("maps.default.max.y", 70);
        root.set("maps.default.max.z", 15);

        registry.load(root);

        assertTrue(registry.ids().isEmpty(),
                "a malformed world-id must fail closed, not fall back to the world name");
    }

    @Test
    void blankWorldIdStillResolvesByWorldName() {
        server.addSimpleWorld("arena");
        var registry = new ArenaMapRegistry(java.util.logging.Logger.getLogger("test"));
        var root = new org.bukkit.configuration.file.YamlConfiguration();
        root.set("active", "default");
        root.set("maps.default.world", "arena");
        root.set("maps.default.world-id", "");
        root.set("maps.default.min.x", 0);
        root.set("maps.default.min.y", 60);
        root.set("maps.default.min.z", 0);
        root.set("maps.default.max.x", 15);
        root.set("maps.default.max.y", 70);
        root.set("maps.default.max.z", 15);

        registry.load(root);

        assertEquals(java.util.List.of("default"), registry.ids());
    }

    @Test
    void roundTripsMapsActiveIdAndSpawn() {
        WorldMock world = server.addSimpleWorld("arena");
        ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
        store.load();
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(15, 70, 15));
        store.setSpawn("default", new Location(world, 8, 65, 8, 90f, 0f));
        assertTrue(store.save());

        ArenaStore reloaded = new ArenaStore(plugin, tempDir.toFile());
        reloaded.load();

        assertEquals("default", reloaded.activeMapId());
        assertEquals(16, reloaded.region().sizeX());
        assertEquals(8.0, reloaded.spawn().getX());
        assertEquals(90f, reloaded.spawn().getYaw());
    }

    @Test
    void activeIdFallsBackToAnExistingMap() throws IOException {
        WorldMock world = server.addSimpleWorld("arena");
        ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
        store.load();
        store.setRegion("alpha", world, new BlockPosition(0, 60, 0), new BlockPosition(1, 61, 1));
        store.save();

        Files.writeString(tempDir.resolve("arena.yml"),
                "active: ghost\nmaps:\n  alpha:\n    world: arena\n    min: {x: 0, y: 60, z: 0}\n    max: {x: 1, y: 61, z: 1}\n");
        store.load();

        assertEquals("alpha", store.activeMapId());
        assertEquals(1, store.region().max().x());
    }

    @Test
    void setRegionReplacesTheBounds() {
        WorldMock world = server.addSimpleWorld("arena");
        ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
        store.load();
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(5, 63, 5));

        assertEquals(6, store.region().sizeX());
        assertEquals(6, store.region().sizeZ());
    }

    @Test
    void changingTheRegionWorldClearsTheDeploySpawn() {
        WorldMock first = server.addSimpleWorld("first");
        WorldMock second = server.addSimpleWorld("second");
        ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
        store.load();
        store.setRegion("default", first, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
        store.setSpawn("default", new Location(first, 1, 64, 1));
        assertNotNull(store.spawn());

        store.setRegion("default", second, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));

        assertNull(store.spawn());
    }

    @Test
    void invalidMapIdsAreRejectedAndDefaultMapIsUntouched() {
        WorldMock world = server.addSimpleWorld("arena");
        ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
        store.load();
        store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));

        assertThrows(IllegalArgumentException.class,
                () -> store.setRegion("a.b", world, new BlockPosition(0, 60, 0), new BlockPosition(9, 63, 9)));
        assertThrows(IllegalArgumentException.class,
                () -> store.setRegion("a".repeat(33), world, new BlockPosition(0, 60, 0), new BlockPosition(9, 63, 9)));

        assertEquals(java.util.List.of("default"), store.mapIds());
        assertEquals("default", store.activeMapId());
        assertEquals(4, store.region().sizeX());
    }

    @Test
    void unresolvedWorldIdIsNotRepairedFromTheName() throws IOException {
        WorldMock world = server.addSimpleWorld("arena");
        java.util.UUID persisted = java.util.UUID.randomUUID();
        Files.writeString(tempDir.resolve("arena.yml"),
                "active: default\nmaps:\n  default:\n    world: arena\n    world-id: " + persisted
                        + "\n    min: {x: 0, y: 60, z: 0}\n    max: {x: 1, y: 61, z: 1}\n");
        ArenaStore store = new ArenaStore(plugin, tempDir.toFile());

        store.load();

        assertEquals(persisted, store.region().worldId());
    }
}
