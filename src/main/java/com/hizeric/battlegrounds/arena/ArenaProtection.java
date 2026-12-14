package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;

import com.hizeric.battlegrounds.util.BlockKey;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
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
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.FluidLevelChangeEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Keeps the captured arena structure immutable while player-placed blocks stay breakable, and
 * unconditionally freezes every block mutation inside the region while a restore is in progress.
 *
 * <p>Two independent gates:</p>
 * <ul>
 *   <li><b>Normal protection</b> (config toggle, admin bypass): captured non-air blocks cannot be
 *       broken, burnt, exploded, flooded away, scooped, pushed or otherwise destroyed; captured
 *       furniture entities cannot be damaged or altered; player-placed overrides stay breakable.
 *       Decisions run at {@code HIGH} so the last word is ours; bookkeeping runs at
 *       {@code MONITOR}, after every other plugin has had its say, so another plugin cancelling an
 *       event can never leave a stale "player placed this" marker behind.</li>
 *   <li><b>Restore freeze</b> (always on, no bypass): while the snapshot is being reconciled, a
 *       dedicated listener is registered at {@code HIGHEST} and cancels every mutation inside the
 *       pinned region. It exists only for the duration of the restore: the high-frequency events it
 *       needs (physics, movement) cost nothing the rest of the time.</li>
 * </ul>
 *
 * <p>When an {@link ArenaIntegrity} is attached, the first allowed change inside the active region
 * marks the arena dirty, which is what makes a crash mid-round detectable on the next boot.</p>
 */
public final class ArenaProtection implements Listener {

    private static final String PROTECTION_MESSAGE = "<red>This arena is protected.";

    /** Answers "is this coordinate part of the captured, protected structure?". */
    @FunctionalInterface
    public interface CapturedBlockProvider {
        boolean isCapturedAt(int x, int y, int z);
    }

    private final Supplier<ArenaConfig> settings;
    private final Supplier<ArenaRegion> activeRegion;
    private final Plugin plugin; // may be null in tests using the 2-arg constructor
    /** Captured coordinates currently holding a player block. Never persisted; cleared on restore. */
    private final Set<Long> playerPlaced = ConcurrentHashMap.newKeySet();
    private volatile CapturedBlockProvider capturedAt = (x, y, z) -> false;
    private volatile boolean restoreInProgress;
    private volatile ArenaRegion restoreRegion;
    private Freeze freeze;
    private ArenaIntegrity integrity;
    private Supplier<String> activeMapId = () -> null;

    public ArenaProtection(Supplier<ArenaConfig> settings, Supplier<ArenaRegion> activeRegion) {
        this(settings, activeRegion, null);
    }

    public ArenaProtection(Supplier<ArenaConfig> settings, Supplier<ArenaRegion> activeRegion,
                           Plugin plugin) {
        this.settings = settings;
        this.activeRegion = activeRegion;
        this.plugin = plugin;
    }

    /** Lets protection mark the arena dirty on the first allowed change inside the active region. */
    public void attachIntegrity(ArenaIntegrity integrity, Supplier<String> activeMapId) {
        this.integrity = integrity;
        this.activeMapId = activeMapId == null ? () -> null : activeMapId;
    }

    /** Repoints protection at a snapshot and clears player overrides (after a restore/reload). */
    public void reload(ArenaSnapshot snapshot) {
        playerPlaced.clear();
        this.capturedAt = snapshot == null
                ? (x, y, z) -> false
                : snapshot::isSolidAt;
    }

