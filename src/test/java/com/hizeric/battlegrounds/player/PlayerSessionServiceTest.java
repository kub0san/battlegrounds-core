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
    void absorptionAndTotalExperienceRoundTrip() {
        PlayerMock player = server.addPlayer();
        player.setAbsorptionAmount(4.0);
        player.setTotalExperience(123);
        player.setLevel(7);

        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));
        player.setAbsorptionAmount(0);
        player.setTotalExperience(0);

        assertTrue(sessions.restore(player));
        assertEquals(4.0, player.getAbsorptionAmount());
        assertEquals(123, player.getTotalExperience());
        assertEquals(7, player.getLevel());
    }

    @Test
    void deadPlayerKeepsTheSnapshotUntilRespawn() {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));
        giveKit(player);
        player.setHealth(0);

        // Health/absorption cannot be applied while dead: the recovery copy must survive.
        assertFalse(sessions.restore(player));
        assertTrue(sessions.hasSnapshot(player.getUniqueId()));

        player.respawn();
        assertTrue(sessions.restore(player));
        assertFalse(sessions.hasSnapshot(player.getUniqueId()));
        assertEquals(Material.DIAMOND, player.getInventory().getItem(0).getType());
        assertEquals(3, player.getInventory().getItem(0).getAmount());
    }

    /** Makes the consumed marker impossible to persist (non-empty directory at the marker path). */
    private void blockConsumedMarker(PlayerMock player) throws Exception {
        Path marker = tempDir.resolve(player.getUniqueId() + ".yml.consumed");
        Files.createDirectory(marker);
        Files.writeString(marker.resolve("keep.txt"), "x");
    }

    @Test
    void undeletableRecoveryFileIsConsumedByMarkerAndNeverReappliedAfterRestart() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));
        // Make the recovery file itself impossible to delete (non-empty directory).
        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("keep.txt"), "x");
        giveKit(player);

        // Applied and saved; the separate durable marker is persisted before the handoff counts
        // as complete, so consumption succeeds even though the snapshot file cannot be deleted.
        assertTrue(sessions.restore(player));
        assertFalse(sessions.hasSnapshot(player.getUniqueId()));

        // The player plays on and obtains something new; a restart must not re-apply the snapshot.
        player.getInventory().setItem(0, new ItemStack(Material.EMERALD, 5));
        PlayerSessionService restarted = new PlayerSessionService(tempDir, Logger.getLogger("test"));
        assertTrue(restarted.isRecoveryScanComplete());
        assertFalse(restarted.hasPending(player.getUniqueId()));
        assertEquals(PlayerSessionService.RestoreOutcome.NO_SNAPSHOT, restarted.restoreOutcome(player));
        assertEquals(Material.EMERALD, player.getInventory().getItem(0).getType());
        assertEquals(5, player.getInventory().getItem(0).getAmount());
    }

    @Test
    void failedConsumedMarkerRetainsSnapshotAndFailsLoud() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));
        blockConsumedMarker(player);
        giveKit(player);

        // The marker cannot be persisted: fail (severe logged) instead of relying on memory.
        assertFalse(sessions.restore(player));
        assertTrue(sessions.hasSnapshot(player.getUniqueId()));
    }

    @Test
    void discardPendingRemovesSnapshotWithoutApplyingIt() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));

        assertTrue(sessions.discardPending(player.getUniqueId()));
        assertFalse(sessions.hasPending(player.getUniqueId()));
        assertFalse(Files.exists(tempDir.resolve(player.getUniqueId() + ".yml")));
        // Live inventory was never touched, and a restart resurrects nothing.
        assertEquals(Material.DIAMOND, player.getInventory().getItem(0).getType());
        PlayerSessionService restarted = new PlayerSessionService(tempDir, Logger.getLogger("test"));
        assertFalse(restarted.hasPending(player.getUniqueId()));
    }

    @Test
    void undeletableTombstoneDoesNotAbortStartupScan() throws Exception {
        PlayerMock plain = server.addPlayer();
        plain.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(plain));

        java.util.UUID tombstonePlayer = java.util.UUID.randomUUID();
        Path tombstone = tempDir.resolve(tombstonePlayer + ".yml");
        Files.writeString(tombstone, "consumed: true\n");
        try {
            Files.setAttribute(tombstone, "dos:readonly", true);
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Platform without DOS attributes: the delete below simply succeeds.
        }
        try {
            PlayerSessionService restarted = new PlayerSessionService(tempDir, Logger.getLogger("test"));

            assertTrue(restarted.isRecoveryScanComplete());
            assertTrue(restarted.hasSnapshot(plain.getUniqueId()));
            assertFalse(restarted.hasPending(tombstonePlayer));
        } finally {
            try {
                Files.setAttribute(tombstone, "dos:readonly", false);
            } catch (UnsupportedOperationException | java.io.IOException ignored) {
                // best-effort cleanup
            }
        }
    }

    @Test
    void versionThreeSnapshotStillDecodesAndRestores() throws Exception {
        PlayerMock player = server.addPlayer();
        String uuid = player.getUniqueId().toString();
        String storage = String.join(",", java.util.Collections.nCopies(36, "-"));
        String armor = "-,-,-,-";
        String payload = String.join("\n", uuid, storage, armor, "", "", "0", "20.0", "20",
                "0.0", "0.0", "0", "", "", "0", "0.0");
        String checksum = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Files.writeString(tempDir.resolve(uuid + ".yml"), String.join("\n",
                "version: 3",
                "player: '" + uuid + "'",
                "storage: '" + storage + "'",
                "armor: '" + armor + "'",
                "offhand: ''",
                "cursor: ''",
                "effects: ''",
                "held-slot: 0",
                "health: 20.0",
                "food: 20",
                "saturation: 0.0",
                "exp: 0.0",
                "level: 0",
                "gamemode: ''",
                "fire-ticks: 0",
                "exhaustion: 0.0",
                "checksum: '" + checksum + "'", ""));

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));

        assertTrue(reloaded.hasSnapshot(player.getUniqueId()));
        assertTrue(reloaded.restore(player));
        assertFalse(Files.exists(tempDir.resolve(uuid + ".yml")));
    }

    @Test
    void deadPlayerOutcomeIsDeferredUntilRespawn() {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        sessions.capture(player);
        giveKit(player);
        player.setHealth(0);

        assertEquals(PlayerSessionService.RestoreOutcome.DEFERRED_UNTIL_RESPAWN,
                sessions.restoreOutcome(player));
        assertTrue(sessions.hasSnapshot(player.getUniqueId()));

        player.respawn();
        assertEquals(PlayerSessionService.RestoreOutcome.RESTORED, sessions.restoreOutcome(player));
        assertEquals(PlayerSessionService.RestoreOutcome.NO_SNAPSHOT, sessions.restoreOutcome(player));
    }

    @Test
    void appliedSnapshotIsNeverReappliedOverNewerInventory() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));
        // The snapshot file itself cannot be deleted (non-empty directory), but the durable
        // consumed marker beside it still completes consumption in the same run.
        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("keep.txt"), "x");
        giveKit(player);

        assertTrue(sessions.restore(player));

        // The player plays on and obtains something new; a repeat restore is a no-op and must
        // never overwrite the newer inventory with the applied snapshot.
        player.getInventory().setItem(0, new ItemStack(Material.EMERALD, 5));
        assertFalse(sessions.restore(player));
        assertEquals(Material.EMERALD, player.getInventory().getItem(0).getType());
        assertEquals(5, player.getInventory().getItem(0).getAmount());
    }

    @Test
    void retryAfterFailedConsumptionDoesNotReapplyTheSnapshot() throws Exception {
        PlayerMock player = server.addPlayer();
        player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        assertEquals(CaptureResult.CAPTURED, sessions.capture(player));
        blockConsumedMarker(player);
        giveKit(player);

        // Applied and saved, but the recovery copy cannot be consumed yet.
        assertFalse(sessions.restore(player));

        // The player plays on and obtains something new (in production quarantined offline)...
        player.getInventory().setItem(0, new ItemStack(Material.EMERALD, 5));
        // ...then the marker becomes writable again.
        Path marker = tempDir.resolve(player.getUniqueId() + ".yml.consumed");
        Files.delete(marker.resolve("keep.txt"));
        Files.delete(marker);

        assertTrue(sessions.restore(player));
        // The retry only consumes the record; it must never overwrite the newer inventory.
        assertEquals(Material.EMERALD, player.getInventory().getItem(0).getType());
        assertEquals(5, player.getInventory().getItem(0).getAmount());
    }

    @Test
    void unreadableRecoveryDirectoryRefusesNewCaptures() throws Exception {
        Path notADirectory = tempDir.resolve("not-a-directory");
        Files.writeString(notADirectory, "x");
        PlayerSessionService broken = new PlayerSessionService(notADirectory, Logger.getLogger("test"));
        PlayerMock player = server.addPlayer();

        assertFalse(broken.isRecoveryScanComplete());
        assertEquals(CaptureResult.BLOCKED_UNREADABLE, broken.capture(player));
    }

    @Test
    void corruptSnapshotOutcomeIsBlockedUnreadableNotNoSnapshot() throws Exception {
        PlayerMock player = server.addPlayer();
        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        Files.writeString(file, "storage: not-a-valid-snapshot\n");

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));

        assertEquals(PlayerSessionService.RestoreOutcome.BLOCKED_UNREADABLE,
                reloaded.restoreOutcome(player));
        assertTrue(reloaded.hasPending(player));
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
    void unreadableDirectoryRefusesCaptureAndRetainsNothing() throws Exception {
        Path notADirectory = tempDir.resolve("not-a-dir");
        Files.writeString(notADirectory, "x");
        PlayerSessionService broken = new PlayerSessionService(notADirectory, Logger.getLogger("test"));
        PlayerMock player = server.addPlayer();

        // The failed startup scan fails closed: blocked before any persist is attempted.
        assertEquals(CaptureResult.BLOCKED_UNREADABLE, broken.capture(player));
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
    void oversizedPreservedSnapshotIsBlockedWithoutParsing() throws Exception {
        PlayerMock player = server.addPlayer();
        Path file = tempDir.resolve(player.getUniqueId() + ".yml");
        Files.write(file, new byte[(int) PlayerSessionService.MAX_SNAPSHOT_FILE_BYTES + 1]);

        PlayerSessionService reloaded = new PlayerSessionService(tempDir, Logger.getLogger("test"));

        assertEquals(CaptureResult.BLOCKED_UNREADABLE, reloaded.capture(player));
        assertTrue(Files.exists(file), "an oversized file is retained for manual recovery");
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
