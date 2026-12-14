package com.hizeric.battlegrounds;

import com.hizeric.battlegrounds.arena.ArenaConfig;
import com.hizeric.battlegrounds.arena.ArenaConfigLoader;
import com.hizeric.battlegrounds.arena.ArenaRegeneration;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.command.BgCommand;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import com.hizeric.battlegrounds.economy.CreditService;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.kit.KitService;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.market.MarketService;
import com.hizeric.battlegrounds.mode.FfaMode;
import com.hizeric.battlegrounds.player.PlayerSessionService;
import com.hizeric.battlegrounds.round.RestoreProgress;
import com.hizeric.battlegrounds.round.RoundListener;
import com.hizeric.battlegrounds.round.RoundService;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Composition root. Owns the few long-lived services and hands them to each other; the round
 * lifecycle itself lives in {@link RoundService}. Arena wiring is delegated to
 * {@link ArenaRegeneration}, built here from the live {@link PluginSettings} so existing
 * {@code arena.*} config keys keep working alongside the new {@code arena} section.
 */
public final class BattlegroundsCore extends JavaPlugin {

    private RoundService rounds;
    private ArenaRegeneration arena;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        SettingsHolder settings = new SettingsHolder(PluginSettings.from(getConfig(), getLogger()));

        // Arena tuning: start from the live plugin settings (arena.* keys), then let the
        // optional `arena:` section override/add the newer knobs (in-flight limits, NMS
        // threshold, strict block entities...). Missing anything keeps the defaults.
        // The same builder runs on /bg reload (idle only) and hot-swaps via ArenaRegeneration.
        List<String> warnings = new ArrayList<>();
        ArenaConfig config = loadArenaConfig(settings.get(), warnings);
        arena = ArenaRegeneration.start(this, new File(getDataFolder(), "battleground"), config, warnings);
        ArenaStatus arenaStatus = arena.status();
        arenaStatus.refresh();

        // FFA gameplay services (all round-scoped state lives in these, not in RoundService).
        CreditService credits = new CreditService(settings::get);
        LoadoutService loadouts = new LoadoutService(settings::get);
        KitService kits = new KitService(settings::get);
        MarketService market = new MarketService(this, settings::get, credits, loadouts);
        PlayerSessionService sessions = new PlayerSessionService(
                Path.of(getDataFolder().getPath(), "player-snapshots"), getLogger());
        FfaMode mode = new FfaMode(credits, loadouts, kits, market, sessions, settings::get, getLogger());

        rounds = new RoundService(this, settings, arena.store(), arena.snapshots(), arenaStatus,
                arena.restore(), arena.protection(), mode, new RestoreProgress(), () -> {
            List<String> reloadWarnings = new ArrayList<>();
            arena.replaceConfig(loadArenaConfig(settings.get(), reloadWarnings));
            reloadWarnings.forEach(warning -> getLogger().warning("arena config: " + warning));
        });
        market.bindRound(rounds::round);

        GuiService gui = new GuiService(this, rounds, credits, loadouts, market);
        mode.attachGui(gui);

        getServer().getPluginManager().registerEvents(new RoundListener(rounds, loadouts, gui), this);

        BgCommand command = new BgCommand(this, rounds, arena.store(), arena.snapshots(), settings,
                arena.protection(), arenaStatus, arena, gui);
        getServer().getPluginManager().registerEvents(command, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register("bg", "Battlegrounds command",
                        List.of("battleground"), command));

        rounds.enable();
    }

    private ArenaConfig loadArenaConfig(PluginSettings live, List<String> warnings) {
        return ArenaConfigLoader.load(live, getConfig().getConfigurationSection("arena"), warnings);
    }

    @Override
    public void onDisable() {
        if (rounds != null) rounds.disable();
        if (arena != null) arena.shutdown();
    }
}
