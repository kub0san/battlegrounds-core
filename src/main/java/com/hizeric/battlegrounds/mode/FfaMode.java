package com.hizeric.battlegrounds.mode;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.economy.CreditService;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.kit.KitService;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.market.MarketService;
import com.hizeric.battlegrounds.player.PlayerSessionService;
import com.hizeric.battlegrounds.round.Round;
import com.hizeric.battlegrounds.round.RoundResult;
import org.bukkit.Bukkit;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Free-for-all: fixed kit, respawn on death, credits per valid kill, market purchases in a
 * round-owned loadout. All economy/loadout state is round-scoped and discarded at round end;
 * players' original inventories are preserved by {@link PlayerSessionService} and restored on
 * every exit path (leave, disconnect, round end, shutdown).
 */
public final class FfaMode implements GameMode {

    private final CreditService credits;
    private final LoadoutService loadouts;
    private final KitService kits;
    private final MarketService market;
    private final PlayerSessionService sessions;
    private final Supplier<PluginSettings> settings;

    private final Map<UUID, Integer> kills = new HashMap<>();
    private final Map<UUID, Integer> deaths = new HashMap<>();
    /** Victims already counted/rewarded for their current life; prevents duplicate rewards. */
    private final Set<UUID> countedDead = new HashSet<>();

    private GuiService gui;

    public FfaMode(CreditService credits, LoadoutService loadouts, KitService kits,
                   MarketService market, PlayerSessionService sessions,
                   Supplier<PluginSettings> settings) {
        this.credits = credits;
        this.loadouts = loadouts;
        this.kits = kits;
        this.market = market;
        this.sessions = sessions;
        this.settings = settings;
    }

    /** Late-wired by the composition root (GuiService needs the market/loadout services). */
    public void attachGui(GuiService gui) {
        this.gui = gui;
    }

    @Override
    public String id() {
        return "ffa";
    }

    @Override
    public void onRoundStart(Round round) {
        clearRoundState();
    }

    @Override
    public void onJoin(Round round, Player player) {
        // Capture BEFORE granting anything: the original inventory must survive this round.
        sessions.capture(player);
        countedDead.remove(player.getUniqueId());
        credits.register(player.getUniqueId());
        if (!loadouts.has(player.getUniqueId())) {
            loadouts.start(player.getUniqueId(), kits.freshLoadout());
        }
        loadouts.applyTo(player);
        market.applyUpgrades(player);
        healFull(player);
    }

    @Override
    public void onQuit(Round round, Player player) {
        closeGui(player);
        sessions.restore(player);
        // Credits/loadout intentionally retained: a mid-round rejoin resumes them.
        // They are discarded only at round end.
    }

    @Override
    public EliminationDecision onElimination(Round round, EliminationContext context) {
        Player victim = context.victim();
        if (victim == null) return EliminationDecision.RESPAWN;
        UUID victimId = victim.getUniqueId();
        if (!countedDead.add(victimId)) return EliminationDecision.RESPAWN;
        deaths.merge(victimId, 1, Integer::sum);

        Player killer = context.killer();
        boolean validKill = killer != null
                && !killer.getUniqueId().equals(victimId)
                && round.isParticipant(victimId)
                && round.isParticipant(killer.getUniqueId());
        if (validKill) {
            kills.merge(killer.getUniqueId(), 1, Integer::sum);
            credits.award(killer.getUniqueId(), settings.get().creditsPerKill());
        }
        return EliminationDecision.RESPAWN;
    }

    @Override
    public void onRespawn(Round round, Player player) {
        countedDead.remove(player.getUniqueId());
        if (!round.isParticipant(player.getUniqueId())) return;
        try {
            player.setItemOnCursor(null);
        } catch (RuntimeException ignored) {
            // applyTo below overwrites the inventory contents regardless
        }
        loadouts.applyTo(player);
        market.applyUpgrades(player);
        healFull(player);
    }

    @Override
    public void onRoundEnd(RoundResult result) {
        for (UUID uuid : result.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                closeGui(player);
                sessions.restore(player);
            }
            // Offline participants keep their preserved snapshot (memory + file) for reconnect.
        }
        clearRoundState();
    }

    @Override
    public void onDisable() {
        if (gui != null) gui.closeAll();
        sessions.restoreAllOnline();
        clearRoundState();
    }

    public int kills(UUID player) {
        return player == null ? 0 : kills.getOrDefault(player, 0);
    }

    public int deaths(UUID player) {
        return player == null ? 0 : deaths.getOrDefault(player, 0);
    }

    private void clearRoundState() {
        credits.clearRound();
        loadouts.clearRound();
        market.clearRound();
        kills.clear();
        deaths.clear();
        countedDead.clear();
    }

    private void closeGui(Player player) {
        if (gui != null) gui.close(player);
    }

    private static void healFull(Player player) {
        double maxHealth = 20.0;
        try {
            AttributeInstance attribute = player.getAttribute(Attribute.MAX_HEALTH);
            if (attribute != null) maxHealth = attribute.getValue();
        } catch (RuntimeException ignored) {
            // fall back to the vanilla default above
        }
        player.setHealth(maxHealth);
        player.setFoodLevel(20);
    }
}