    /**
     * Freezes arena mutations for the whole restore/verification window. Deliberately independent
     * of the protection toggle and the admin bypass. Main thread only.
     */
    public void setRestoreInProgress(boolean inProgress, ArenaRegion region) {
        if (inProgress) {
            this.restoreRegion = region;
            this.restoreInProgress = true;
            startFreeze();
        } else {
            stopFreeze();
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

    private void startFreeze() {
        if (freeze != null) return;
        try {
            // Prefer the injected plugin: getProvidingPlugin depends on classloader ownership
            // and silently fails under test classloaders, which would leave restores unfrozen.
            Plugin owner = plugin != null ? plugin : JavaPlugin.getProvidingPlugin(ArenaProtection.class);
            freeze = new Freeze();
            Bukkit.getPluginManager().registerEvents(freeze, owner);
        } catch (RuntimeException e) {
            freeze = null;
            Bukkit.getLogger().log(Level.SEVERE, "Could not register the arena restore freeze; the "
                    + "restore's verification rounds are the only protection against interference.", e);
        }
    }

    private void stopFreeze() {
        if (freeze == null) return;
        HandlerList.unregisterAll(freeze);
        freeze = null;
    }

    // ------------------------------------------------------------------ decisions

    private boolean protectionEnabled() {
        ArenaConfig current = settings.get();
        return current != null && current.protectionEnabled();
    }

    private ArenaRegion region() {
        return activeRegion.get();
    }

    private boolean isProtectedAt(int x, int y, int z) {
        return capturedAt.isCapturedAt(x, y, z) && !playerPlaced.contains(BlockKey.pack(x, y, z));
    }

    private boolean isProtectedBlock(ArenaRegion region, Block block) {
        return inside(region, block) && isProtectedAt(block.getX(), block.getY(), block.getZ());
    }

    private static boolean inside(ArenaRegion region, Block block) {
        return region != null
                && region.containsBlock(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    private static boolean bypass(Player player) {
        return player != null && player.hasPermission("battlegrounds.admin");
    }

    private boolean isProtectedFurniture(Entity entity) {
        if (!protectionEnabled() || !EntitySweeper.isFurniture(entity)) return false;
        ArenaRegion region = region();
        if (region == null) return false;
        Location at = entity.getLocation();
        return region.containsBlock(at.getWorld(), at.getBlockX(), at.getBlockY(), at.getBlockZ());
    }

    private void touch(ArenaRegion region, Block block) {
        if (integrity == null || !inside(region, block)) return;
        String id = activeMapId.get();
        if (id != null) integrity.markDirty(id);
    }

    private void forget(ArenaRegion region, Block block) {
        if (inside(region, block)) playerPlaced.remove(BlockKey.pack(block.getX(), block.getY(), block.getZ()));
    }

    // ------------------------------------------------------------------ block decisions (HIGH)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        ArenaRegion region = region();
        if (!inside(region, block)) return;
        if (protectionEnabled() && !bypass(event.getPlayer())
                && isProtectedAt(block.getX(), block.getY(), block.getZ())) {
            event.setCancelled(true);
            event.getPlayer().sendRichMessage(PROTECTION_MESSAGE);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFluidReplace(BlockFromToEvent event) {
        // Flowing water and lava destroy torches, rails, redstone and carpets: protect them.
        if (protectionEnabled() && isProtectedBlock(region(), event.getToBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    // Environmental drift on captured structure in normal mode: growth, spread, fading,
    // ignition, fluid changes and dispensing must not alter the captured arena mid-round.

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onForm(BlockFormEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFluidLevel(FluidLevelChangeEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityBlockForm(EntityBlockFormEvent event) {
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent event) {
        if (!protectionEnabled()) return;
        ArenaRegion region = region();
        if (region == null) return;
        if (isProtectedBlock(region, event.getBlock())) {
            event.setCancelled(true);
            return;
        }
        for (BlockState state : event.getBlocks()) {
            if (isProtectedBlock(region, state.getBlock())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpongeAbsorb(SpongeAbsorbEvent event) {
        if (!protectionEnabled()) return;
        ArenaRegion region = region();
        if (region == null) return;
        if (isProtectedBlock(region, event.getBlock())) {
            event.setCancelled(true);
            return;
        }
        for (BlockState state : event.getBlocks()) {
            if (isProtectedBlock(region, state.getBlock())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onStructureGrow(StructureGrowEvent event) {
        if (!protectionEnabled()) return;
        ArenaRegion region = region();
        if (region == null) return;
        if (isProtectedBlock(region, event.getLocation().getBlock())) {
            event.setCancelled(true);
            return;
        }
        for (BlockState state : event.getBlocks()) {
            if (isProtectedBlock(region, state.getBlock())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        // Endermen, ravagers, withers and landing falling blocks.
        if (protectionEnabled() && isProtectedBlock(region(), event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        // Scooping captured water or lava out of the structure destroys it.
        if (!protectionEnabled() || bypass(event.getPlayer())) return;
        if (isProtectedBlock(region(), event.getBlock())) {
            event.setCancelled(true);
            event.getPlayer().sendRichMessage(PROTECTION_MESSAGE);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        keepDestructible(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        keepDestructible(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (disturbsCaptured(event.getBlock(), event.getBlocks(), event.getDirection())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (disturbsCaptured(event.getBlock(), event.getBlocks(), event.getDirection().getOppositeFace())) {
            event.setCancelled(true);
        }
    }

    /** Strips captured blocks out of an explosion's block list. */
    private void keepDestructible(List<Block> blocks) {
        if (blocks.isEmpty() || !protectionEnabled()) return;
        ArenaRegion region = region();
        if (region == null) return;
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            if (isProtectedBlock(region, it.next())) it.remove();
        }
    }

    /**
     * True when a piston would move a captured block, or push into one (a moved block's
     * destination cell holding captured structure, e.g. a torch, would be destroyed).
     */
    private boolean disturbsCaptured(Block piston, List<Block> moved, BlockFace movement) {
        if (!protectionEnabled()) return false;
        ArenaRegion region = region();
        if (region == null) return false;
        for (Block block : moved) {
            if (isProtectedBlock(region, block) || isProtectedBlock(region, block.getRelative(movement))) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ furniture (HIGH)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFurnitureDamage(EntityDamageEvent event) {
        if (!isProtectedFurniture(event.getEntity())) return;
        if (event instanceof EntityDamageByEntityEvent byEntity
                && bypass(attackerOf(byEntity.getDamager()))) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFurnitureBreak(HangingBreakEvent event) {
        if (!isProtectedFurniture(event.getEntity())) return;
        if (event instanceof HangingBreakByEntityEvent byEntity
                && bypass(attackerOf(byEntity.getRemover()))) {
            return;
        }
        event.setCancelled(true);
    }

    /** The player behind a melee or projectile damager, or null for anything else. */
    private static Player attackerOf(Entity damager) {
        if (damager instanceof Player player) return player;
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Player player) return player;
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFurnitureInteract(PlayerInteractEntityEvent event) {
        if (isProtectedFurniture(event.getRightClicked()) && !bypass(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (isProtectedFurniture(event.getRightClicked()) && !bypass(event.getPlayer())) event.setCancelled(true);
    }

    // Sign text and container contents are block-entity state; editing a captured sign or
    // pumping items with hoppers would survive regeneration. Cancel in normal mode (admins
    // bypass) and always during a restore.

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        Block block = event.getBlock();
        if (isRestoreInProgress()) {
            if (inside(restoreRegion, block)) event.setCancelled(true);
            return;
        }
        if (protectionEnabled() && isProtectedBlock(region(), block) && !bypass(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryMove(InventoryMoveItemEvent event) {
        if (!isRestoreInProgress() && !protectionEnabled()) return;
        ArenaRegion frozen = restoreRegion;
        if (inventoryInside(event.getSource(), frozen) || inventoryInside(event.getDestination(), frozen)
                || inventoryInside(event.getSource(), region())
                || inventoryInside(event.getDestination(), region())) {
            event.setCancelled(true);
        }
    }

    private static boolean inventoryInside(org.bukkit.inventory.Inventory inventory, ArenaRegion region) {
        if (inventory == null || region == null) return false;
        Location at = inventory.getLocation();
        return at != null && region.contains(at);
    }

    // ------------------------------------------------------------------ bookkeeping (MONITOR)
    // Runs after every other plugin: only changes that really happened are recorded.

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlaceCommitted(BlockPlaceEvent event) {
        Block block = event.getBlock();
        ArenaRegion region = region();
        if (!inside(region, block)) return;
        touch(region, block);
        if (capturedAt.isCapturedAt(block.getX(), block.getY(), block.getZ())) {
            playerPlaced.add(BlockKey.pack(block.getX(), block.getY(), block.getZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreakCommitted(BlockBreakEvent event) {
        ArenaRegion region = region();
        touch(region, event.getBlock());
        // Once a player block is gone the coordinate is structure again.
        forget(region, event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFluidCommitted(BlockFromToEvent event) {
        ArenaRegion region = region();
        touch(region, event.getToBlock());
        forget(region, event.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurnCommitted(BlockBurnEvent event) {
        ArenaRegion region = region();
        touch(region, event.getBlock());
        forget(region, event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplodeCommitted(BlockExplodeEvent event) {
        committedBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplodeCommitted(EntityExplodeEvent event) {
        committedBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmptyCommitted(PlayerBucketEmptyEvent event) {
        touch(region(), event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFillCommitted(PlayerBucketFillEvent event) {
        touch(region(), event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlockCommitted(EntityChangeBlockEvent event) {
        ArenaRegion region = region();
        touch(region, event.getBlock());
        forget(region, event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonCommitted(BlockPistonExtendEvent event) {
        touch(region(), event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetractCommitted(BlockPistonRetractEvent event) {
        touch(region(), event.getBlock());
    }

    private void committedBlocks(List<Block> blocks) {
        if (blocks.isEmpty()) return;
        ArenaRegion region = region();
        for (Block block : blocks) {
            touch(region, block);
            forget(region, block);
        }
    }

    // ------------------------------------------------------------------ restore freeze

    /**
     * Cancels every mutation and every entry inside the pinned region. Registered only while a
     * restore runs, at the highest priority so nothing re-enables a change after it.
     */
    public final class Freeze implements Listener {

        private ArenaRegion pinned() {
            ArenaRegion pinned = restoreRegion;
            return restoreInProgress && pinned != null ? pinned : null;
        }

        private boolean touches(Block... blocks) {
            ArenaRegion region = pinned();
            if (region == null) return false;
            for (Block block : blocks) {
                if (block != null && inside(region, block)) return true;
            }
            return false;
        }

        private void cancelIfInside(Cancellable event, Block... blocks) {
            if (touches(blocks)) event.setCancelled(true);
        }

        private void cancelIfInside(Cancellable event, Block block, List<BlockState> states) {
            ArenaRegion region = pinned();
            if (region == null) return;
            boolean hit = inside(region, block);
            for (int i = 0; !hit && i < states.size(); i++) hit = inside(region, states.get(i).getBlock());
            if (hit) event.setCancelled(true);
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onBreak(BlockBreakEvent event) {
            if (touches(event.getBlock())) {
                event.setCancelled(true);
                event.getPlayer().sendRichMessage(PROTECTION_MESSAGE);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onPlace(BlockPlaceEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onFluid(BlockFromToEvent event) {
            cancelIfInside(event, event.getBlock(), event.getToBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onFluidLevel(FluidLevelChangeEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onBurn(BlockBurnEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onBlockExplode(BlockExplodeEvent event) {
            stripInside(event.blockList());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onEntityExplode(EntityExplodeEvent event) {
            stripInside(event.blockList());
        }

        private void stripInside(List<Block> blocks) {
            ArenaRegion region = pinned();
            if (region == null || blocks.isEmpty()) return;
            blocks.removeIf(block -> inside(region, block));
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onPistonExtend(BlockPistonExtendEvent event) {
            if (pistonTouchesArena(event.getBlock(), event.getBlocks(), event.getDirection())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onPistonRetract(BlockPistonRetractEvent event) {
            if (pistonTouchesArena(event.getBlock(), event.getBlocks(), event.getDirection().getOppositeFace())) {
                event.setCancelled(true);
            }
        }

        private boolean pistonTouchesArena(Block piston, List<Block> blocks, BlockFace movement) {
            ArenaRegion region = pinned();
            if (region == null) return false;
            if (inside(region, piston) || inside(region, piston.getRelative(movement))) return true;
            for (Block block : blocks) {
                if (inside(region, block) || inside(region, block.getRelative(movement))) return true;
            }
            return false;
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onPhysics(BlockPhysicsEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onRedstone(BlockRedstoneEvent event) {
            // Not cancellable: pinning the current to its old value freezes clocks and circuits.
            if (touches(event.getBlock())) event.setNewCurrent(event.getOldCurrent());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onGrow(BlockGrowEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onForm(BlockFormEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onFade(BlockFadeEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onSpread(BlockSpreadEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onLeavesDecay(LeavesDecayEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onIgnite(BlockIgniteEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onEntityChangeBlock(EntityChangeBlockEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onBucketEmpty(PlayerBucketEmptyEvent event) {
            cancelIfInside(event, event.getBlock(), event.getBlockClicked());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onBucketFill(PlayerBucketFillEvent event) {
            cancelIfInside(event, event.getBlock(), event.getBlockClicked());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onDispense(BlockDispenseEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onEntityBlockForm(EntityBlockFormEvent event) {
            cancelIfInside(event, event.getBlock());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onFertilize(BlockFertilizeEvent event) {
            cancelIfInside(event, event.getBlock(), event.getBlocks());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onSpongeAbsorb(SpongeAbsorbEvent event) {
            cancelIfInside(event, event.getBlock(), event.getBlocks());
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onStructureGrow(StructureGrowEvent event) {
            cancelIfInside(event, event.getLocation().getBlock(), event.getBlocks());
        }

        // ---- people: nobody may walk into the footprint while it is being rebuilt

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onPlayerMove(PlayerMoveEvent event) {
            ArenaRegion region = pinned();
            if (region == null || event.getTo() == null) return;
            if (!region.containsHorizontal(event.getFrom()) && region.containsHorizontal(event.getTo())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onPlayerTeleport(PlayerTeleportEvent event) {
            ArenaRegion region = pinned();
            if (region == null) return;
            if (!region.containsHorizontal(event.getFrom()) && region.containsHorizontal(event.getTo())) {
                event.setCancelled(true);
            }
        }

        /** A player who logs in inside the footprint was never evacuated: move them out now. */
        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            ArenaRegion region = pinned();
            Player player = event.getPlayer();
            if (region == null || !region.containsHorizontal(player.getLocation())) return;
            Location destination = ArenaEvacuation.safeDestination(region, null, player.getWorld());
            if (destination != null) player.teleportAsync(destination);
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onRespawn(PlayerRespawnEvent event) {
            ArenaRegion region = pinned();
            Location target = event.getRespawnLocation();
            if (region == null || !region.containsHorizontal(target)) return;
            Location destination = ArenaEvacuation.safeDestination(region, null, target.getWorld());
            if (destination != null) event.setRespawnLocation(destination);
        }
    }
}
