package com.hizeric.battlegrounds.round;

import com.hizeric.battlegrounds.arena.ArenaProtection;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.ArenaStore;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import com.hizeric.battlegrounds.mode.RespawnMode;
import org.bukkit.Location;
import org.bukkit.plugin.java.JavaPlugin;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.logging.Logger;

/** Builds a MockBukkit world + store + snapshot + round service for tests. */
final class RoundTestHarness {

    final ServerMock server;
    final JavaPlugin plugin;
    final WorldMock world;
    final WorldMock hubWorld;
    final PlayerMock player;
    final SettingsHolder settings;
    final ArenaStore store;
    final ArenaSnapshotStore snapshots;
    final FakeRestoreHandle restore = new FakeRestoreHandle();
    final ArenaProtection protection;
    final ArenaStatus status;
    final RoundService service;

    RoundTestHarness(Path tempDir) {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
        world = server.addSimpleWorld("arena");
        hubWorld = server.addSimpleWorld("hub");
        player = server.addPlayer();
        settings = new SettingsHolder(PluginSettings.defaults()
                .withHub(new Location(hubWorld, 0, 64, 0)));
        store = new ArenaStore(plugin, tempDir.resolve("battleground").toFile());
        store.load();
        store.setRegion("default", world,
                new BlockPosition(0, 60, 0), new BlockPosition(15, 70, 15));
        store.setSpawn("default", new Location(world, 8, 65, 8));
        snapshots = new ArenaSnapshotStore(tempDir.resolve("arena"), Logger.getLogger("test"));
        try {
            snapshots.capture("default", store.region());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        status = new ArenaStatus(store, snapshots);
        protection = new ArenaProtection(settings::get, store::region);
        service = new RoundService(plugin, settings, store, snapshots, status, restore,
                protection, new RespawnMode(), new RestoreProgress());
    }

    RoundService emptyArenaService(Path tempDir) {
        ArenaStore emptyStore = new ArenaStore(plugin, tempDir.resolve("empty").toFile());
        emptyStore.load();
        ArenaStatus emptyStatus = new ArenaStatus(emptyStore, snapshots);
        return new RoundService(plugin, settings, emptyStore, snapshots, emptyStatus, restore,
                protection, new RespawnMode(), new RestoreProgress());
    }

    void close() {
        MockBukkit.unmock();
    }
}
