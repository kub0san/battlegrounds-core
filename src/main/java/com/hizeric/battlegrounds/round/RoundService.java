package com.hizeric.battlegrounds.round;

import com.hizeric.battlegrounds.arena.ArenaMap;
import com.hizeric.battlegrounds.arena.ArenaEvacuation;
import com.hizeric.battlegrounds.arena.ArenaProtection;
import com.hizeric.battlegrounds.arena.ArenaReadiness;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.ArenaStore;
import com.hizeric.battlegrounds.arena.EntitySweeper;
import com.hizeric.battlegrounds.arena.restore.RestoreHandle;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import com.hizeric.battlegrounds.mode.EliminationContext;
import com.hizeric.battlegrounds.mode.EliminationDecision;
import com.hizeric.battlegrounds.mode.GameMode;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Drives one round: the clock task, player flow, evacuation and the single arena-restore workflow
 * shared by round end, startup recovery and an admin retry.
 *
 * <p>Round decisions live in the pure {@link Round}; this class performs the Bukkit side effects
 * and owns the {@link GameMode}.</p>
 */
public final class RoundService {

    private final JavaPlugin plugin;
    private final SettingsHolder settings;
    private final ArenaStore arenaStore;
    private final ArenaSnapshotStore snapshotStore;
    private final ArenaStatus arenaStatus;
    private final RestoreHandle restore;
    private final ArenaProtection protection;
    private final GameMode mode;
    private final RestoreProgress progress;
    private final Round round = new Round(new RoundClock());
    private final Map<UUID, Location> respawnTargets = new HashMap<>();

    private BukkitTask clockTask;
    private BukkitTask restoreTask;
    private boolean warned;

    public RoundService(JavaPlugin plugin, SettingsHolder settings, ArenaStore arenaStore,
                        ArenaSnapshotStore snapshotStore, ArenaStatus arenaStatus,
                        RestoreHandle restore, ArenaProtection protection, GameMode mode,
                        RestoreProgress progress) {
        this.plugin = plugin;
        this.settings = settings;
        this.arenaStore = arenaStore;
        this.snapshotStore = snapshotStore;
        this.arenaStatus = arenaStatus;
        this.restore = restore;
        this.protection = protection;
        this.mode = mode;
        this.progress = progress;
    }

    public Round round() {
        return round;
    }

