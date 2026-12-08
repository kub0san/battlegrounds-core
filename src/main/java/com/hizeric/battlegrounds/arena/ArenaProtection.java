package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.util.BlockKey;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Keeps the captured arena structure immutable while player-placed blocks stay breakable, and
 * unconditionally freezes every block mutation inside the region while a restore is in progress.
 *
 * <p>Two independent gates:</p>
 * <ul>
 *   <li><b>Normal protection</b> (config toggle, admin bypass): captured non-air blocks cannot be
 *       broken or exploded, environmental changes to captured cells and sign edits are cancelled,
 *       and automated inventory transfers inside the footprint are blocked; player-placed
 *       overrides stay breakable.</li>
 *   <li><b>Restore freeze</b> (always on, no bypass): while the snapshot is being reconciled and
 *       verified, nothing inside the pinned region may change.</li>
 * </ul>
 */
public final class ArenaProtection implements Listener {

    private static final String PROTECTION_MESSAGE = "<red>This arena is protected.";

    /** Answers "is this coordinate part of the captured, protected structure?". */
    @FunctionalInterface
    public interface CapturedBlockProvider {
        boolean isCapturedAt(int x, int y, int z);
    }

    private final Supplier<PluginSettings> settings;
    private final Supplier<ArenaRegion> activeRegion;
    /** Captured coordinates currently holding a player block. Never persisted; cleared on restore. */
    private final Set<Long> playerPlaced = ConcurrentHashMap.newKeySet();
    private volatile CapturedBlockProvider capturedAt = (x, y, z) -> false;
    private volatile boolean restoreInProgress;
    private volatile ArenaRegion restoreRegion;

    public ArenaProtection(Supplier<PluginSettings> settings, Supplier<ArenaRegion> activeRegion) {
        this.settings = settings;
        this.activeRegion = activeRegion;
    }

    /** Repoints protection at a snapshot and clears player overrides (after a restore/reload). */
    public void reload(ArenaSnapshot snapshot) {
        playerPlaced.clear();
        this.capturedAt = snapshot == null
                ? (x, y, z) -> false
                : (x, y, z) -> !ArenaSnapshot.isAir(snapshot.stateAt(x, y, z));
    }

    /**
     * Freezes arena mutations for the whole restore/verification window. Deliberately independent
     * of the protection toggle and the admin bypass.
     */
    public void setRestoreInProgress(boolean inProgress, ArenaRegion region) {
        if (inProgress) {
            this.restoreRegion = region;
            this.restoreInProgress = true;
        } else {
            this.restoreInProgress = false;
            this.restoreRegion = null;
        }
    }

    public boolean isRestoreInProgress() {
        return restoreInProgress;
    }

    /** The footprint pinned by an in-flight restore, or null when no freeze is active. */
    public ArenaRegion restoreFrozenRegion() {
        return restoreInProgress ? restoreRegion : null;
    }

    // ------------------------------------------------------------------ decisions

    private boolean protectionEnabled() {
        PluginSettings current = settings.get();
        return current != null && current.protectionEnabled();
    }

    private ArenaRegion eventRegion() {
        ArenaRegion pinned = restoreRegion;
        return restoreInProgress && pinned != null ? pinned : activeRegion.get();
    }

    private boolean isProtectedAt(int x, int y, int z) {
        return capturedAt.isCapturedAt(x, y, z) && !playerPlaced.contains(BlockKey.pack(x, y, z));
    }

    private boolean cancelBreak(int x, int y, int z, boolean adminBypass) {
        return protectionEnabled() && !adminBypass && isProtectedAt(x, y, z);
    }

    private static boolean bypass(Player player) {
        return player.hasPermission("battlegrounds.admin");
    }

