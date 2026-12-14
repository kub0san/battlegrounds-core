package com.hizeric.battlegrounds.mode;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.economy.CreditService;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.kit.KitService;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.loadout.PurchasedEquipment;
import com.hizeric.battlegrounds.market.MarketService;
import com.hizeric.battlegrounds.player.PlayerSessionService;
import com.hizeric.battlegrounds.player.PlayerSessionService.CaptureResult;
import com.hizeric.battlegrounds.player.PlayerSessionService.RestoreOutcome;
import com.hizeric.battlegrounds.round.Round;
import com.hizeric.battlegrounds.round.RoundResult;
import net.kyori.adventure.text.minimessage.MiniMessage;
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
 * Free-for-all: immutable base kit, respawn on death, credits per valid attributed kill,
 * purchased equipment + consumable counts in round-owned state, one owned max-health upgrade.
 * Original player state is recovered before any join (see {@link #canJoin}); battlegrounds-owned
 * attribute modifiers are removed on every session exit, including offline recovery.
 */
public final class FfaMode implements GameMode {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final CreditService credits;
    private final LoadoutService loadouts;
    private final KitService kits;
    private final MarketService market;
    private final PlayerSessionService sessions;
    private final Supplier<PluginSettings> settings;
    private final java.util.logging.Logger logger;

    private final Map<UUID, Integer> kills = new HashMap<>();
    private final Map<UUID, Integer> deaths = new HashMap<>();
    /** Victims already counted/rewarded for their current life; prevents duplicate rewards. */
    private final Set<UUID> countedDead = new HashSet<>();

    private GuiService gui;

    public FfaMode(CreditService credits, LoadoutService loadouts, KitService kits,
                   MarketService market, PlayerSessionService sessions,
                   Supplier<PluginSettings> settings, java.util.logging.Logger logger) {
        this.credits = credits;
        this.loadouts = loadouts;
        this.kits = kits;
        this.market = market;
        this.sessions = sessions;
        this.settings = settings;
        this.logger = logger == null ? java.util.logging.Logger.getLogger("battlegrounds-core") : logger;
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
    public void onEnable() {
        // Players already online have no PlayerJoinEvent coming; recover them now.
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (sessions.hasPending(player)) recoverPlayer(player);
        }
    }

    @Override
    public void onServerJoin(Player player) {
        if (sessions.hasPending(player)) recoverPlayer(player);
    }

    @Override
    public boolean canJoin(Player player) {
        if (player == null) return false;
        if (sessions.hasPending(player)) {
            recoverPlayer(player);
            if (sessions.hasPending(player)) {
                message(player, "<red>Your previous session could not be fully restored yet; "
                        + "joining is blocked until it is recovered (see console for details).");
                return false;
            }
        }
        CaptureResult capture = sessions.capture(player);
        if (capture == CaptureResult.BLOCKED_UNREADABLE || capture == CaptureResult.PERSIST_FAILED) {
            message(player, "<red>Your current inventory could not be preserved safely; "
                    + "joining is blocked until it can be.");
            return false;
        }
        return true;
    }

    @Override
    public void discardJoinCapture(Player player) {
        // The join never reached the roster, so the round kit was never granted over the live
        // inventory: the capture just made in canJoin is discarded, never applied.
        sessions.discardPending(player.getUniqueId());
    }

    @Override
    public void onRoundStart(Round round) {
        clearRoundState();
    }

    @Override
    public void onJoin(Round round, Player player) {
        // Already captured at the gate; this is the idempotent safety net. A late persistence
        // failure must abort the join, not hand out a kit over an unprotected inventory.
        CaptureResult capture = sessions.capture(player);
        if (capture == CaptureResult.BLOCKED_UNREADABLE || capture == CaptureResult.PERSIST_FAILED) {
            throw new IllegalStateException("session could not be preserved for " + player.getUniqueId());
        }
        countedDead.remove(player.getUniqueId());
        credits.register(player.getUniqueId());
        if (!loadouts.has(player.getUniqueId())) {
            loadouts.startPlayer(player.getUniqueId(), kits.freshBaseKit(), PurchasedEquipment.empty());
        }
        clearEffects(player);
        if (!loadouts.applyTo(player)) {
            throw new IllegalStateException("loadout composition overflowed for " + player.getUniqueId());
        }
        market.applyUpgrades(player);
        healFull(player);
    }

    @Override
    public void onQuit(Round round, Player player) {
        closeGui(player);
        loadouts.reconcileConsumables(player);
        restoreOrQuarantine(player);
        // The live inventory is the player's originals again; a rejoin must not harvest it.
        loadouts.markUndeployed(player.getUniqueId());
        // Credits/loadout intentionally retained: a mid-round rejoin resumes them.
        // They are discarded only at round end.
    }

    @Override
    public EliminationDecision onElimination(Round round, EliminationContext context) {
        Player victim = context.victim();
        if (victim == null) return EliminationDecision.RESPAWN;
        loadouts.reconcileConsumables(victim);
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
        clearEffects(player);
        if (!loadouts.applyTo(player)) {
            throw new IllegalStateException("loadout composition overflowed on respawn for "
                    + player.getUniqueId());
        }
        market.applyUpgrades(player);
        healFull(player);
    }

    @Override
    public void onPostRespawn(Player player) {
        // A snapshot kept because the player was dead can only be completed now.
        if (sessions.hasPending(player)) recoverPlayer(player);
    }

    @Override
    public void onRoundEnd(RoundResult result) {
        for (UUID uuid : result.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) continue;
            // Per-player isolation: one participant's cleanup failure must not skip the rest
            // (the arena reopening on partially cleaned-up players is what we must avoid).
            try {
                closeGui(player);
                // A failed restore must never be mistaken for cleanup: the player is
                // quarantined (kicked, snapshot retained) instead of left playing on round gear.
                // A deferred (dead) player completes recovery on post-respawn.
                restoreOrQuarantine(player);
            } catch (RuntimeException exception) {
                logger.log(java.util.logging.Level.SEVERE,
                        "Failed cleaning up participant " + uuid + " at round end", exception);
                quarantineKick(player);
            }
            // Offline participants keep their preserved snapshot (memory + file) for reconnect;
            // recovery removes any stale battlegrounds modifiers before restoring.
        }
        clearRoundState();
    }

    @Override
    public void onDisable() {
        if (gui != null) gui.closeAll();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!sessions.hasSnapshot(player.getUniqueId())) continue;
            try {
                restoreOrQuarantine(player);
            } catch (RuntimeException exception) {
                logger.log(java.util.logging.Level.SEVERE,
                        "Failed restoring " + player.getUniqueId() + " on disable", exception);
                quarantineKick(player);
            }
        }
        clearRoundState();
    }

    public int kills(UUID player) {
        return player == null ? 0 : kills.getOrDefault(player, 0);
    }

    public int deaths(UUID player) {
        return player == null ? 0 : deaths.getOrDefault(player, 0);
    }

    /** Removes own modifiers, then restores the original state durably. */
    private boolean recoverPlayer(Player player) {
        RestoreOutcome outcome = restoreOrQuarantine(player);
        if (outcome == RestoreOutcome.RESTORED) {
            message(player, "<green>Your original inventory was restored.");
        }
        return outcome == RestoreOutcome.RESTORED;
    }

    /**
     * Removes upgrades and restores the session. A FAILED outcome for a still-online player is
     * a quarantine: they must not keep playing with an uncertain (temporary/partial) inventory.
     * The snapshot stays pending, so the next join retries recovery instead of recapturing.
     */
    private RestoreOutcome restoreOrQuarantine(Player player) {
        market.removeUpgrades(player);
        RestoreOutcome outcome = sessions.restoreOutcome(player);
        if ((outcome == RestoreOutcome.FAILED || outcome == RestoreOutcome.BLOCKED_UNREADABLE)
                && player.isOnline()) {
            quarantineKick(player);
        }
        return outcome;
    }

    private static void quarantineKick(Player player) {
        try {
            player.kick(MINI.deserialize("<red>Your previous session could not be restored; "
                    + "you were disconnected to protect your items. Rejoin to retry recovery "
                    + "or contact an administrator (see console)."));
        } catch (RuntimeException ignored) {
            // already gone; the pending snapshot still blocks any new session
        }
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

    private static void message(Player player, String miniMessage) {
        player.sendMessage(MINI.deserialize(miniMessage));
    }

    /**
     * Round entry/respawn starts effect-free: pre-round effects are preserved in the session
     * snapshot and restored on exit; effects granted during the round never leak out.
     */
    private static void clearEffects(Player player) {
        try {
            for (org.bukkit.potion.PotionEffect effect
                    : new java.util.ArrayList<>(player.getActivePotionEffects())) {
                player.removePotionEffect(effect.getType());
            }
            player.setFireTicks(0);
        } catch (RuntimeException ignored) {
            // effect handling unavailable on this player double
        }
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
