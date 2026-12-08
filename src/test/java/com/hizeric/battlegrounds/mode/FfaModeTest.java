package com.hizeric.battlegrounds.mode;

import com.hizeric.battlegrounds.round.EndReason;
import com.hizeric.battlegrounds.round.RoundTestHarness;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void roundEndRestoresOriginalsAndClearsEconomy() {
        victim.getInventory().setItem(0, new ItemStack(Material.EMERALD)); // world pickup, not authoritative
        harness.service.onDeath(victim, killer);
        harness.service.onRespawn(victim);
        assertEquals(Material.IRON_SWORD, victim.getInventory().getItem(0).getType());

        harness.service.endRound(EndReason.ADMIN);

        assertEquals(0, harness.credits.balance(killer.getUniqueId()));
        assertEquals(0, harness.mode.kills(killer.getUniqueId()));
    }
}
