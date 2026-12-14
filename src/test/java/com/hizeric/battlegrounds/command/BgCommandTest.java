package com.hizeric.battlegrounds.command;

import com.hizeric.battlegrounds.round.RoundState;
import com.hizeric.battlegrounds.round.RoundTestHarness;
import org.bukkit.Location;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BgCommandTest {

    private RoundTestHarness harness;
    private BgCommand command;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        harness = new RoundTestHarness(tempDir);
        command = new BgCommand(harness.plugin, harness.service, harness.store,
                harness.snapshots, harness.settings, harness.protection, harness.status, null,
                new com.hizeric.battlegrounds.gui.GuiService(harness.plugin, harness.service,
                        harness.credits, harness.loadouts, harness.market));
        harness.server.getPluginManager().registerEvents(command, harness.plugin);
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void joinRequiresUsePermission() {
        harness.player.addAttachment(harness.plugin, "battlegrounds.use", false);

        command.execute(harness.player, new String[]{"join"});

        assertFalse(harness.service.round().isParticipant(harness.player.getUniqueId()));
    }

    @Test
    void adminSubcommandRequiresAdminPermission() {
        command.execute(harness.player, new String[]{"round", "start"});
        assertEquals(RoundState.IDLE, harness.service.round().state());
    }

    @Test
    void hubInsideTheArenaIsRejected() {
        harness.player.setOp(true);
        harness.player.teleport(new Location(harness.world, 5, 65, 5));

        command.execute(harness.player, new String[]{"sethub"});

        assertEquals("hub", harness.settings.get().hub().getWorld().getName());
    }

    @Test
    void pos1AndPos2ThenSetregionPersistsBounds() {
        harness.player.setOp(true);
        harness.player.teleport(new Location(harness.world, 0, 60, 0));
        command.execute(harness.player, new String[]{"pos1"});
        harness.player.teleport(new Location(harness.world, 3, 62, 4));
        command.execute(harness.player, new String[]{"pos2"});

        command.execute(harness.player, new String[]{"setregion"});

        assertEquals(4, harness.store.region().sizeX());
        assertEquals(5, harness.store.region().sizeZ());
    }

    @Test
    void mapSwitchIsRefusedWhileRunning() {
        harness.player.setOp(true);
        harness.store.setRegion("other", harness.world, harness.store.region().min(), harness.store.region().max());
        harness.service.startRound();

        command.execute(harness.player, new String[]{"map", "other"});

        assertEquals("default", harness.store.activeMapId());
    }

    @Test
    void captureIsRefusedWhileLockedAndPointsAtStagedRecovery() throws Exception {
        harness.player.setOp(true);
        harness.player.teleport(new Location(harness.hubWorld, 0, 64, 0));
        harness.service.round().recover();
        harness.service.round().restoreFailed();
        harness.world.getBlockAt(1, 64, 1).setType(org.bukkit.Material.STONE);

        command.execute(harness.player, new String[]{"map", "capture"});

        // The baseline must not be overwritten by the unverified world.
        assertEquals("minecraft:air",
                harness.snapshots.load("default").stateAt(1, 64, 1));
        assertTrue(harness.player.nextMessage().contains("stage force"));
    }

    @Test
    void stagedForceCaptureStillRecoversALockedArena() throws Exception {
        harness.player.setOp(true);
        harness.service.round().recover();
        harness.service.round().restoreFailed();
        harness.world.getBlockAt(1, 64, 1).setType(org.bukkit.Material.STONE);
        var regen = com.hizeric.battlegrounds.arena.ArenaRegeneration.start(
                harness.plugin, tempDir.resolve("battleground").toFile(),
                com.hizeric.battlegrounds.arena.ArenaConfig.defaults(), java.util.List.of());
        var cmd = new BgCommand(harness.plugin, harness.service, harness.store, harness.snapshots,
                harness.settings, harness.protection, harness.status, regen,
                new com.hizeric.battlegrounds.gui.GuiService(harness.plugin, harness.service,
                        harness.credits, harness.loadouts, harness.market));
        try {
            cmd.execute(harness.player, new String[]{"arena", "capture", "stage", "force"});
            assertTrue(regen.capture().pending("default") != null);

            cmd.execute(harness.player, new String[]{"arena", "capture", "confirm"});

            assertEquals("minecraft:stone", regen.snapshots().load("default").stateAt(1, 64, 1));
        } finally {
            regen.shutdown();
        }
    }

    @Test
    void captureIsRefusedWhileRunning() throws Exception {
        harness.player.setOp(true);
        harness.world.getBlockAt(1, 64, 1).setType(org.bukkit.Material.STONE);
        harness.service.startRound();

        command.execute(harness.player, new String[]{"map", "capture"});

        assertEquals("minecraft:air", harness.snapshots.load("default").stateAt(1, 64, 1));
    }

    @Test
    void adminCanEndTheRound() {
        harness.player.setOp(true);
        harness.service.startRound();

        command.execute(harness.player, new String[]{"round", "end"});

        assertEquals(RoundState.RESTORING, harness.service.round().state());
        assertEquals(1, harness.restore.beginCount());
    }

    @Test
    void marketAndLoadoutRequireRoundParticipation() {
        harness.player.setOp(true);

        command.execute(harness.player, new String[]{"market"});
        assertTrue(harness.player.nextMessage().contains("only use the market"));

        command.execute(harness.player, new String[]{"loadout"});
        assertTrue(harness.player.nextMessage().contains("only use the loadout"));
    }

    // ------------------------------------------------------------------ map set / wand

    private org.bukkit.inventory.ItemStack wandInInventory() {
        for (org.bukkit.inventory.ItemStack item : harness.player.getInventory().getContents()) {
            if (item != null && item.getType() == org.bukkit.Material.WOODEN_AXE) return item;
        }
        return null;
    }

    private int wandCount() {
        int count = 0;
        for (org.bukkit.inventory.ItemStack item : harness.player.getInventory().getContents()) {
            if (item != null && item.getType() == org.bukkit.Material.WOODEN_AXE) count++;
        }
        return count;
    }

    private void wandClick(org.bukkit.event.block.Action action, int x, int y, int z,
                           org.bukkit.inventory.ItemStack wand) {
        var event = new org.bukkit.event.player.PlayerInteractEvent(harness.player, action, wand,
                harness.world.getBlockAt(x, y, z), org.bukkit.block.BlockFace.UP,
                org.bukkit.inventory.EquipmentSlot.HAND);
        harness.server.getPluginManager().callEvent(event);
        org.junit.jupiter.api.Assertions.assertTrue(event.isCancelled(),
                "wand click should be cancelled so the axe does not strip/place");
    }

    @Test
    void mapSetWithoutSelectionGivesOneTaggedWandAndCreatesNothing() {
        harness.player.setOp(true);

        command.execute(harness.player, new String[]{"map", "set", "other"});

        var wand = wandInInventory();
        assertEquals(org.bukkit.Material.WOODEN_AXE, wand.getType());
        assertTrue(wand.getItemMeta().getPersistentDataContainer().has(
                new org.bukkit.NamespacedKey(harness.plugin, "selection_wand"),
                org.bukkit.persistence.PersistentDataType.BYTE));
        assertFalse(harness.store.mapIds().contains("other"));

        // Still no complete selection: re-running must not hand out a second wand.
        command.execute(harness.player, new String[]{"map", "set", "other"});
        assertEquals(1, wandCount());
    }

    @Test
    void wandClicksThenMapSetCreatesAndCapturesNewMap() {
        harness.player.setOp(true);
        command.execute(harness.player, new String[]{"map", "set", "other"});
        var wand = wandInInventory();
        harness.player.getInventory().setItemInMainHand(wand);

        wandClick(org.bukkit.event.block.Action.LEFT_CLICK_BLOCK, 20, 60, 20, wand);
        command.execute(harness.player, new String[]{"map", "set", "other"});
        assertEquals(1, wandCount());
        assertFalse(harness.store.mapIds().contains("other"));
        wandClick(org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK, 23, 62, 23, wand);

        harness.player.teleport(new Location(harness.hubWorld, 0, 64, 0));
        command.execute(harness.player, new String[]{"map", "set", "other"});

        assertEquals("other", harness.store.activeMapId());
        assertEquals(4, harness.store.region().sizeX());
        assertEquals(4, harness.store.region().sizeZ());
        assertTrue(harness.snapshots.exists("other"));
    }

    @Test
    void wandInHandCancelsBlockBreak() {
        harness.player.setOp(true);
        command.execute(harness.player, new String[]{"map", "set", "other"});
        harness.player.getInventory().setItemInMainHand(wandInInventory());

        var withWand = new org.bukkit.event.block.BlockBreakEvent(
                harness.world.getBlockAt(30, 64, 30), harness.player);
        harness.server.getPluginManager().callEvent(withWand);
        assertTrue(withWand.isCancelled());

        harness.player.getInventory().setItemInMainHand(null);
        var withoutWand = new org.bukkit.event.block.BlockBreakEvent(
                harness.world.getBlockAt(31, 64, 30), harness.player);
        harness.server.getPluginManager().callEvent(withoutWand);
        assertFalse(withoutWand.isCancelled());
    }

    @Test
    void nonAdminWandInteractionIsNotCancelled() {
        harness.player.setOp(true);
        command.execute(harness.player, new String[]{"map", "set", "other"});
        var wand = wandInInventory();
        harness.player.setOp(false);
        harness.player.getInventory().setItemInMainHand(wand);

        var event = new org.bukkit.event.player.PlayerInteractEvent(harness.player,
                org.bukkit.event.block.Action.LEFT_CLICK_BLOCK, wand,
                harness.world.getBlockAt(20, 60, 20), org.bukkit.block.BlockFace.UP,
                org.bukkit.inventory.EquipmentSlot.HAND);
        harness.server.getPluginManager().callEvent(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void offHandWandSelectsAndCancels() {
        harness.player.setOp(true);
        command.execute(harness.player, new String[]{"map", "set", "other"});
        var wand = wandInInventory();
        harness.player.getInventory().setItemInMainHand(null);
        harness.player.getInventory().setItemInOffHand(wand);

        var left = new org.bukkit.event.player.PlayerInteractEvent(harness.player,
                org.bukkit.event.block.Action.LEFT_CLICK_BLOCK, wand,
                harness.world.getBlockAt(20, 60, 20), org.bukkit.block.BlockFace.UP,
                org.bukkit.inventory.EquipmentSlot.OFF_HAND);
        harness.server.getPluginManager().callEvent(left);
        assertTrue(left.isCancelled());

        var right = new org.bukkit.event.player.PlayerInteractEvent(harness.player,
                org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK, wand,
                harness.world.getBlockAt(23, 62, 23), org.bukkit.block.BlockFace.UP,
                org.bukkit.inventory.EquipmentSlot.OFF_HAND);
        harness.server.getPluginManager().callEvent(right);
        assertTrue(right.isCancelled());

        harness.player.teleport(new Location(harness.hubWorld, 0, 64, 0));
        command.execute(harness.player, new String[]{"map", "set", "other"});
        assertTrue(harness.store.mapIds().contains("other"));

        var broken = new org.bukkit.event.block.BlockBreakEvent(
                harness.world.getBlockAt(30, 64, 30), harness.player);
        harness.server.getPluginManager().callEvent(broken);
        assertTrue(broken.isCancelled(), "an off-hand wand also cancels block break");
    }

    @Test
    void mapSetWithExistingDefaultFails() {
        harness.player.setOp(true);

        command.execute(harness.player, new String[]{"map", "set"});

        assertTrue(harness.player.nextMessage().contains("already exists"));
        assertEquals(List.of("default"), harness.store.mapIds());
        assertEquals("default", harness.store.activeMapId());
    }

    @Test
    void mapSetRejectsInvalidName() {
        harness.player.setOp(true);

        command.execute(harness.player, new String[]{"map", "set", "Bad!Name"});

        assertEquals(List.of("default"), harness.store.mapIds());
    }

    @Test
    void mapSetRefusedWhileRunning() {
        harness.player.setOp(true);
        harness.player.teleport(new Location(harness.world, 20, 60, 20));
        command.execute(harness.player, new String[]{"pos1"});
        harness.player.teleport(new Location(harness.world, 23, 62, 23));
        command.execute(harness.player, new String[]{"pos2"});
        harness.player.teleport(new Location(harness.hubWorld, 0, 64, 0));
        harness.service.startRound();

        command.execute(harness.player, new String[]{"map", "set", "fresh"});

        assertFalse(harness.store.mapIds().contains("fresh"));
        assertEquals("default", harness.store.activeMapId());
    }

    @Test
    void mapSetInsideFootprintRefusedThenSucceedsFromOutside() {
        harness.player.setOp(true);
        // Legacy pos1/pos2 commands feed the same selection mapSet consumes.
        harness.player.teleport(new Location(harness.world, 20, 60, 20));
        command.execute(harness.player, new String[]{"pos1"});
        harness.player.teleport(new Location(harness.world, 23, 62, 23));
        command.execute(harness.player, new String[]{"pos2"});

        // Still standing inside the selection: refused, selection kept.
        command.execute(harness.player, new String[]{"map", "set", "fresh"});
        assertFalse(harness.store.mapIds().contains("fresh"));

        harness.player.teleport(new Location(harness.hubWorld, 0, 64, 0));
        command.execute(harness.player, new String[]{"map", "set", "fresh"});

        assertEquals("fresh", harness.store.activeMapId());
        assertTrue(harness.snapshots.exists("fresh"));
    }

    @Test
    void mapSetRejectsDotAndOverlongNamesWithoutTouchingDefault() {
        harness.player.setOp(true);

        command.execute(harness.player, new String[]{"map", "set", "a.b"});
        assertTrue(harness.player.nextMessage().contains("Invalid map name"));
        command.execute(harness.player, new String[]{"map", "set", "a".repeat(33)});
        assertTrue(harness.player.nextMessage().contains("Invalid map name"));

        assertEquals(List.of("default"), harness.store.mapIds());
        assertEquals("default", harness.store.activeMapId());
        assertEquals(16, harness.store.region().sizeX());
    }

    @Test
    void captureConfirmRefusedWhileRunning() {
        harness.player.setOp(true);
        var regen = com.hizeric.battlegrounds.arena.ArenaRegeneration.start(
                harness.plugin, tempDir.resolve("battleground").toFile(),
                com.hizeric.battlegrounds.arena.ArenaConfig.defaults(), java.util.List.of());
        var cmd = new BgCommand(harness.plugin, harness.service, harness.store, harness.snapshots,
                harness.settings, harness.protection, harness.status, regen,
                new com.hizeric.battlegrounds.gui.GuiService(harness.plugin, harness.service,
                        harness.credits, harness.loadouts, harness.market));
        harness.service.startRound();

        cmd.execute(harness.player, new String[]{"arena", "capture", "confirm"});

        assertTrue(harness.player.nextMessage().contains("only allowed while idle or locked"));
        regen.shutdown();
    }

    @Test
    void quitClearsSelection() {
        harness.player.setOp(true);
        harness.player.teleport(new Location(harness.world, 0, 60, 0));
        command.execute(harness.player, new String[]{"pos1"});
        harness.player.teleport(new Location(harness.world, 3, 62, 4));
        command.execute(harness.player, new String[]{"pos2"});
        while (harness.player.nextMessage() != null) {
            // drain pos1/pos2 + "both corners" confirmations
        }

        harness.server.getPluginManager().callEvent(new org.bukkit.event.player.PlayerQuitEvent(
                harness.player, (net.kyori.adventure.text.Component) null));
        command.execute(harness.player, new String[]{"setregion"});

        assertTrue(harness.player.nextMessage().contains("Set pos1 and pos2"));
        assertEquals(16, harness.store.region().sizeX());
    }

    @Test
    void setHubPreservesConfigComments() throws Exception {
        harness.player.setOp(true);
        var folder = harness.plugin.getDataFolder().toPath();
        java.nio.file.Files.createDirectories(folder);
        var file = folder.resolve("config.yml");
        java.nio.file.Files.writeString(file,
                "# operator docs\nhub:\n  world: hub\n  x: 0.5 # keep me\n  y: 64.0\n  z: 0.5\n  yaw: 0.0\n  pitch: 0.0\nother: 1\n");
        harness.player.teleport(new Location(harness.hubWorld, 10, 64, 10));

        command.execute(harness.player, new String[]{"sethub"});

        String text = java.nio.file.Files.readString(file);
        assertTrue(text.contains("# operator docs"), text);
        assertTrue(text.contains("# keep me"), text);
        assertTrue(text.contains("other: 1"), text);
        assertEquals(10.0, harness.settings.get().hub().getX());
        java.nio.file.Files.deleteIfExists(file);
    }

    @Test
    void failedAtomicSaveLeavesOriginalFileIntact() throws Exception {
        var target = tempDir.resolve("config.yml");
        java.nio.file.Files.createDirectories(target);
        var sentinel = target.resolve("sentinel.txt");
        java.nio.file.Files.writeString(sentinel, "original");

        assertThrows(java.io.IOException.class, () -> BgCommand.saveAtomically(target, "replacement"));

        assertEquals("original", java.nio.file.Files.readString(sentinel));
    }

    @Test
    void restoreRetriesALockedArena() {
        harness.player.setOp(true);
        harness.service.round().recover();
        harness.service.round().restoreFailed();

        command.execute(harness.player, new String[]{"restore"});

        assertEquals(RoundState.RESTORING, harness.service.round().state());
        assertEquals(1, harness.restore.beginCount());
    }
}
