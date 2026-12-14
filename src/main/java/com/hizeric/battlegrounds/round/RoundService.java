package com.hizeric.battlegrounds.round;

import com.hizeric.battlegrounds.arena.ArenaMap;
import com.hizeric.battlegrounds.arena.ArenaEvacuation;
import com.hizeric.battlegrounds.arena.ArenaIntegrity;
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
    private final Runnable arenaConfigReload;
    private final Round round = new Round(new RoundClock());
    private final Map<UUID, Location> respawnTargets = new HashMap<>();
    /** Players being teleported into the arena by this plugin; the boundary guard exempts them. */
    private final java.util.Set<UUID> pendingTeleports = new java.util.HashSet<>();

    /**
     * No-progress watchdog bound: 60s at 20 TPS. Generous vs. the engine retry backoff (128 ticks
     * at the default 3 retries) and vs. the time for a healthy restore to move progressPercent by
     * 1%, so a legitimately slow large restore does not false-trigger; a hung load/scan future
     * (progress frozen forever) eventually trips it.
     */
    static final int RESTORE_NO_PROGRESS_TIMEOUT_TICKS = 1200;

    private BukkitTask clockTask;
    private BukkitTask restoreTask;
    private boolean warned;
    /** Set when onRoundEnd failed: the restore still runs (evacuate/reconcile) but must lock, not reopen. */
    private boolean lockOnRestoreComplete;
    private int restoreLastProgress = -1;
    private int restoreTicksSinceProgress;

    public RoundService(JavaPlugin plugin, SettingsHolder settings, ArenaStore arenaStore,
                        ArenaSnapshotStore snapshotStore, ArenaStatus arenaStatus,
                        RestoreHandle restore, ArenaProtection protection, GameMode mode,
                        RestoreProgress progress) {
        this(plugin, settings, arenaStore, snapshotStore, arenaStatus, restore, protection, mode,
                progress, () -> { });
    }

    /** @param arenaConfigReload re-reads the arena engine/protection config on {@link #reload()} */
    public RoundService(JavaPlugin plugin, SettingsHolder settings, ArenaStore arenaStore,
                        ArenaSnapshotStore snapshotStore, ArenaStatus arenaStatus,
                        RestoreHandle restore, ArenaProtection protection, GameMode mode,
                        RestoreProgress progress, Runnable arenaConfigReload) {
        this.plugin = plugin;
        this.settings = settings;
        this.arenaStore = arenaStore;
        this.snapshotStore = snapshotStore;
        this.arenaStatus = arenaStatus;
        this.restore = restore;
        this.protection = protection;
        this.mode = mode;
        this.progress = progress;
        this.arenaConfigReload = arenaConfigReload == null ? () -> { } : arenaConfigReload;
    }

    public Round round() {
        return round;
    }

    public boolean isParticipant(Player player) {
        return player != null && round.isParticipant(player.getUniqueId());
    }

    /** True while this plugin is teleporting the player into the arena. */
    public boolean isPendingTeleport(Player player) {
        return player != null && pendingTeleports.contains(player.getUniqueId());
    }

    /** The active arena footprint (for spatial policies), or null when none is configured. */
    public ArenaRegion activeRegion() {
        return arenaStore.region();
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
        if (round.recover()) {
            snapshotStore.preload(arenaStore.activeMapId()); // warm the decode while the restore sets up
            beginRestoreWorkflow();
        }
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
        restoreLastProgress = -1;
        restoreTicksSinceProgress = 0;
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
                // Only an explicit success may open the round: CANCELLED/IDLE/FAILED all lock.
                if (round.state() == RoundState.RESTORING) completeRestore(!restore.restoreSucceeded());
                return;
            }
            int currentProgress = restore.progressPercent();
            if (currentProgress != restoreLastProgress) {
                restoreLastProgress = currentProgress;
                restoreTicksSinceProgress = 0;
            } else if (++restoreTicksSinceProgress >= RESTORE_NO_PROGRESS_TIMEOUT_TICKS) {
                plugin.getLogger().log(Level.SEVERE, "Arena restore watchdog: no progress for "
                        + restoreTicksSinceProgress + " ticks (progress " + currentProgress
                        + "%); failing the restore and locking the arena.");
                stopRestoreTask();
                try {
                    restore.cancel();
                } catch (RuntimeException cancelFailure) {
                    plugin.getLogger().log(Level.SEVERE, "Restore cancellation failed", cancelFailure);
                }
                completeRestore(true);
                return;
            }
            progress.update(currentProgress);
            if (restore.restoreStep()) {
                stopRestoreTask();
                completeRestore(!restore.restoreSucceeded());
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
            // The lock is now for a restore failure; a deliberate /bg restore retry starts fresh.
            lockOnRestoreComplete = false;
            arenaStatus.markIntegrity(ArenaIntegrity.State.FAILED);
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
            lockOnRestoreComplete = false;
            arenaStatus.markIntegrity(ArenaIntegrity.State.FAILED);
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
            if (lockOnRestoreComplete) {
                // onRoundEnd failed, so participant cleanup is uncertain: the arena is reconciled
                // but must not reopen until an admin deliberately retries after checking players.
                lockOnRestoreComplete = false;
                round.restoreFailed();
                progress.finish();
                announce("<red>Round ended but player cleanup failed; the arena is locked. "
                        + "An admin must check participant state, then retry with /bg restore.");
                return;
            }
            // Only a verified, READY arena may be marked CLEAN; this runs before the round reopens.
            arenaStatus.markIntegrity(ArenaIntegrity.State.CLEAN);
            protection.setRestoreInProgress(false, null);
            snapshotStore.preload(arenaStore.activeMapId()); // keep the next round's restore warm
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
        // A pending respawn screen must not send anyone back into the arena being restored:
        // retarget every recorded respawn to a verified out-of-footprint hub (consumed once).
        ArenaRegion region = arenaStore.region();
        Location hubLocation = region == null ? hub()
                : ArenaEvacuation.safeDestination(region, hub(), region.world());
        if (hubLocation == null) respawnTargets.clear();
        else respawnTargets.replaceAll((uuid, location) -> hubLocation);
        // A mode callback must never wedge the round in RESTORING: isolate it, then restore.
        // On failure the restore still evacuates/reconciles, but completion locks instead of
        // reopening (see completeRestore): players may still carry round gear/session state.
        if (!modeCallback("onRoundEnd", () -> mode.onRoundEnd(result))) {
            lockOnRestoreComplete = true;
        }
        announce("<yellow>Round " + result.roundNumber() + " ended.");
        beginRestoreWorkflow();
    }

    /** Runs a mode callback; false means it threw (the caller decides what to roll back). */
    private boolean modeCallback(String what, Runnable action) {
        try {
            action.run();
            return true;
        } catch (RuntimeException exception) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Game mode callback failed: " + what, exception);
            return false;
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
        if (arenaStatus.needsRestore()) {
            plugin.getLogger().warning("Refusing to start a round: the active arena needs a "
                    + "restore first (state " + arenaStatus.integrityState() + ").");
            return false;
        }
        // Players already standing inside never cross the boundary, so the movement guard
        // cannot see them. Clear non-participant occupants before the round goes live;
        // refusing to start beats locking (an existing occupant may be teleport-proof).
        if (!evacuateNonParticipants(null)) return false;
        if (!round.start(settings.get().roundDurationSeconds())) return false;
        warned = false;
        if (!modeCallback("onRoundStart", () -> mode.onRoundStart(round))) {
            // Nobody joined yet: roll the transition back instead of running an orphaned round.
            round.abortStart();
            return false;
        }
        return true;
    }

    /**
     * Moves every non-participant, non-admin occupant out of the arena footprint. The
     * {@code except} player (a joiner being deployed) is left in place. False when an
     * occupant cannot be moved.
     */
    private boolean evacuateNonParticipants(UUID except) {
        ArenaRegion region = arenaStore.region();
        if (region == null) return true;
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getUniqueId().equals(except)) continue;
            if (round.isParticipant(online.getUniqueId())) continue;
            if (online.hasPermission("battlegrounds.admin")) continue;
            if (!region.containsHorizontal(online.getLocation())) continue;
            if (online.isDead()) {
                // Teleporting a dead player is meaningless, and their respawn could land back
                // inside: refuse to start rather than evacuate on a guess.
                plugin.getLogger().warning("Cannot start the round: " + online.getUniqueId()
                        + " is dead inside the arena. Move or respawn them outside first.");
                return false;
            }
            Location destination = ArenaEvacuation.safeDestination(region, hub(), online.getWorld());
            ArenaEvacuation.release(online);
            if (destination == null || !online.teleport(destination)
                    || region.containsHorizontal(online.getLocation())) {
                plugin.getLogger().warning("Could not evacuate " + online.getUniqueId()
                        + " from the arena before round start");
                return false;
            }
        }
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
        // Opening a new round on an unreconciled arena is refused; joining a RUNNING round is
        // unaffected (the arena legitimately differs from its snapshot mid-round).
        if (round.state() == RoundState.IDLE && arenaStatus.needsRestore()) {
            message(player, "<red>This arena needs a restore before a new round can start. "
                    + "An admin can run /bg restore.");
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
        // The boundary guard would otherwise read this as a non-participant entering.
        boolean teleported;
        pendingTeleports.add(uuid);
        try {
            teleported = player.teleport(spawn);
        } finally {
            pendingTeleports.remove(uuid);
        }
        if (!teleported) {
            // The capture made in canJoin must not leak: discard it without applying it.
            modeCallback("discardJoinCapture", () -> mode.discardJoinCapture(player));
            message(player, "<red>Could not teleport you into the arena.");
            return false;
        }
        // Another plugin may have redirected the teleport: only admit a player who actually
        // ended up inside the footprint.
        ArenaRegion deployRegion = arenaStore.region();
        if (deployRegion != null && !deployRegion.contains(player.getLocation())) {
            modeCallback("discardJoinCapture", () -> mode.discardJoinCapture(player));
            message(player, "<red>Deployment did not reach the arena; you were not admitted.");
            return false;
        }
        boolean started = round.state() == RoundState.IDLE;
        if (started && !evacuateNonParticipants(uuid)) {
            Location hub = safeHubLocation(player.getWorld());
            ArenaEvacuation.release(player);
            if (hub != null) player.teleport(hub);
            modeCallback("discardJoinCapture", () -> mode.discardJoinCapture(player));
            message(player, "<red>The arena could not be cleared; deployment was cancelled.");
            return false;
        }
        if (!round.join(uuid, settings.get().roundDurationSeconds())) {
            Location hub = safeHubLocation(player.getWorld());
            ArenaEvacuation.release(player);
            if (hub != null) player.teleport(hub);
            modeCallback("discardJoinCapture", () -> mode.discardJoinCapture(player));
            return false;
        }
        if (started) {
            warned = false;
            if (!modeCallback("onRoundStart", () -> mode.onRoundStart(round))) {
                rollbackJoin(player, uuid, started);
                return false;
            }
        }
        if (!modeCallback("onJoin", () -> mode.onJoin(round, player))) {
            rollbackJoin(player, uuid, started);
            return false;
        }
        return true;
    }

    /** Undoes a join whose mode callback failed: roster, session restore, hub, round end. */
    private void rollbackJoin(Player player, UUID uuid, boolean started) {
        if (round.leave(uuid)) {
            modeCallback("onQuit", () -> mode.onQuit(round, player));
        }
        Location hub = safeHubLocation(player.getWorld());
        ArenaEvacuation.release(player);
        if (hub != null) player.teleport(hub);
        message(player, "<red>Your loadout could not be prepared; you were returned to the hub.");
        // A round started only for this failed join has no roster left: end it so the arena
        // is reconciled instead of staying occupied by an empty round.
        if (started && round.participants().isEmpty()) endRound(EndReason.MODE);
    }

    public void leave(Player player) {
        if (player == null) return;
        if (round.leave(player.getUniqueId())) modeCallback("onQuit", () -> mode.onQuit(round, player));
        respawnTargets.remove(player.getUniqueId());
        Location destination = safeHubLocation(player.getWorld());
        ArenaEvacuation.release(player);
        if (destination != null) player.teleport(destination);
        // The roster is already updated; if the teleport was redirected back inside, this
        // player must not sit in the footprint as an unregistered occupant.
        ArenaRegion region = arenaStore.region();
        if (!player.isDead() && region != null && region.containsHorizontal(player.getLocation())) {
            player.kick(MiniMessage.miniMessage().deserialize(
                    "<red>Could not move you out of the arena safely; please rejoin."));
        }
    }

    public void onQuit(Player player) {
        if (player == null) return;
        if (round.leave(player.getUniqueId())) modeCallback("onQuit", () -> mode.onQuit(round, player));
        respawnTargets.remove(player.getUniqueId());
        // Empty roster pauses the clock (pause-when-empty); it never ends the round by itself.
    }

    /**
     * Records the respawn destination; the round-end check happens on the next clock tick.
     * Returns true when the death must not drop the participant's inventory (in-round respawn
     * or elimination), so round-owned and restored original items are never lost to the arena.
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
            respawnTargets.put(victim.getUniqueId(), safeHubLocation(victim.getWorld()));
            // The original inventory is restored during the quit callback: keep it (and the
            // round kit before it) out of the arena's death drops instead of destroying it.
            return true;
        }
        ArenaMap map = arenaStore.activeMap();
        respawnTargets.put(victim.getUniqueId(), map == null ? hub() : map.spawn());
        return true;
    }

    /** Notifies the mode after a participant respawned (e.g. to reapply round equipment). */
    public void onRespawn(Player player) {
        if (player == null || !round.isParticipant(player.getUniqueId())) return;
        if (!modeCallback("onRespawn", () -> mode.onRespawn(round, player))) {
            // A participant with a broken loadout must not keep playing with a partial kit.
            message(player, "<red>Your loadout could not be reapplied; leaving the round.");
            leave(player);
        }
    }

    /** Paper's post-respawn lifecycle: state reset is finished, so reapplication is safe. */
    public void onPostRespawn(Player player) {
        if (player == null) return;
        if (round.isParticipant(player.getUniqueId())) {
            onRespawn(player);
        } else {
            modeCallback("onPostRespawn", () -> mode.onPostRespawn(player));
            evacuateIfInsideRunningArena(player);
        }
    }

    /**
     * A non-participant whose respawn lands inside a running arena (bed/spawn inside the
     * footprint) is moved out; the movement guard cannot see a respawn that starts inside.
     */
    private void evacuateIfInsideRunningArena(Player player) {
        if (round.state() != RoundState.RUNNING) return;
        if (player.hasPermission("battlegrounds.admin")) return;
        ArenaRegion region = arenaStore.region();
        if (region == null || !region.containsHorizontal(player.getLocation())) return;
        Location destination = ArenaEvacuation.safeDestination(region, hub(), player.getWorld());
        ArenaEvacuation.release(player);
        if (destination == null || !player.teleport(destination)
                || region.containsHorizontal(player.getLocation())) {
            player.kick(MiniMessage.miniMessage().deserialize(
                    "<red>A round is in progress in this arena; please rejoin shortly."));
        }
    }

    /** Hub location verified outside the arena footprint, or the raw hub as last resort. */
    private Location safeHubLocation(World fallbackWorld) {
        ArenaRegion region = arenaStore.region();
        Location hub = hub();
        if (region == null) return hub;
        Location safe = ArenaEvacuation.safeDestination(region, hub, fallbackWorld);
        return safe != null ? safe : hub;
    }

    /**
     * The stored respawn destination, consumed exactly once. A target that outlived its round
     * (round ended/restoring between the death and the respawn screen) is never honored: the
     * player goes to the hub instead of into an arena that is restoring or already reopened.
     */
    public Location respawnLocation(Player player) {
        if (player == null) return null;
        Location target = respawnTargets.remove(player.getUniqueId());
        if (target == null) return null;
        return round.state() == RoundState.RUNNING ? target : safeHubLocation(player.getWorld());
    }

    public void onJoin(Player player) {
        if (player == null) return;
        modeCallback("onServerJoin", () -> mode.onServerJoin(player));
        if (round.state() == RoundState.RESTORING) progress.add(player);
        // A non-participant must not stand in a running round's arena (e.g. a server spawn that
        // happens to be inside it); the movement guard only sees crossings, not join placement.
        if (round.state() == RoundState.RUNNING && !round.isParticipant(player.getUniqueId())
                && !player.hasPermission("battlegrounds.admin")) {
            ArenaRegion running = arenaStore.region();
            Location hub = safeHubLocation(player.getWorld());
            if (running != null && hub != null && running.containsHorizontal(player.getLocation())) {
                ArenaEvacuation.release(player);
                player.teleport(hub);
            }
        }
        // A player joining mid-restore (or after a failed restore, which stays frozen) may land
        // inside the frozen footprint, for example when the server spawn is in the arena.
        if (!protection.isRestoreInProgress()) return;
        ArenaRegion region = protection.restoreFrozenRegion();
        if (region == null) region = arenaStore.region();
        if (region == null || !region.containsHorizontal(player.getLocation())) return;
        Location destination = ArenaEvacuation.safeDestination(region, hub(), player.getWorld());
        ArenaEvacuation.release(player);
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
            handleClockFailure(exception);
        }
    }

    /**
     * A clock-tick throw must neither wedge a RUNNING round nor log once per second: log it once
     * and end the round deterministically. Ending moves the round to RESTORING (later ticks return
     * early), and any throw during the end itself is handled by the restore path, which locks.
     */
    private void handleClockFailure(RuntimeException exception) {
        if (round.state() != RoundState.RUNNING) {
            failRestore(exception);
            return;
        }
        plugin.getLogger().log(Level.SEVERE,
                "Round clock tick failed; ending the round and restoring the arena", exception);
        try {
            endRound(EndReason.ERROR);
        } catch (RuntimeException endFailure) {
            plugin.getLogger().log(Level.SEVERE,
                    "Ending the round after a clock failure also failed", endFailure);
            failRestore(endFailure);
        }
    }

    /** Reloads config + arena store. Only safe while idle: nothing live can be swapped under a round. */
    public boolean reload() {
        if (round.state() != RoundState.IDLE) return false;
        plugin.reloadConfig();
        settings.set(PluginSettings.from(plugin.getConfig(), plugin.getLogger()));
        arenaConfigReload.run();
        arenaStore.load();
        snapshotStore.preload(arenaStore.activeMapId()); // re-warm after the map switch/reload
        arenaStatus.refresh();
        protection.reload(loadSnapshot(arenaStore.activeMapId()));
        return true;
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
