package com.hizeric.battlegrounds.player;

import com.hizeric.battlegrounds.player.PlayerSessionService.CaptureResult;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerSessionServiceTest {

    private ServerMock server;
    private PlayerSessionService sessions;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        sessions = new PlayerSessionService(tempDir, Logger.getLogger("test"));
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private void giveKit(PlayerMock player) {
        player.getInventory().setStorageContents(new ItemStack[36]);
        player.getInventory().setItem(0, new ItemStack(Material.IRON_SWORD));
    }

    @Test
    void captureAndRestoreRoundTripsInventoryArmorAndState() {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        player.getInventory().setChestplate(new ItemStack(Material.NETHERITE_CHESTPLATE));
        player.getInventory().setItemInOffHand(new ItemStack(Material.SHIELD));
        player.getInventory().setHeldItemSlot(0);
        player.setFoodLevel(7);
        player.setLevel(12);

        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));
        giveKit(player);
        assertEquals(Material.IRON_SWORD, player.getInventory().getItem(0).getType());

        assertTrue(sessions.restore(player));
        assertEquals(Material.DIAMOND, player.getInventory().getItem(0).getType());
        assertEquals(3, player.getInventory().getItem(0).getAmount());
        assertEquals(Material.NETHERITE_CHESTPLATE, player.getInventory().getChestplate().getType());
        assertEquals(Material.SHIELD, player.getInventory().getItemInOffHand().getType());
        assertEquals(7, player.getFoodLevel());
        assertEquals(12, player.getLevel());
    }

    @Test
    void captureNeverOverwritesAnExistingSnapshot() {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));

        giveKit(player);
        assertEquals(CaptureResult.ALREADY_PRESENT, sessions.capture(player));

        assertTrue(sessions.restore(player));
        assertEquals(Material.DIAMOND, player.getInventory().getItem(0).getType());
    }

    @Test
    void secondRestoreIsANoOp() {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        sessions.capture(player);
        giveKit(player);

        assertTrue(sessions.restore(player));
        player.getInventory().setItem(1, new ItemStack(Material.EMERALD));
        assertFalse(sessions.restore(player));
        assertEquals(Material.DIAMOND, player.getInventory().getItem(0).getType());
        assertEquals(Material.EMERALD, player.getInventory().getItem(1).getType());
    }

    @Test
    void pendingSnapshotSurvivesServiceRestart() {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        sessions.capture(player);
        giveKit(player);

        PlayerSessionService restarted = new PlayerSessionService(tempDir, Logger.getLogger("test"));
        assertTrue(restarted.hasSnapshot(player.getUniqueId()));
        assertTrue(restarted.restore(player));
        assertEquals(Material.DIAMOND, player.getInventory().getItem(0).getType());
    }

    @Test
    void corruptSnapshotBlocksRecaptureAndIsRetained() throws Exception {
        PlayerMock player = server.addPlayer();
        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        Files.writeString(file, "storage: not-a-valid-snapshot\n");

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));

        assertEquals(CaptureResult.BLOCKED_UNREADABLE, reloaded.capture(player));
        assertTrue(Files.exists(file));
        assertEquals("storage: not-a-valid-snapshot\n", Files.readString(file));
    }

    @Test
    void tamperedSnapshotIsBlockedAndRetained() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        sessions.capture(player);

        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        String content = Files.readString(file);
        Files.writeString(file, content.replaceFirst("storage: \\S+", "storage: AAAA"));

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));
        assertEquals(CaptureResult.BLOCKED_UNREADABLE, reloaded.capture(player));
        assertTrue(Files.exists(file));
    }

    @Test
    void futureSnapshotVersionIsBlockedAndRetained() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        sessions.capture(player);

        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        String content = Files.readString(file).replaceFirst("version: \\d+", "version: 99");
        Files.writeString(file, content);

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));
        assertEquals(CaptureResult.BLOCKED_UNREADABLE, reloaded.capture(player));
        assertTrue(Files.exists(file));
    }

    @Test
    void persistFailureIsReportedAndNothingIsRetained() throws Exception {
        Path notADirectory = tempDir.resolve("not-a-dir");
        Files.writeString(notADirectory, "x");
        PlayerSessionService broken = new PlayerSessionService(notADirectory, Logger.getLogger("test"));
        PlayerMock player = server.addPlayer();

        assertEquals(CaptureResult.PERSIST_FAILED, broken.capture(player));
        assertFalse(broken.hasSnapshot(player.getUniqueId()));
    }

    @Test
    void noTempFilesRemainAfterCapture() throws Exception {
        PlayerMock player = server.addPlayer();
        sessions.capture(player);
        try (var stream = Files.list(tempDir)) {
            assertTrue(stream.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void saturationRoundTrips() {
        PlayerMock player = server.addPlayer();
        player.setSaturation(3.5f);
        sessions.capture(player);
        player.setSaturation(20f);
        assertTrue(sessions.restore(player));
        assertEquals(3.5f, player.getSaturation(), 0.001f);
    }

    @Test
    void cursorItemRoundTripsThroughCaptureAndRestore() {
        PlayerMock player = server.addPlayer();
        player.setItemOnCursor(new ItemStack(Material.EMERALD, 5));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));

        player.setItemOnCursor(new ItemStack(Material.DIRT, 2)); // round item on cursor
        assertTrue(sessions.restore(player));
        assertEquals(Material.EMERALD, player.getItemOnCursor().getType());
        assertEquals(5, player.getItemOnCursor().getAmount());
    }

    @Test
    void potionEffectsAreCapturedAndRoundEffectsDoNotLeak() {
        PlayerMock player = server.addPlayer();
        player.addPotionEffect(new org.bukkit.potion.PotionEffect(
                org.bukkit.potion.PotionEffectType.SPEED, 1200, 1, true, true, true));
        player.setFireTicks(0);
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));

        player.removePotionEffect(org.bukkit.potion.PotionEffectType.SPEED);
        player.addPotionEffect(new org.bukkit.potion.PotionEffect(
                org.bukkit.potion.PotionEffectType.STRENGTH, 600, 0, false, true, true));
        player.setFireTicks(80);

        assertTrue(sessions.restore(player));
        assertTrue(player.hasPotionEffect(org.bukkit.potion.PotionEffectType.SPEED));
        assertEquals(1200, player.getPotionEffect(org.bukkit.potion.PotionEffectType.SPEED).getDuration());
        assertFalse(player.hasPotionEffect(org.bukkit.potion.PotionEffectType.STRENGTH));
        assertEquals(0, player.getFireTicks());
    }

    @Test
    void tamperedScalarFieldIsBlockedAndRetained() throws Exception {
        PlayerMock player = server.addPlayer();
        player.setFoodLevel(20);
        sessions.capture(player);

        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        String content = Files.readString(file);
        Files.writeString(file, content.replaceFirst("food: 20", "food: 5"));

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));
        assertEquals(CaptureResult.BLOCKED_UNREADABLE, reloaded.capture(player));
        assertTrue(Files.exists(file));
    }

    @Test
    void snapshotForAnotherUuidIsBlockedAndRetained() throws Exception {
        PlayerMock player = server.addPlayer();
        sessions.capture(player);

        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        String content = Files.readString(file);
        Files.writeString(file, content.replaceFirst(
                "player: \\S+", "player: " + java.util.UUID.randomUUID()));

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));
        assertEquals(CaptureResult.BLOCKED_UNREADABLE, reloaded.capture(player));
        assertTrue(Files.exists(file));
    }

    @Test
    void saveHandoffRunsBeforeSnapshotConsumption() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        sessions.capture(player);
        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        boolean[] existedDuringSave = {false};
        sessions.setSaveOperationForTests(p -> existedDuringSave[0] = Files.exists(file));

        assertTrue(sessions.restore(player));
        assertTrue(existedDuringSave[0]); // handoff happened while recovery copy still existed
        assertFalse(Files.exists(file)); // ...and only then was it consumed
    }

    @Test
    void saveHandoffFailureRetainsSnapshot() {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        sessions.capture(player);
        sessions.setSaveOperationForTests(p -> {
            throw new IllegalStateException("disk full");
        });

        assertFalse(sessions.restore(player));
        assertTrue(sessions.hasSnapshot(player.getUniqueId()));
    }

    @Test
    void restoreAllOnlineRestoresEveryCapturedPlayer() {
        PlayerMock first = server.addPlayer();
        PlayerMock second = server.addPlayer();
        first.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        second.getInventory().setItem(0, new ItemStack(Material.EMERALD));
        sessions.capture(first);
        sessions.capture(second);
        giveKit(first);
        giveKit(second);

        sessions.restoreAllOnline();

        assertEquals(Material.DIAMOND, first.getInventory().getItem(0).getType());
        assertEquals(Material.EMERALD, second.getInventory().getItem(0).getType());
        assertEquals(0, sessions.pendingCount());
    }
}