    public void enable() {
        modeCallback("onEnable", mode::onEnable);
        recoverOnEnable();
        if (clockTask == null) {
            clockTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickClock, 20L, 20L);
        }
    }

    public void disable() {
        modeCallback("onDisable", mode::onDisable);
        if (clockTask != null) {
            clockTask.cancel();
            clockTask = null;
        }
        stopRestoreTask();
        restore.cancel();
        progress.finish();
        protection.setRestoreInProgress(false, null);
    }

    // ------------------------------------------------------------------ restore workflow

    /** Startup always reconciles the active map before anyone can join. */
    void recoverOnEnable() {
        if (arenaStore.activeMap() == null) {
            plugin.getLogger().info("No arena configured; deployment stays closed until one is set up.");
            return;
        }
        if (round.recover()) beginRestoreWorkflow();
    }

    /**
     * The one restore workflow. Every restore (round end, startup, retry) follows the same order:
     * freeze protection, evacuate the whole footprint, confirm empty, load the snapshot, start the
     * engine.
     */
    private void beginRestoreWorkflow() {
        try {
            ArenaRegion region = arenaStore.region();
            String mapId = arenaStore.activeMapId();
            protection.setRestoreInProgress(true, region); // always first, even if the next check fails
            if (region == null || !ArenaEvacuation.evacuate(region, hub(), plugin.getLogger())) {
                completeRestore(true);
                return;
            }
            // The arena is confirmed empty of players; clear loose entities before reconciling.
            EntitySweeper.sweep(region);
            ArenaSnapshot snapshot = loadSnapshot(mapId);
            if (snapshot == null || !restore.beginRestore(region, mapId, snapshot)) {
                completeRestore(true);
                return;
            }
            progress.start();
            startRestoreTask();
        } catch (RuntimeException exception) {
            failRestore(exception);
        }
    }

    private void startRestoreTask() {
        if (restoreTask != null) return;
        restoreTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickRestore, 1L, 1L);
    }

    private void stopRestoreTask() {
        if (restoreTask == null) return;
        restoreTask.cancel();
        restoreTask = null;
    }

    void tickRestore() {
        try {
            if (!restore.isRestoring()) {
                stopRestoreTask();
                if (round.state() == RoundState.RESTORING) completeRestore(restore.restoreFailed());
                return;
            }
            progress.update(restore.progressPercent());
            if (restore.restoreStep()) {
                stopRestoreTask();
                completeRestore(restore.restoreFailed());
            }
        } catch (RuntimeException exception) {
            failRestore(exception);
        }
    }

    /**
     * Turns an unexpected orchestration throw into a visible, retryable LOCKED state instead of
     * letting it cancel the repeating task and wedge the round in RESTORING.
     */
    private void failRestore(RuntimeException exception) {
        plugin.getLogger().log(Level.SEVERE, "Round orchestration failed", exception);
        stopRestoreTask();
        // An abandoned engine must not stay active behind a locked round: it may still hold
        // chunk tickets and deliver callbacks. Cancellation is best effort; locking still wins.
        try {
            restore.cancel();
        } catch (RuntimeException cancelFailure) {
            plugin.getLogger().log(Level.SEVERE, "Restore cancellation failed", cancelFailure);
        }
        if (round.state() == RoundState.RESTORING) {
            round.restoreFailed();
            progress.finish();
            announce("<red>Round orchestration failed; the arena is locked. "
                    + "Check the console and retry with /bg restore.");
        }
    }

    /** Terminal restore transition, guarded once by the round's RESTORING state. */
    private void completeRestore(boolean failed) {
        if (round.state() != RoundState.RESTORING) return;
        if (failed) {
            round.restoreFailed();
            progress.finish();
            // Protection stays frozen while locked: the arena is not trustworthy.
            announce("<red>Arena restore failed. Deployment is locked until an admin retries.");
            return;
        }
        // Post-restore cleanup happens BEFORE the round opens. If any of it throws or the arena
        // does not come back READY, the arena is re-frozen and locked instead of being reported
        // ready with a half-done cleanup.
        try {
            ArenaRegion region = arenaStore.region();
            if (region != null) EntitySweeper.sweep(region);
            // Repoint protection at the rebuilt arena and drop stale player-placed overrides.
            protection.reload(loadSnapshot(arenaStore.activeMapId()));
            ArenaReadiness readiness = arenaStatus.refresh();
            if (readiness != ArenaReadiness.READY) {
                failRestore(new IllegalStateException(
                        "arena readiness after a verified restore is " + readiness));
                return;
            }
            protection.setRestoreInProgress(false, null);
        } catch (RuntimeException exception) {
            protection.setRestoreInProgress(true, arenaStore.region());
            failRestore(exception);
            return;
        }
        if (!round.restoreSucceeded()) return;
        progress.finish();
        announce("<green>Round " + (round.number() + 1) + " is ready - use /bg join");
    }

    // ------------------------------------------------------------------ round lifecycle

    /** Ends the running round exactly once and starts its restore. */
    public void endRound(EndReason reason) {
        RoundResult result = round.end(reason);
        if (result == null) return;
        // A mode callback must never wedge the round in RESTORING: isolate it, then restore.
        modeCallback("onRoundEnd", () -> mode.onRoundEnd(result));
        announce("<yellow>Round " + result.roundNumber() + " ended.");
        beginRestoreWorkflow();
    }

    private void modeCallback(String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException exception) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Game mode callback failed: " + what, exception);
        }
    }

    /** Retries a locked restore from the same workflow. */
    public boolean retryRestore() {
        if (restore.isRestoring()) return false;
        if (!round.retryRestore()) return false;
        beginRestoreWorkflow();
        return true;
    }

    public boolean startRound() {
        if (arenaStatus.readiness() != ArenaReadiness.READY) return false;
        if (!round.start(settings.get().roundDurationSeconds())) return false;
        warned = false;
        modeCallback("onRoundStart", () -> mode.onRoundStart(round));
        return true;
    }

    public boolean setRemaining(int seconds) {
        if (round.state() != RoundState.RUNNING) return false;
        round.clock().setRemaining(seconds, settings.get().roundWarningSeconds());
        warned = false;
        return true;
    }

    public boolean join(Player player) {
        if (player == null) return false;
        UUID uuid = player.getUniqueId();
        if (round.isParticipant(uuid)) return true;
        if (!round.canJoin()) {
            message(player, "<red>The arena is not ready.");
            return false;
        }
        if (arenaStatus.readiness() != ArenaReadiness.READY) {
            message(player, "<red>The arena is not ready.");
            return false;
        }
        if (player.isDead()) {
            message(player, "<red>You cannot join while dead.");
            return false;
        }
        ArenaMap map = arenaStore.activeMap();
        Location spawn = map == null ? null : map.spawn();
        if (spawn == null || spawn.getWorld() == null) {
            message(player, "<red>This arena has no deploy spawn.");
            return false;
        }
        // Pre-join gate (session recovery / capture) runs before any teleport or roster change.
        boolean allowed;
        try {
            allowed = mode.canJoin(player);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Game mode join gate failed", exception);
            allowed = false;
        }
        if (!allowed) return false;
        // Teleport first: a player must never count as deployed without reaching the arena.
        if (!player.teleport(spawn)) {
            message(player, "<red>Could not teleport you into the arena.");
            return false;
        }
        boolean started = round.state() == RoundState.IDLE;
        if (!round.join(uuid, settings.get().roundDurationSeconds())) {
            Location hub = hub();
            if (hub != null) player.teleport(hub);
            return false;
        }
        if (started) {
            warned = false;
            modeCallback("onRoundStart", () -> mode.onRoundStart(round));
        }
        modeCallback("onJoin", () -> mode.onJoin(round, player));
        return true;
    }

    public void leave(Player player) {
        if (player == null) return;
        if (round.leave(player.getUniqueId())) modeCallback("onQuit", () -> mode.onQuit(round, player));
        respawnTargets.remove(player.getUniqueId());
        Location hub = hub();
        if (hub != null) player.teleport(hub);
    }

    public void onQuit(Player player) {
        if (player == null) return;
        if (round.leave(player.getUniqueId())) modeCallback("onQuit", () -> mode.onQuit(round, player));
        respawnTargets.remove(player.getUniqueId());
        // Empty roster pauses the clock (pause-when-empty); it never ends the round by itself.
    }

    /**
     * Records the respawn destination; the round-end check happens on the next clock tick.
     * Returns true when a participant respawns in-round (callers may then suppress death drops).
     */
    public boolean onDeath(Player victim, Player killer) {
        if (victim == null || !round.isParticipant(victim.getUniqueId())) return false;
        EliminationDecision decision;
        try {
            decision = mode.onElimination(round, new EliminationContext(victim, killer));
        } catch (RuntimeException exception) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Game mode callback failed: onElimination", exception);
            decision = EliminationDecision.RESPAWN;
        }
        if (decision == EliminationDecision.ELIMINATE) {
            round.leave(victim.getUniqueId());
            modeCallback("onQuit", () -> mode.onQuit(round, victim));
            respawnTargets.put(victim.getUniqueId(), hub());
            return false;
        }
        ArenaMap map = arenaStore.activeMap();
        respawnTargets.put(victim.getUniqueId(), map == null ? hub() : map.spawn());
        return true;
    }

    /** Notifies the mode after a participant respawned (e.g. to reapply round equipment). */
    public void onRespawn(Player player) {
        if (player == null || !round.isParticipant(player.getUniqueId())) return;
        modeCallback("onRespawn", () -> mode.onRespawn(round, player));
    }

    public Location respawnLocation(Player player) {
        return player == null ? null : respawnTargets.remove(player.getUniqueId());
    }

    public void onJoin(Player player) {
        if (player == null) return;
        modeCallback("onServerJoin", () -> mode.onServerJoin(player));
        if (round.state() == RoundState.RESTORING) progress.add(player);
        // A player joining mid-restore (or after a failed restore, which stays frozen) may land
        // inside the frozen footprint, for example when the server spawn is in the arena.
        if (!protection.isRestoreInProgress()) return;
        ArenaRegion region = protection.restoreFrozenRegion();
        if (region == null) region = arenaStore.region();
        if (region == null || !region.containsHorizontal(player.getLocation())) return;
        Location destination = ArenaEvacuation.safeDestination(region, hub(), player.getWorld());
        if (destination == null || !player.teleport(destination)) {
            player.kick(MiniMessage.miniMessage().deserialize(
                    "<red>The arena is regenerating. Please rejoin in a moment."));
        }
    }

    void tickClock() {
        try {
            if (round.state() != RoundState.RUNNING) return;
            PluginSettings current = settings.get();
            RoundClock.Phase phase = round.tick(current.pauseWhenEmpty(), current.roundWarningSeconds());
            if (phase == RoundClock.Phase.WARNING && !warned) {
                warned = true;
                announce("<yellow>Round ending in <white>" + round.clock().secondsRemaining()
                        + "s<yellow> - return to the hub!");
            }
            if (phase == RoundClock.Phase.ENDED) {
                endRound(EndReason.TIME);
                return;
            }
            if (mode.isRoundComplete(round)) endRound(EndReason.MODE);
        } catch (RuntimeException exception) {
            failRestore(exception);
        }
    }

    public void reload() {
        if (round.state() == RoundState.RUNNING || round.state() == RoundState.RESTORING) return;
        plugin.reloadConfig();
        settings.set(PluginSettings.from(plugin.getConfig(), plugin.getLogger()));
        arenaStore.load();
        arenaStatus.refresh();
        protection.reload(loadSnapshot(arenaStore.activeMapId()));
    }

    // ------------------------------------------------------------------ helpers

    private ArenaSnapshot loadSnapshot(String mapId) {
        try {
            if (mapId == null || !snapshotStore.exists(mapId)) return null;
            return snapshotStore.load(mapId);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not load arena snapshot for " + mapId, e);
            return null;
        }
    }

    private Location hub() {
        Location hub = settings.get().hub();
        if (hub != null) return hub;
        List<World> worlds = Bukkit.getWorlds();
        return worlds.isEmpty() ? null : worlds.getFirst().getSpawnLocation();
    }

    private void announce(String miniMessage) {
        Bukkit.broadcast(MiniMessage.miniMessage().deserialize(
                "<gray>[Battleground] <reset>" + miniMessage));
    }

    private static void message(Player player, String miniMessage) {
        player.sendMessage(MiniMessage.miniMessage().deserialize(miniMessage));
    }
}
