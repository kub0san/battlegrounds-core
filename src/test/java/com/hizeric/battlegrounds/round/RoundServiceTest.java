package com.hizeric.battlegrounds.round;

import com.hizeric.battlegrounds.arena.ArenaReadiness;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.mode.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoundServiceTest {

    private RoundTestHarness harness;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        harness = new RoundTestHarness(tempDir);
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void joinIsRefusedWhenSnapshotDoesNotMatchTheRegion() {
        harness.store.setRegion("default", harness.world,
                new BlockPosition(0, 60, 0), new BlockPosition(16, 70, 16));

        assertFalse(harness.service.join(harness.player));
        assertEquals(RoundState.IDLE, harness.service.round().state());
    }

    @Test
    void joinStartsRoundAndTeleportsToDeploySpawn() {
        assertTrue(harness.service.join(harness.player));

        assertEquals(RoundState.RUNNING, harness.service.round().state());
        assertEquals(8.0, harness.player.getLocation().getX());
        assertEquals("arena", harness.player.getWorld().getName());
    }

    @Test
    void joinRollsBackWhenTeleportIsCancelled() {
        harness.server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onTeleport(PlayerTeleportEvent event) {
                event.setCancelled(true);
            }
        }, harness.plugin);

        assertFalse(harness.service.join(harness.player));
        assertFalse(harness.service.round().isParticipant(harness.player.getUniqueId()));
        assertEquals(RoundState.IDLE, harness.service.round().state());
    }

    @Test
    void joinRefusedWhenPlayerIsDead() {
        harness.player.setHealth(0);
        assertFalse(harness.service.join(harness.player));
    }

    @Test
    void endRoundEvacuatesANonParticipantInsideTheArena() {
        PlayerMock bystander = harness.server.addPlayer();
        bystander.teleport(new Location(harness.world, 3, 65, 3));
        harness.service.join(harness.player);

        harness.service.endRound(EndReason.ADMIN);

        assertEquals("hub", bystander.getWorld().getName());
        assertEquals(1, harness.restore.beginCount());
    }

    @Test
    void duplicateEndTriggersASingleRestore() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);
        harness.service.endRound(EndReason.TIME);
        assertEquals(1, harness.restore.beginCount());
    }

    @Test
    void failedRestoreLocksAndRetryRunsAgain() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);

        harness.restore.finish(true);
        harness.service.tickRestore();
        assertEquals(RoundState.LOCKED, harness.service.round().state());

        assertTrue(harness.service.retryRestore());
        assertEquals(RoundState.RESTORING, harness.service.round().state());
        assertEquals(2, harness.restore.beginCount());
    }

    @Test
    void startupWithNoMapStaysIdle() {
        RoundService empty = harness.emptyArenaService(tempDir);
        empty.enable();

        assertEquals(RoundState.IDLE, empty.round().state());
        assertFalse(empty.join(harness.player));
    }

    @Test
    void startupWithConfiguredMapButMissingSnapshotLocks() throws IOException {
        Files.deleteIfExists(harness.snapshots.snapshotPath("default"));

        harness.service.enable();

        assertEquals(RoundState.LOCKED, harness.service.round().state());
    }

    @Test
    void successfulRestoreReturnsToIdleAndSweepsEntities() {
        Zombie zombie = harness.world.spawn(new Location(harness.world, 3, 65, 3), Zombie.class);
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);

        harness.restore.finish(false);
        harness.service.tickRestore();

        assertEquals(RoundState.IDLE, harness.service.round().state());
        assertFalse(zombie.isValid());
    }

    @Test
    void leavingTheLastParticipantPausesButDoesNotEndTheRound() {
        harness.service.join(harness.player);
        harness.service.leave(harness.player);

        harness.service.tickClock();

        assertEquals(RoundState.RUNNING, harness.service.round().state());
        assertFalse(harness.service.round().clock().isCounting());
    }

    @Test
    void quittingTheLastParticipantDoesNotEndTheRound() {
        harness.service.join(harness.player);
        harness.service.onQuit(harness.player);

        harness.service.tickClock();

        assertEquals(RoundState.RUNNING, harness.service.round().state());
    }

    @Test
    void reloadReReadsConfig() throws IOException {
        Files.writeString(harness.plugin.getDataFolder().toPath().resolve("config.yml"),
                "round:\n  duration-seconds: 300\n");

        harness.service.reload();

        assertEquals(300, harness.settings.get().roundDurationSeconds());
    }

    @Test
    void protectionOverridesAreClearedAfterRestore() {
        org.bukkit.block.Block block = harness.world.getBlockAt(2, 61, 2);
        block.setType(org.bukkit.Material.AIR);
        harness.server.getPluginManager().callEvent(new org.bukkit.event.block.BlockPlaceEvent(
                block, block.getState(), block.getRelative(org.bukkit.block.BlockFace.DOWN),
                new org.bukkit.inventory.ItemStack(org.bukkit.Material.STONE), harness.player, true));
        org.bukkit.event.block.BlockBreakEvent before =
                new org.bukkit.event.block.BlockBreakEvent(block, harness.player);
        harness.server.getPluginManager().callEvent(before);
        assertFalse(before.isCancelled());

        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);
        harness.service.tickRestore();

        org.bukkit.event.block.BlockBreakEvent after =
                new org.bukkit.event.block.BlockBreakEvent(block, harness.player);
        harness.server.getPluginManager().callEvent(after);
        assertTrue(after.isCancelled());
    }

    @Test
    void evacuationFailureLocksWithoutStartingARestore() {
        harness.player.teleport(new Location(harness.world, 5, 65, 5));
        harness.server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onTeleport(PlayerTeleportEvent event) {
                event.setCancelled(true);
            }
        }, harness.plugin);
        harness.service.startRound();

        harness.service.endRound(EndReason.ADMIN);

        assertEquals(RoundState.LOCKED, harness.service.round().state());
        assertEquals(0, harness.restore.beginCount());
    }

    @Test
    void startupWithReadyArenaRestoresBeforeOpening() {
        harness.service.enable();

        assertEquals(RoundState.RESTORING, harness.service.round().state());
        assertEquals(1, harness.restore.beginCount());

        harness.restore.finish(false);
        harness.service.tickRestore();
        assertEquals(RoundState.IDLE, harness.service.round().state());
    }

    @Test
    void clockDrivenEndTriggersRestore() {
        harness.service.join(harness.player);
        harness.service.setRemaining(1);

        harness.service.tickClock();

        assertEquals(RoundState.RESTORING, harness.service.round().state());
        assertEquals(1, harness.restore.beginCount());
    }

    @Test
    void beginFailureLocksInsteadOfWedging() {
        harness.service.join(harness.player);
        harness.restore.throwOnBegin = true;

        harness.service.endRound(EndReason.ADMIN);

        assertEquals(RoundState.LOCKED, harness.service.round().state());
    }

    @Test
    void restoreStepFailureLocksInsteadOfWedging() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);
        harness.restore.throwOnStep = true;

        harness.service.tickRestore();

        assertEquals(RoundState.LOCKED, harness.service.round().state());
        assertFalse(harness.restore.isRestoring());
        assertTrue(harness.service.retryRestore());
        assertEquals(RoundState.RESTORING, harness.service.round().state());
        assertEquals(2, harness.restore.beginCount());
    }

    @Test
    void cleanupFailureAfterBlocksLocksInsteadOfOpening() {
        class ArmingStatus extends ArenaStatus {
            boolean armed;

            ArmingStatus() {
                super(harness.store, harness.snapshots);
            }

            @Override
            public ArenaReadiness refresh() {
                if (armed) throw new IllegalStateException("cleanup boom");
                return super.refresh();
            }
        }
        ArmingStatus status = new ArmingStatus();
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, status, harness.restore, harness.protection,
                new com.hizeric.battlegrounds.mode.RespawnMode(), new RestoreProgress());
        assertTrue(service.join(harness.player));
        service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);
        status.armed = true;

        service.tickRestore();

        assertEquals(RoundState.LOCKED, service.round().state());
    }

    @Test
    void lateJoinerInsideTheFrozenArenaIsEvacuated() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN); // RESTORING, protection frozen
        PlayerMock late = harness.server.addPlayer(); // spawns inside the 0..15 footprint

        harness.server.getPluginManager().callEvent(new PlayerJoinEvent(late, Component.text("joined")));

        assertEquals("hub", late.getWorld().getName());
    }

    @Test
    void lateJoinerInsideALockedArenaIsEvacuated() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);
        harness.restore.finish(true);
        harness.service.tickRestore(); // LOCKED, protection stays frozen
        assertEquals(RoundState.LOCKED, harness.service.round().state());
        PlayerMock late = harness.server.addPlayer();

        harness.server.getPluginManager().callEvent(new PlayerJoinEvent(late, Component.text("joined")));

        assertEquals("hub", late.getWorld().getName());
    }

    @Test
    void restoreThatLeavesTheArenaNotReadyLocksInsteadOfOpening() {
        class ArmingStatus extends ArenaStatus {
            boolean armed;

            ArmingStatus() {
                super(harness.store, harness.snapshots);
            }

            @Override
            public ArenaReadiness refresh() {
                if (armed) return ArenaReadiness.INVALID;
                return super.refresh();
            }
        }
        ArmingStatus status = new ArmingStatus();
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, status, harness.restore, harness.protection,
                new com.hizeric.battlegrounds.mode.RespawnMode(), new RestoreProgress());
        assertTrue(service.join(harness.player));
        service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);
        status.armed = true;

        service.tickRestore();

        assertEquals(RoundState.LOCKED, service.round().state());
        assertTrue(harness.protection.isRestoreInProgress());
    }

    @Test
    void throwingModeCallbackDoesNotWedgeTheRestore() {
        GameMode throwing = new GameMode() {
            @Override
            public String id() {
                return "throwing";
            }

            @Override
            public void onRoundEnd(RoundResult result) {
                throw new IllegalStateException("mode boom");
            }
        };
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, harness.status, harness.restore, harness.protection, throwing,
                new RestoreProgress());
        service.join(harness.player);

        service.endRound(EndReason.ADMIN);

        assertEquals(RoundState.RESTORING, service.round().state());
        assertEquals(1, harness.restore.beginCount());
    }
}