    private static boolean inside(ArenaRegion region, Block block) {
        return region != null
                && region.containsBlock(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    private boolean isProtectedBlock(ArenaRegion region, Block block) {
        return inside(region, block) && isProtectedAt(block.getX(), block.getY(), block.getZ());
    }

    // ------------------------------------------------------------------ handlers

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        ArenaRegion region = eventRegion();
        Block block = event.getBlock();
        if (!inside(region, block)) return;
        int x = block.getX(), y = block.getY(), z = block.getZ();
        if (restoreInProgress || cancelBreak(x, y, z, bypass(event.getPlayer()))) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(MiniMessage.miniMessage().deserialize(PROTECTION_MESSAGE));
            return;
        }
        if (!isProtectedAt(x, y, z)) {
            // A player block on a captured coordinate is destructible; once it is gone the
            // coordinate is structure again.
            playerPlaced.remove(BlockKey.pack(x, y, z));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        ArenaRegion region = eventRegion();
        Block block = event.getBlock();
        if (!inside(region, block)) return;
        if (restoreInProgress) {
            event.setCancelled(true);
            return;
        }
        int x = block.getX(), y = block.getY(), z = block.getZ();
        if (capturedAt.isCapturedAt(x, y, z)) playerPlaced.add(BlockKey.pack(x, y, z));
    }

    @EventHandler(ignoreCancelled = true)
    public void onFluidReplace(BlockFromToEvent event) {
        ArenaRegion region = eventRegion();
        Block from = event.getBlock();
        Block to = event.getToBlock();
        if (restoreInProgress && (inside(region, from) || inside(region, to))) {
            event.setCancelled(true);
            return;
        }
        if (!restoreInProgress && protectionEnabled()
                && (isProtectedBlock(region, to) || isProtectedBlock(region, from))) {
            event.setCancelled(true);
            return;
        }
        if (!inside(region, to)) return;
        playerPlaced.remove(BlockKey.pack(to.getX(), to.getY(), to.getZ()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        ArenaRegion region = eventRegion();
        Block block = event.getBlock();
        if (restoreInProgress && inside(region, block)) {
            event.setCancelled(true);
            return;
        }
        if (isProtectedBlock(region, block)) {
            if (protectionEnabled()) event.setCancelled(true);
            return;
        }
        if (inside(region, block)) {
            playerPlaced.remove(BlockKey.pack(block.getX(), block.getY(), block.getZ()));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent event) {
        keepDestructible(event.blockList());
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        keepDestructible(event.blockList());
    }

    @EventHandler(ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        ArenaRegion region = eventRegion();
        if (restoreInProgress && pistonTouchesArena(region, event.getBlock(),
                event.getBlocks(), event.getDirection(), false)) {
            event.setCancelled(true);
            return;
        }
        if (movesProtectedStructure(region, event.getBlock(), event.getBlocks(),
                event.getDirection(), false)) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        ArenaRegion region = eventRegion();
        if (restoreInProgress && pistonTouchesArena(region, event.getBlock(),
                event.getBlocks(), event.getDirection(), true)) {
            event.setCancelled(true);
            return;
        }
        if (movesProtectedStructure(region, event.getBlock(), event.getBlocks(),
                event.getDirection(), true)) event.setCancelled(true);
    }

    private static boolean pistonTouchesArena(ArenaRegion region, Block piston,
                                              List<Block> blocks, BlockFace direction, boolean retract) {
        if (region == null) return false;
        if (inside(region, piston)) return true;
        BlockFace movement = retract ? direction.getOppositeFace() : direction;
        for (Block block : blocks) {
            if (inside(region, block) || inside(region, block.getRelative(movement))) return true;
        }
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        if (!restoreInProgress) return;
        ArenaRegion region = eventRegion();
        if (region == null || event.getTo() == null) return;
        if (!region.containsHorizontal(event.getFrom()) && region.containsHorizontal(event.getTo())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        if (!restoreInProgress) return;
        ArenaRegion region = eventRegion();
        if (region == null || event.getTo() == null) return;
        if (!region.containsHorizontal(event.getFrom()) && region.containsHorizontal(event.getTo())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onForm(BlockFormEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        cancelMutation(event, event.getBlock(), event.getBlockClicked());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        cancelMutation(event, event.getBlock(), event.getBlockClicked());
    }

    @EventHandler(ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityBlockForm(EntityBlockFormEvent event) {
        cancelMutation(event, event.getBlock());
    }

    @EventHandler(ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent event) {
        cancelMutation(event, event.getBlock(), event.getBlocks());
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpongeAbsorb(SpongeAbsorbEvent event) {
        cancelMutation(event, event.getBlock(), event.getBlocks());
    }

    /**
     * Sign text is block-entity state outside the snapshot: editing a captured sign would
     * survive regeneration. Cancel edits on protected signs (admins bypass in normal mode;
     * the restore freeze has no bypass).
     */
    @EventHandler(ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        ArenaRegion region = eventRegion();
        Block block = event.getBlock();
        if (restoreInProgress) {
            if (inside(region, block)) event.setCancelled(true);
            return;
        }
        if (protectionEnabled() && isProtectedBlock(region, block) && !bypass(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    /**
     * Automated transfers (hoppers) move items without any inventory-open event. Their
     * contents are outside the snapshot, so transfers touching the footprint are cancelled
     * during rounds and freezes alike.
     */
    @EventHandler(ignoreCancelled = true)
    public void onInventoryMove(InventoryMoveItemEvent event) {
        if (!restoreInProgress && !protectionEnabled()) return;
        ArenaRegion region = eventRegion();
        if (inventoryInside(event.getSource(), region)
                || inventoryInside(event.getDestination(), region)) {
            event.setCancelled(true);
        }
    }

    private static boolean inventoryInside(org.bukkit.inventory.Inventory inventory,
                                           ArenaRegion region) {
        if (inventory == null || region == null) return false;
        org.bukkit.Location at = inventory.getLocation();
        return at != null && region.contains(at);
    }

    /**
     * Freeze: cancel any mutation touching the pinned footprint. Normal protection: cancel
     * mutations whose target cell is captured structure (growth, spread, fading, buckets,
     * entity changes), so the captured arena cannot drift during a round. Player-overridden
     * cells stay changeable in normal mode.
     */
    private void cancelMutation(org.bukkit.event.Cancellable event, Block... blocks) {
        ArenaRegion region = eventRegion();
        if (restoreInProgress) {
            for (Block block : blocks) {
                if (block != null && inside(region, block)) {
                    event.setCancelled(true);
                    return;
                }
            }
        } else if (protectionEnabled()) {
            for (Block block : blocks) {
                if (block != null && isProtectedBlock(region, block)) {
                    event.setCancelled(true);
                    return;
                }
            }
        }
    }

    private void cancelMutation(org.bukkit.event.Cancellable event, Block block,
                                       List<BlockState> states) {
        ArenaRegion region = eventRegion();
        if (restoreInProgress) {
            if (inside(region, block)) {
                event.setCancelled(true);
                return;
            }
            for (BlockState state : states) {
                if (inside(region, state.getBlock())) {
                    event.setCancelled(true);
                    return;
                }
            }
        } else if (protectionEnabled()) {
            if (isProtectedBlock(region, block)) {
                event.setCancelled(true);
                return;
            }
            for (BlockState state : states) {
                if (isProtectedBlock(region, state.getBlock())) {
                    event.setCancelled(true);
                    return;
                }
            }
        }
    }

    /**
     * Normal protection for pistons: cancel when the piston, a moved block, or a moved block's
     * destination is protected structure. Checking only sources lets a piston outside the arena
     * shove blocks into (or pull them out of) the captured footprint.
     */
    private boolean movesProtectedStructure(ArenaRegion region, Block piston,
                                            List<Block> blocks, BlockFace direction,
                                            boolean retract) {
        if (!protectionEnabled() || region == null) return false;
        if (isProtectedBlock(region, piston)) return true;
        BlockFace movement = retract ? direction.getOppositeFace() : direction;
        for (Block block : blocks) {
            if (isProtectedBlock(region, block)) return true;
            Block destination = block.getRelative(movement);
            if (inside(region, destination)
                    && isProtectedAt(destination.getX(), destination.getY(), destination.getZ())) {
                return true;
            }
        }
        return false;
    }

    /** Strips captured blocks out of an explosion's block list, drops overrides for the rest. */
    private void keepDestructible(List<Block> blocks) {
        if (blocks.isEmpty()) return;
        ArenaRegion region = eventRegion();
        boolean enabled = protectionEnabled();
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            Block block = it.next();
            if (restoreInProgress && inside(region, block)) {
                it.remove();
            } else if (isProtectedBlock(region, block)) {
                if (enabled) it.remove();
            } else if (inside(region, block)) {
                playerPlaced.remove(BlockKey.pack(block.getX(), block.getY(), block.getZ()));
            }
        }
    }
}
