package com.hizeric.battlegrounds.round;

import com.hizeric.battlegrounds.arena.ArenaProtection;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.ArenaStore;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import com.hizeric.battlegrounds.economy.CreditService;
import com.hizeric.battlegrounds.kit.KitService;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.market.MarketService;
import com.hizeric.battlegrounds.mode.FfaMode;
import com.hizeric.battlegrounds.player.PlayerSessionService;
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
public final class RoundTestHarness {

    public final ServerMock server;
    public final JavaPlugin plugin;
    public final WorldMock world;
    public final WorldMock hubWorld;
    public final PlayerMock player;
    public final SettingsHolder settings;
    public final ArenaStore store;
    public final ArenaSnapshotStore snapshots;
    public final FakeRestoreHandle restore = new FakeRestoreHandle();
    public final ArenaProtection protection;
    public final ArenaStatus status;
    public final RoundService service;
    public final CreditService credits;
    public final LoadoutService loadouts;
    public final KitService kits;
    public final MarketService market;
    public final PlayerSessionService sessions;
    public final FfaMode mode;
    public final com.hizeric.battlegrounds.gui.GuiService gui;

    public RoundTestHarness(Path tempDir) {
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
        // Captured structure for protection tests: the snapshot contains a real block.
        world.getBlockAt(2, 61, 2).setType(org.bukkit.Material.STONE);
        snapshots = new ArenaSnapshotStore(tempDir.resolve("arena"), Logger.getLogger("test"));
        try {
            snapshots.capture("default", store.region());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        status = new ArenaStatus(store, snapshots);
        protection = new ArenaProtection(
                () -> com.hizeric.battlegrounds.arena.ArenaConfig.defaults(), store::region, plugin);
        server.getPluginManager().registerEvents(protection, plugin);
        credits = new CreditService(settings::get);
        loadouts = new LoadoutService(settings::get);
        kits = new KitService(settings::get);
        market = new MarketService(plugin, settings::get, credits, loadouts);
        sessions = new PlayerSessionService(tempDir.resolve("player-snapshots"), Logger.getLogger("test"));
        mode = new FfaMode(credits, loadouts, kits, market, sessions, settings::get,
                Logger.getLogger("test"));
        service = new RoundService(plugin, settings, store, snapshots, status, restore,
                protection, mode, new RestoreProgress());
        market.bindRound(service::round);
        gui = new com.hizeric.battlegrounds.gui.GuiService(plugin, service, credits, loadouts, market);
        mode.attachGui(gui);
        server.getPluginManager().registerEvents(new RoundListener(service, loadouts, gui), plugin);
    }

    public RoundService emptyArenaService(Path tempDir) {
        ArenaStore emptyStore = new ArenaStore(plugin, tempDir.resolve("empty").toFile());
        emptyStore.load();
        ArenaStatus emptyStatus = new ArenaStatus(emptyStore, snapshots);
        return new RoundService(plugin, settings, emptyStore, snapshots, emptyStatus, restore,
                protection, mode, new RestoreProgress());
    }

    public void close() {
        MockBukkit.unmock();
    }
}

