package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Zombie;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaProtectionTest {

    private ServerMock server;
    private JavaPlugin plugin;
    private WorldMock world;
    private PlayerMock player;
    private ArenaRegion region;
    private SettingsHolder settings;
    private ArenaProtection protection;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
        world = server.addSimpleWorld("arena");
        player = server.addPlayer();
        region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 60, 0), new BlockPosition(15, 70, 15));
        settings = new SettingsHolder(PluginSettings.defaults());
        protection = new ArenaProtection(
                () -> com.hizeric.battlegrounds.arena.ArenaConfig.defaults(),
                () -> region, plugin);
        server.getPluginManager().registerEvents(protection, plugin);
        protection.reload(snapshotWith("minecraft:stone", 1, 61, 1));
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void pistonPushingIntoACapturedCellIsCancelled() {
        // Piston and pushed block sit outside the footprint; only the destination is captured.
        BlockPistonExtendEvent event = new BlockPistonExtendEvent(world.getBlockAt(-1, 61, 1),
                List.of(world.getBlockAt(0, 61, 1)), BlockFace.EAST);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void pistonRetractingIntoACapturedCellIsCancelled() {
        BlockPistonRetractEvent event = new BlockPistonRetractEvent(world.getBlockAt(-1, 61, 1),
                List.of(world.getBlockAt(0, 61, 1)), BlockFace.WEST);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void pistonMovingBlocksAwayFromCapturedStructureIsAllowed() {
        BlockPistonExtendEvent event = new BlockPistonExtendEvent(world.getBlockAt(2, 61, 1),
                List.of(world.getBlockAt(0, 61, 1)), BlockFace.WEST);
        server.getPluginManager().callEvent(event);
        assertFalse(event.isCancelled());
    }

    @Test
    void environmentalChangeOnCapturedBlockIsCancelledInNormalMode() {
        Block captured = world.getBlockAt(1, 61, 1);
        var grow = new org.bukkit.event.block.BlockGrowEvent(captured, captured.getState());
        server.getPluginManager().callEvent(grow);
        assertTrue(grow.isCancelled());

        Block uncaptured = world.getBlockAt(5, 61, 5);
        var freeGrow = new org.bukkit.event.block.BlockGrowEvent(uncaptured, uncaptured.getState());
        server.getPluginManager().callEvent(freeGrow);
        assertFalse(freeGrow.isCancelled());
    }

    @Test
    void signEditOnCapturedBlockIsCancelled() {
        var event = new org.bukkit.event.block.SignChangeEvent(world.getBlockAt(1, 61, 1), player,
                java.util.List.of(net.kyori.adventure.text.Component.text("hi")));
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void automatedTransferTouchingTheArenaIsCancelled() {
        org.bukkit.inventory.InventoryHolder holder = () -> null;
        var source = new org.mockbukkit.mockbukkit.inventory.InventoryMock(holder, 27,
                org.bukkit.event.inventory.InventoryType.CHEST) {
            @Override
            public org.bukkit.Location getLocation() {
                return new Location(world, 4, 62, 4);
            }
        };
        var destination = new org.mockbukkit.mockbukkit.inventory.InventoryMock(holder, 27,
                org.bukkit.event.inventory.InventoryType.CHEST) {
            @Override
            public org.bukkit.Location getLocation() {
                return new Location(world, 100, 62, 100);
            }
        };
        var event = new org.bukkit.event.inventory.InventoryMoveItemEvent(
                source, new ItemStack(Material.DIRT), destination, true);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void cancelsBreakingCapturedStructure() {
        BlockBreakEvent event = new BlockBreakEvent(world.getBlockAt(1, 61, 1), player);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void protectsNonSolidCapturedBlocksToo() {
        protection.reload(snapshotWith("minecraft:torch", 1, 61, 1));
        BlockBreakEvent event = new BlockBreakEvent(world.getBlockAt(1, 61, 1), player);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void adminBypassStillBreaksCapturedStructure() {
        player.setOp(true);
        BlockBreakEvent event = new BlockBreakEvent(world.getBlockAt(1, 61, 1), player);
        server.getPluginManager().callEvent(event);
        assertFalse(event.isCancelled());
    }

    @Test
    void playerPlacedBlockOnCapturedCoordinateStaysBreakable() {
        Block block = world.getBlockAt(1, 61, 1);
        server.getPluginManager().callEvent(new BlockPlaceEvent(block, block.getState(),
                block.getRelative(BlockFace.DOWN), new ItemStack(Material.STONE), player, true));

        BlockBreakEvent event = new BlockBreakEvent(block, player);
        server.getPluginManager().callEvent(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void everyMutationIsCancelledWhileRestoreIsInProgress() {
        protection.setRestoreInProgress(true, region);

        BlockBreakEvent broken = new BlockBreakEvent(world.getBlockAt(5, 62, 5), player);
        server.getPluginManager().callEvent(broken);
        assertTrue(broken.isCancelled());

        Block placedBlock = world.getBlockAt(6, 62, 5);
        BlockPlaceEvent placed = new BlockPlaceEvent(placedBlock, placedBlock.getState(),
                placedBlock.getRelative(BlockFace.DOWN), new ItemStack(Material.STONE), player, true);
        server.getPluginManager().callEvent(placed);
        assertTrue(placed.isCancelled());
    }

    @Test
    void anotherWorldsEventDoesNotClearTheArenaOverride() {
        org.bukkit.block.Block block = world.getBlockAt(1, 61, 1);
        server.getPluginManager().callEvent(new BlockPlaceEvent(block, block.getState(),
                block.getRelative(BlockFace.DOWN), new ItemStack(Material.STONE), player, true));

        WorldMock other = server.addSimpleWorld("other");
        org.bukkit.block.Block otherBlock = other.getBlockAt(1, 61, 1);
        server.getPluginManager().callEvent(new org.bukkit.event.block.BlockBurnEvent(
                otherBlock, otherBlock.getRelative(BlockFace.UP)));

        BlockBreakEvent event = new BlockBreakEvent(block, player);
        server.getPluginManager().callEvent(event);
        assertFalse(event.isCancelled());
    }

    @Test
    void adminArrowBypassesFurnitureProtectionButPlayerArrowDoesNot() {
        ArmorStand furniture = world.spawn(new Location(world, 3, 61, 3), ArmorStand.class);
        EntitySweeper.markFurniture(furniture);

        player.setOp(true);
        org.bukkit.entity.Arrow adminArrow = world.spawn(new Location(world, 2, 61, 2),
                org.bukkit.entity.Arrow.class);
        adminArrow.setShooter(player);
        var adminHit = new org.bukkit.event.entity.EntityDamageByEntityEvent(adminArrow, furniture,
                org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE, 1.0);
        server.getPluginManager().callEvent(adminHit);
        assertFalse(adminHit.isCancelled());

        player.setOp(false);
        org.bukkit.entity.Arrow playerArrow = world.spawn(new Location(world, 2, 61, 2),
                org.bukkit.entity.Arrow.class);
        playerArrow.setShooter(player);
        var playerHit = new org.bukkit.event.entity.EntityDamageByEntityEvent(playerArrow, furniture,
                org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE, 1.0);
        server.getPluginManager().callEvent(playerHit);
        assertTrue(playerHit.isCancelled());
    }

    @Test
    void sweepRemovesLooseEntitiesButKeepsPlayersAndTaggedFurniture() {
        Zombie zombie = world.spawn(new Location(world, 2, 61, 2), Zombie.class);
        ArmorStand furniture = world.spawn(new Location(world, 3, 61, 3), ArmorStand.class);
        EntitySweeper.markFurniture(furniture);

        assertEquals(1, EntitySweeper.sweep(region));

        assertFalse(zombie.isValid());
        assertTrue(furniture.isValid());
        assertTrue(player.isValid());
    }

    @Test
    void tagFurnitureMarksOnlyDecorativeEntityTypes() {
        ArmorStand stand = world.spawn(new Location(world, 3, 61, 3), ArmorStand.class);
        Zombie zombie = world.spawn(new Location(world, 2, 61, 2), Zombie.class);

        EntitySweeper.tagFurniture(region);
        EntitySweeper.sweep(region);

        assertTrue(stand.isValid());
        assertFalse(zombie.isValid());
    }

    private ArenaSnapshot snapshotWith(String state, int x, int y, int z) {
        short[] cells = new short[16 * 11 * 16];
        int offset = ((y - 60) * 16 + z) * 16 + x;
        cells[offset] = 1;
        return ArenaSnapshot.of("default", world.getUID().toString(), 0, 60, 0, 15, 70, 15, 1L,
                List.of("minecraft:air", state), Map.of(new ChunkPos(0, 0), cells), List.of());
    }
}
