package com.hizeric.battlegrounds.gui;

import com.hizeric.battlegrounds.economy.CreditService;
import com.hizeric.battlegrounds.gui.loadout.LoadoutEditorMenu;
import com.hizeric.battlegrounds.gui.market.MarketMenu;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.market.MarketService;
import com.hizeric.battlegrounds.round.RoundService;
import com.hizeric.battlegrounds.round.RoundState;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Owns GUI opening/closing. Each open builds a fresh per-player menu instance; eligibility
 * (running round + participant) is checked before opening and again on every click by the
 * menus' protection/handlers. Menus never outlive their round: quit/death/round-end/shutdown
 * close them through {@link #close(Player)} / {@link #closeAll()}.
 */
public final class GuiService {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final Plugin plugin;
    private final RoundService rounds;
    private final CreditService credits;
    private final LoadoutService loadouts;
    private final MarketService market;
    private final Map<UUID, Long> openMenus = new HashMap<>();
    private long menuSequence;

    public GuiService(Plugin plugin, RoundService rounds, CreditService credits,
                      LoadoutService loadouts, MarketService market) {
        this.plugin = plugin;
        this.rounds = rounds;
        this.credits = credits;
        this.loadouts = loadouts;
        this.market = market;
    }

    public boolean openMarket(Player player) {
        if (!eligible(player)) {
            message(player, "<red>You can only use the market during an active round you are part of.");
            return false;
        }
        new MarketMenu(this, player).show();
        return true;
    }

    public boolean openLoadout(Player player) {
        if (!eligible(player)) {
            message(player, "<red>You can only use the loadout editor during an active round you are part of.");
            return false;
        }
        if (!loadouts.has(player.getUniqueId())) {
            message(player, "<red>You have no round loadout right now.");
            return false;
        }
        new LoadoutEditorMenu(this, player).show();
        return true;
    }

    public boolean eligible(Player player) {
        return player != null
                && rounds.round().state() == RoundState.RUNNING
                && rounds.round().isParticipant(player.getUniqueId());
    }

    public void close(Player player) {
        if (player != null && openMenus.containsKey(player.getUniqueId())) {
            player.closeInventory();
        }
    }

    /** True while a plugin menu is registered for this player (its open event is exempt). */
    public boolean hasOpenMenu(Player player) {
        return player != null && openMenus.containsKey(player.getUniqueId());
    }

    public void closeAll() {
        for (UUID uuid : Set.copyOf(openMenus.keySet())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) player.closeInventory();
        }
        openMenus.clear();
    }

    /**
     * Registers a freshly shown menu and returns its token. Reopening (e.g. market refresh
     * after a purchase) replaces the token, so the previous menu's late close event cannot
     * unregister the replacement.
     */
    public long register(Player player) {
        long token = ++menuSequence;
        openMenus.put(player.getUniqueId(), token);
        return token;
    }

    public void unregister(Player player, long token) {
        openMenus.remove(player.getUniqueId(), token);
    }

    /** Explicit IF plugin owner (shaded IF cannot always locate its plugin by classloader). */
    public Plugin plugin() {
        return plugin;
    }

    public CreditService credits() {
        return credits;
    }

    public LoadoutService loadouts() {
        return loadouts;
    }

    public MarketService market() {
        return market;
    }

    public static void message(Player player, String miniMessage) {
        if (player != null) player.sendMessage(MINI.deserialize(miniMessage));
    }
}
