package com.hizeric.battlegrounds.round;

import org.bukkit.Location;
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
        rounds.onDeath(event.getEntity());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Location target = rounds.respawnLocation(event.getPlayer());
        if (target != null) event.setRespawnLocation(target);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        rounds.onJoin(event.getPlayer());
    }
}
