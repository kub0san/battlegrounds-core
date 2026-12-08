package com.hizeric.battlegrounds.round;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

/** Wires player lifecycle events into {@link RoundService}. */
public final class RoundListener implements Listener {

    private final RoundService rounds;

    public RoundListener(RoundService rounds) {
        this.rounds = rounds;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        rounds.onQuit(event.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        boolean respawning = rounds.onDeath(victim, killerOf(event));
        if (respawning) {
            // The authoritative round loadout is reapplied on respawn; world drops of it
            // would duplicate round equipment outside the loadout's ownership.
            event.setKeepInventory(true);
            event.getDrops().clear();
            // XP policy: round deaths lose no progress and drop no orbs into the arena.
            // The pre-round level/progress is restored from the session snapshot on exit,
            // so any XP state change during the round is discarded with the round state.
            event.setKeepLevel(true);
            event.setShouldDropExperience(false);
        }
    }

    /**
     * Attributes a death to a player from authoritative server data only: the damage source's
     * causing entity (for projectiles, the shooter/thrower per Paper's contract), then the
     * direct entity / projectile shooter. Deliberately no {@code getKiller()} fallback:
     * delayed environmental deaths after an old hit earn no credit.
     */
    static Player killerOf(PlayerDeathEvent event) {
        try {
            var source = event.getDamageSource();
            if (source != null) {
                Player causing = playerOf(source.getCausingEntity());
                if (causing != null) return causing;
                Player direct = playerOf(source.getDirectEntity());
                if (direct != null) return direct;
            }
        } catch (RuntimeException ignored) {
            // unresolvable source attributes nobody
        }
        return null;
    }

    private static Player playerOf(Entity entity) {
        if (entity instanceof Player player) return player;
        if (entity instanceof Projectile projectile
                && projectile.getShooter() instanceof Player player) return player;
        return null;
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Location target = rounds.respawnLocation(event.getPlayer());
        if (target != null) event.setRespawnLocation(target);
        rounds.onRespawn(event.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        rounds.onJoin(event.getPlayer());
    }
}
