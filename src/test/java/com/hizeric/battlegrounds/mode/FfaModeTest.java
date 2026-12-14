package com.hizeric.battlegrounds.mode;

import com.hizeric.battlegrounds.round.EndReason;
import com.hizeric.battlegrounds.round.RoundState;
import com.hizeric.battlegrounds.round.RoundTestHarness;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FfaModeTest {

    private RoundTestHarness harness;
    private PlayerMock victim;
    private PlayerMock killer;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        harness = new RoundTestHarness(tempDir);
        victim = harness.player;
        killer = harness.server.addPlayer();
        harness.service.join(victim);
        harness.service.join(killer);
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void participantDeathKeepsLevelAndDropsNoExperience() {
        var event = new org.bukkit.event.entity.PlayerDeathEvent(victim, null,
                new java.util.ArrayList<org.bukkit.inventory.ItemStack>(), 7,
                net.kyori.adventure.text.Component.text("died"),
                false);
        new com.hizeric.battlegrounds.round.RoundListener(harness.service, harness.loadouts, harness.gui).onDeath(event);

        // XP policy: round deaths neither drop orbs into the arena nor lose progress;
        // the original XP state is restored from the session snapshot on exit.
        assertTrue(event.getKeepLevel());
        assertTrue(!event.shouldDropExperience());
    }

    @Test
    void validKillAwardsTenCreditsOnce() {
        harness.service.onDeath(victim, killer);
        assertEquals(10, harness.credits.balance(killer.getUniqueId()));
        assertEquals(1, harness.mode.kills(killer.getUniqueId()));
        assertEquals(1, harness.mode.deaths(victim.getUniqueId()));

        harness.service.onDeath(victim, killer); // duplicate event for the same life
        assertEquals(10, harness.credits.balance(killer.getUniqueId()));
        assertEquals(1, harness.mode.deaths(victim.getUniqueId()));
    }

    @Test
    void environmentalAndSelfKillsAwardNothing() {
        harness.service.onDeath(victim, null);
        assertEquals(0, harness.mode.kills(killer.getUniqueId()));

        harness.service.onRespawn(victim);
        harness.service.onDeath(victim, victim);
        assertEquals(0, harness.credits.balance(victim.getUniqueId()));
        assertEquals(2, harness.mode.deaths(victim.getUniqueId()));
    }

    @Test
    void nonParticipantKillerAwardsNothing() {
        PlayerMock outsider = harness.server.addPlayer();
        harness.service.onDeath(victim, outsider);
        assertEquals(0, harness.credits.balance(outsider.getUniqueId()));
        assertEquals(1, harness.mode.deaths(victim.getUniqueId()));
    }

    @Test
    void respawnReappliesAuthoritativeKitOverLiveInventory() {
        victim.getInventory().setItem(0, null);
        victim.getInventory().setItem(5, new ItemStack(Material.DIRT));

        harness.service.onDeath(victim, killer);
        harness.service.onRespawn(victim);

        assertEquals(Material.IRON_SWORD, victim.getInventory().getItem(0).getType());
        assertEquals(null, victim.getInventory().getItem(5));
    }

    @Test
    void joinGrantsKitAfterCapturingOriginalInventory() {
        PlayerMock late = harness.server.addPlayer();
        late.getInventory().setItem(0, new ItemStack(Material.DIAMOND));

        harness.service.join(late);
        assertEquals(Material.IRON_SWORD, late.getInventory().getItem(0).getType());
        assertTrue(harness.sessions.hasSnapshot(late.getUniqueId()));

        harness.service.leave(late);
        assertEquals(Material.DIAMOND, late.getInventory().getItem(0).getType());
    }

    @Test
    void disconnectRestoresOriginalButKeepsRoundCredits() {
        harness.service.onDeath(victim, killer);
        assertEquals(10, harness.credits.balance(killer.getUniqueId()));

        harness.service.onQuit(killer);
        assertEquals(10, harness.credits.balance(killer.getUniqueId()));
    }

    @Test
    void disconnectOnDeathScreenDoesNotBlockNextDeathReward() {
        harness.service.onDeath(victim, killer);
        assertEquals(10, harness.credits.balance(killer.getUniqueId()));

        harness.service.onQuit(victim); // disconnects before respawning
        harness.service.join(victim);   // rejoins the same round

        harness.service.onDeath(victim, killer);
        assertEquals(20, harness.credits.balance(killer.getUniqueId()));
    }

    @Test
    void consumedArrowsAreNotReplenishedOnRespawn() {
        // Victim joined with kit arrows; simulate shooting every arrow away.
        for (int i = 0; i < 36; i++) {
            ItemStack stack = victim.getInventory().getItem(i);
            if (stack != null && stack.getType() == Material.ARROW) {
                victim.getInventory().setItem(i, null);
            }
        }
        assertEquals(0, countArrows(victim));

        harness.service.onDeath(victim, killer);
        harness.service.onRespawn(victim);

        assertEquals(0, countArrows(victim));
        assertEquals(0, harness.loadouts.consumableCount(victim.getUniqueId(), Material.ARROW));
        assertEquals(Material.IRON_SWORD, victim.getInventory().getItem(0).getType());
    }

    private static int countArrows(PlayerMock player) {
        int total = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == Material.ARROW) total += stack.getAmount();
        }
        return total;
    }

    @Test
    void pendingSnapshotIsRecoveredBeforeJoinGrant() {
        PlayerMock late = harness.server.addPlayer();
        late.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        // Simulate a crashed previous session: a valid pending snapshot exists.
        assertTrue(harness.sessions.capture(late) != null);
        harness.sessions.restore(late); // sanity: capture/restore cycle works on this fake
        late.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        harness.sessions.capture(late);
        late.getInventory().setItem(0, new ItemStack(Material.DIRT)); // stale temp state

        assertTrue(harness.service.join(late));

        // Original diamond was recovered, then a fresh snapshot taken, then kit granted.
        assertEquals(Material.IRON_SWORD, late.getInventory().getItem(0).getType());
        harness.service.leave(late);
        assertEquals(Material.DIAMOND, late.getInventory().getItem(0).getType());
    }

    @Test
    void roundEndRestoresOriginalsAndClearsEconomy() {
        victim.getInventory().setItem(0, new ItemStack(Material.EMERALD)); // world pickup, not authoritative
        harness.service.onDeath(victim, killer);
        harness.service.onRespawn(victim);
        assertEquals(Material.IRON_SWORD, victim.getInventory().getItem(0).getType());

        harness.service.endRound(EndReason.ADMIN);

        assertEquals(0, harness.credits.balance(killer.getUniqueId()));
        assertEquals(0, harness.mode.kills(killer.getUniqueId()));
    }

    /** Makes consumption impossible: the durable consumed marker cannot be persisted. */
    private void blockSnapshotConsumption(PlayerMock player) throws Exception {
        Path marker = tempDir.resolve("player-snapshots")
                .resolve(player.getUniqueId() + ".yml.consumed");
        Files.createDirectory(marker);
        Files.writeString(marker.resolve("keep.txt"), "x");
    }

    @Test
    void failedRestoreAtRoundEndQuarantinesThePlayer() throws Exception {
        blockSnapshotConsumption(victim);

        harness.service.endRound(EndReason.ADMIN);

        // Not left playing on an uncertain inventory: disconnected, snapshot still pending.
        assertFalse(victim.isOnline());
        assertTrue(harness.sessions.hasPending(victim.getUniqueId()));
        assertEquals(RoundState.RESTORING, harness.service.round().state());
        // Isolation: the other participant was still cleaned up normally.
        assertTrue(killer.isOnline());
        org.junit.jupiter.api.Assertions.assertNull(killer.getInventory().getItem(0));
    }

    @Test
    void failedRestoreOnLeaveQuarantinesThePlayer() throws Exception {
        blockSnapshotConsumption(killer);

        harness.service.leave(killer);

        assertFalse(killer.isOnline());
        assertTrue(harness.sessions.hasPending(killer.getUniqueId()));
    }

    @Test
    void disableRestoresEveryOnlineCapturedPlayer() {
        PlayerMock late = harness.server.addPlayer();
        late.getInventory().setItem(0, new ItemStack(Material.EMERALD));
        harness.service.join(late);
        assertEquals(Material.IRON_SWORD, late.getInventory().getItem(0).getType());

        harness.mode.onDisable();

        assertEquals(Material.EMERALD, late.getInventory().getItem(0).getType());
        assertFalse(harness.sessions.hasSnapshot(late.getUniqueId()));
    }

    @Test
    void corruptSnapshotQuarantinesThePlayerOnJoin() throws Exception {
        Path dir = tempDir.resolve("corrupt-sessions");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(victim.getUniqueId() + ".yml"), "storage: corrupt\n");
        var corruptSessions = new com.hizeric.battlegrounds.player.PlayerSessionService(
                dir, java.util.logging.Logger.getLogger("test"));
        var mode = new FfaMode(harness.credits, harness.loadouts, harness.kits, harness.market,
                corruptSessions, harness.settings::get, java.util.logging.Logger.getLogger("test"));

        mode.onServerJoin(victim);

        assertFalse(victim.isOnline());
    }
}
