package com.hizeric.battlegrounds;

import com.hizeric.battlegrounds.arena.ArenaProtection;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.ArenaStore;
import com.hizeric.battlegrounds.arena.restore.ArenaRestoreEngine;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.command.BgCommand;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import com.hizeric.battlegrounds.mode.RespawnMode;
import com.hizeric.battlegrounds.round.RestoreProgress;
import com.hizeric.battlegrounds.round.RoundListener;
import com.hizeric.battlegrounds.round.RoundService;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.List;

/**
 * Composition root. Owns the few long-lived services and hands them to each other; the round
 * lifecycle itself lives in {@link RoundService}.
 */
public final class BattlegroundsCore extends JavaPlugin {

    private RoundService rounds;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        SettingsHolder settings = new SettingsHolder(PluginSettings.from(getConfig(), getLogger()));

        ArenaStore arenaStore = new ArenaStore(this, new File(getDataFolder(), "battleground"));
        arenaStore.load();
        ArenaSnapshotStore snapshots = new ArenaSnapshotStore(
                new File(getDataFolder(), "battleground/arena").toPath(), getLogger());
        ArenaStatus arenaStatus = new ArenaStatus(arenaStore, snapshots);
        arenaStatus.refresh();

        ArenaRestoreEngine engine = new ArenaRestoreEngine(this, getLogger(), settings::get);
        ArenaProtection protection = new ArenaProtection(settings::get, arenaStore::region);
        getServer().getPluginManager().registerEvents(protection, this);

        rounds = new RoundService(this, settings, arenaStore, snapshots, arenaStatus, engine,
                protection, new RespawnMode(), new RestoreProgress());
        getServer().getPluginManager().registerEvents(new RoundListener(rounds), this);

        BgCommand command = new BgCommand(this, rounds, arenaStore, snapshots, settings,
                protection, arenaStatus);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register("bg", "Battlegrounds command",
                        List.of("battleground"), command));

        // Protection is inert until it is pointed at the active snapshot.
        try {
            String activeMap = arenaStore.activeMapId();
            if (snapshots.exists(activeMap)) protection.reload(snapshots.load(activeMap));
        } catch (java.io.IOException e) {
            getLogger().log(java.util.logging.Level.WARNING,
                    "Could not load the active arena snapshot for protection", e);
        }

        rounds.enable();
    }

    @Override
    public void onDisable() {
        if (rounds != null) rounds.disable();
    }
}
