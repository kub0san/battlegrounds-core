package com.hizeric.battlegrounds.round;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/** Wires player lifecycle events into {@link RoundService}. */
public final class RoundListener implements Listener {

    private final RoundService rounds;
    private final com.hizeric.battlegrounds.loadout.LoadoutService loadouts;
    private final com.hizeric.battlegrounds.gui.GuiService gui;

    public RoundListener(RoundService rounds,
                          com.hizeric.battlegrounds.loadout.LoadoutService loadouts,
                          com.hizeric.battlegrounds.gui.GuiService gui) {
        this.rounds = rounds;
        this.loadouts = loadouts;
        this.gui = gui;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        rounds.onQuit(event.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        boolean suppressDrops = rounds.onDeath(victim, killerOf(event));
        if (suppressDrops) {
            // The authoritative round loadout is reapplied on respawn, and an eliminated
            // player's originals are restored during the death event; world drops of either
            // would duplicate or destroy them outside the session's ownership.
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
     * Spatially enforces participation while a round runs; see {@link #boundary} for the
     * confinement contract. The arena's own deploy teleport is exempted explicitly.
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

    /**
     * Confinement contract while RUNNING: any-cause teleport or movement exiting the
     * footprint is cancelled for every participant, administrators included — {@code /bg
     * leave} is the only exit. Cross-plugin teleports (RTP, TPA, spawn, ender pearl, chorus)
     * are subject to the same confinement. Non-participant administrators stay exempt on
     * the way in so they can enter a running arena to moderate.
     */
    private void boundary(org.bukkit.event.Cancellable event, Player player,
                          Location from, Location to) {
        if (from == null || to == null) return;
        if (rounds.round().state() != RoundState.RUNNING) return;
        if (rounds.isPendingTeleport(player)) return;
        ArenaRegion region = rounds.activeRegion();
        if (region == null) return;
        boolean wasIn = region.containsHorizontal(from);
        boolean nowIn = region.containsHorizontal(to);
        if (wasIn == nowIn) return;
        if (rounds.isParticipant(player) && !nowIn) {
            event.setCancelled(true);
            player.sendMessage(MiniMessage.miniMessage().deserialize(
                    "<red>You cannot leave the arena during a round; use /bg leave."));
        } else if (!rounds.isParticipant(player) && nowIn
                && !player.hasPermission("battlegrounds.admin")) {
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
     * only ever decrease, and pickups are refused entirely so nothing can be reacquired).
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
        // Min-rule reconciliation cannot tell a just-consumed stack from an identical pickup,
        // so participants pick up nothing: counts can never be replenished by the world.
        event.setCancelled(true);
    }

    @EventHandler
    public void onPickupArrow(PlayerPickupArrowEvent event) {
        if (rounds.isParticipant(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    /**
     * Combat participation boundary: during a round, a participant and a non-participant must
     * not damage each other in either direction (projectiles included, resolved at hit time,
     * so a shot fired before round end is judged by participation when it lands). Admins are
     * exempt on both sides. Arena furniture (item frames, armor stands) is also protected.
     */
    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (rounds.round().state() != RoundState.RUNNING) return;
        Entity victim = event.getEntity();
        Player attacker = attackerOf(event.getDamager());
        if (victim instanceof ItemFrame || victim instanceof ArmorStand) {
            if (inArena(victim.getLocation()) && !isAdmin(attacker)) {
                event.setCancelled(true);
            }
            return;
        }
        if (!(victim instanceof Player victimPlayer)) return;
        if (attacker == null || attacker.equals(victimPlayer)) return;
        if (isAdmin(attacker) || isAdmin(victimPlayer)) return;
        if (rounds.isParticipant(attacker) != rounds.isParticipant(victimPlayer)) {
            event.setCancelled(true);
        }
    }

    private static Player attackerOf(Entity damager) {
        if (damager instanceof Player player) return player;
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Player player) return player;
        if (damager instanceof TNTPrimed tnt && tnt.getSource() instanceof Player player) return player;
        return null;
    }

    private static boolean isAdmin(Player player) {
        return player != null && player.hasPermission("battlegrounds.admin");
    }

    private boolean inArena(Location location) {
        ArenaRegion region = rounds.activeRegion();
        return location != null && region != null && region.contains(location);
    }

    /**
     * Item frames and armor stands survive the end-of-round sweep as preserved furniture, so
     * stashing round equipment on them would duplicate it on the next rebuild. Participants
     * cannot manipulate them inside the arena; flower pots and lecterns get the same rule.
     */
    @EventHandler
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        if (!rounds.isParticipant(player)) return;
        Entity target = event.getRightClicked();
        if ((target instanceof ItemFrame || target instanceof ArmorStand)
                && inArena(target.getLocation())) {
            event.setCancelled(true);
            player.sendMessage(MiniMessage.miniMessage().deserialize(
                    "<red>You cannot use arena furniture during a round."));
        }
    }

    @EventHandler
    public void onInteractBlock(PlayerInteractEvent event) {
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK
                || event.getClickedBlock() == null) return;
        if (!rounds.isParticipant(event.getPlayer())) return;
        Material type = event.getClickedBlock().getType();
        if ((type == Material.FLOWER_POT || type == Material.LECTERN)
                && inArena(event.getClickedBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        if (rounds.round().state() != RoundState.RUNNING) return;
        if (!inArena(event.getEntity().getLocation())) return;
        if (event.getRemover() instanceof Player remover && isAdmin(remover)) return;
        event.setCancelled(true);
    }

    /**
     * Container policy for participants: external storage is closed for the whole round.
     * Block-entity contents are outside the snapshot, and location-based checks miss real
     * escape routes — Ender Chests (holder is the player, type is ENDER_CHEST), shulker-box
     * interfaces (including item-backed ones with no block location) and containers just
     * outside the boundary reachable from inside. Denying by default covers all of them;
     * the player's own inventory/crafting grid and this plugin's menus stay usable.
     */
    @EventHandler
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        if (!rounds.isParticipant(player)) return;
        org.bukkit.event.inventory.InventoryType type = event.getInventory().getType();
        if (type == org.bukkit.event.inventory.InventoryType.PLAYER
                || type == org.bukkit.event.inventory.InventoryType.CRAFTING) return;
        if (gui != null && gui.hasOpenMenu(player)) return;
        event.setCancelled(true);
        player.sendMessage(MiniMessage.miniMessage().deserialize(
                "<red>You cannot use external storage during a round."));
    }
}

