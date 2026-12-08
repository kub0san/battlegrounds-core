package com.hizeric.battlegrounds.round;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/** Wires player lifecycle events into {@link RoundService}. */
public final class RoundListener implements Listener {

    private final RoundService rounds;
    private final com.hizeric.battlegrounds.loadout.LoadoutService loadouts;

    public RoundListener(RoundService rounds,
                          com.hizeric.battlegrounds.loadout.LoadoutService loadouts) {
        this.rounds = rounds;
        this.loadouts = loadouts;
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

    /**
     * Selects the destination only: Paper still resets parts of the player between this event
     * and the post-respawn lifecycle, so inventory/upgrade reapplication happens in
     * {@link #onPostRespawn(Player)}.
     */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Location target = rounds.respawnLocation(event.getPlayer());
        if (target != null) event.setRespawnLocation(target);
    }

    @EventHandler
    public void onPostRespawn(PlayerPostRespawnEvent event) {
        rounds.onPostRespawn(event.getPlayer());
    }

    /**
     * Spatially enforces participation while a round runs: a participant cannot leave the
     * footprint (and keep round state elsewhere), and a non-participant cannot walk in.
     * Administrators are exempt; the arena's own deploy teleport is exempted explicitly.
     */
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null) return;
        if (event.getFrom().getBlockX() == event.getTo().getBlockX()
                && event.getFrom().getBlockZ() == event.getTo().getBlockZ()) return;
        boundary(event, event.getPlayer(), event.getFrom(), event.getTo());
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        boundary(event, event.getPlayer(), event.getFrom(), event.getTo());
    }

    private void boundary(org.bukkit.event.Cancellable event, Player player,
                          Location from, Location to) {
        if (from == null || to == null) return;
        if (rounds.round().state() != RoundState.RUNNING) return;
        if (rounds.isPendingTeleport(player)) return;
        if (player.hasPermission("battlegrounds.admin")) return;
        ArenaRegion region = rounds.activeRegion();
        if (region == null) return;
        boolean wasIn = region.containsHorizontal(from);
        boolean nowIn = region.containsHorizontal(to);
        if (wasIn == nowIn) return;
        if (rounds.isParticipant(player) && !nowIn) {
            event.setCancelled(true);
            player.sendMessage(MiniMessage.miniMessage().deserialize(
                    "<red>You cannot leave the arena during a round; use /bg leave."));
        } else if (!rounds.isParticipant(player) && nowIn) {
            event.setCancelled(true);
            player.sendMessage(MiniMessage.miniMessage().deserialize(
                    "<red>A round is in progress in this arena."));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        rounds.onJoin(event.getPlayer());
    }

    /**
     * Round-owned durable equipment may not leave authoritative ownership: a dropped sword
     * would still be re-given on respawn, duplicating it. Consumables may drop (their counts
     * only ever decrease). Pickups follow the same split: a picked-up durable would be wiped by
     * the next rebuild, so it is refused instead.
     */
    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        if (!rounds.isParticipant(event.getPlayer())) return;
        if (!loadouts.isConsumable(event.getItemDrop().getItemStack().getType())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!rounds.isParticipant(player)) return;
        if (!loadouts.isConsumable(event.getItem().getItemStack().getType())) {
            event.setCancelled(true);
        }
    }

    /**
     * Block-entity contents are outside the snapshot, so a participant opening a container
     * inside the arena could stash round equipment where regeneration cannot see it.
     */
    @EventHandler
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        if (!rounds.isParticipant(player)) return;
        // The player's own inventory/crafting grid is not an external container.
        if (event.getInventory().getHolder() instanceof Player) return;
        Location at = event.getInventory().getLocation();
        ArenaRegion region = rounds.activeRegion();
        if (at != null && region != null && region.contains(at)) {
            event.setCancelled(true);
            player.sendMessage(MiniMessage.miniMessage().deserialize(
                    "<red>Containers cannot be used in the arena."));
        }
    }
}

