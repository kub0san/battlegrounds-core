package com.hizeric.battlegrounds.round;

import com.hizeric.battlegrounds.arena.ArenaIntegrity;
import com.hizeric.battlegrounds.arena.ArenaReadiness;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.kit.KitDefinition;
import com.hizeric.battlegrounds.mode.EliminationContext;
import com.hizeric.battlegrounds.mode.EliminationDecision;
import com.hizeric.battlegrounds.mode.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.inventory.ItemStack;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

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
        harness.player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        harness.server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onTeleport(PlayerTeleportEvent event) {
                event.setCancelled(true);
            }
        }, harness.plugin);

        assertFalse(harness.service.join(harness.player));
        assertFalse(harness.service.round().isParticipant(harness.player.getUniqueId()));
        assertEquals(RoundState.IDLE, harness.service.round().state());
        // The capture made in canJoin was discarded, not left to overwrite newer inventory later.
        assertFalse(harness.sessions.hasPending(harness.player.getUniqueId()));
        assertEquals(Material.DIAMOND, harness.player.getInventory().getItem(0).getType());
        assertEquals(3, harness.player.getInventory().getItem(0).getAmount());
    }

    @Test
    void failedEvacuationDuringJoinLeavesNoPendingSnapshot() {
        // A dead non-participant inside the footprint makes evacuateNonParticipants refuse.
        PlayerMock bystander = harness.server.addPlayer();
        bystander.teleport(new Location(harness.world, 3, 65, 3));
        bystander.setHealth(0);
        harness.player.getInventory().setItem(0, new ItemStack(Material.DIAMOND));

        assertFalse(harness.service.join(harness.player));

        assertFalse(harness.service.round().isParticipant(harness.player.getUniqueId()));
        assertEquals(RoundState.IDLE, harness.service.round().state());
        assertFalse(harness.sessions.hasPending(harness.player.getUniqueId()));
        assertEquals(Material.DIAMOND, harness.player.getInventory().getItem(0).getType());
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
    void cancelledRestoreLocksInsteadOfReopening() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);
        assertEquals(RoundState.RESTORING, harness.service.round().state());

        harness.restore.cancel();
        harness.service.tickRestore();

        assertEquals(RoundState.LOCKED, harness.service.round().state());
    }

    @Test
    void idleRestoreDoesNotReopen() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);
        assertEquals(RoundState.RESTORING, harness.service.round().state());

        harness.restore.goIdle();
        harness.service.tickRestore();

        assertEquals(RoundState.LOCKED, harness.service.round().state());
    }

    @Test
    void hungRestoreIsLockedByWatchdogAfterBound() {
        harness.service.join(harness.player);
        harness.service.endRound(EndReason.ADMIN);
        harness.restore.hang = true;

        for (int i = 0; i < RoundService.RESTORE_NO_PROGRESS_TIMEOUT_TICKS + 1
                && harness.service.round().state() == RoundState.RESTORING; i++) {
            harness.service.tickRestore();
        }

        assertEquals(RoundState.LOCKED, harness.service.round().state());
        assertFalse(harness.restore.isRestoring());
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
    void reloadAppliesArenaEngineConfig() throws IOException {
        var regen = com.hizeric.battlegrounds.arena.ArenaRegeneration.start(
                harness.plugin, tempDir.resolve("regen").toFile(),
                com.hizeric.battlegrounds.arena.ArenaConfig.defaults(), java.util.List.of());
        try {
            RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                    harness.snapshots, harness.status, harness.restore, harness.protection, harness.mode,
                    new RestoreProgress(), () -> {
                        java.util.List<String> warnings = new java.util.ArrayList<>();
                        regen.replaceConfig(com.hizeric.battlegrounds.arena.ArenaConfigLoader.load(
                                harness.settings.get(),
                                harness.plugin.getConfig().getConfigurationSection("arena"), warnings));
                    });
            Files.writeString(harness.plugin.getDataFolder().toPath().resolve("config.yml"),
                    "arena:\n  restore:\n    max-rounds: 9\n    blocks-per-tick: 8192\n");

            assertTrue(service.reload());

            // The supplier-backed live config (engine + protection) reflects the new values.
            assertEquals(9, regen.config().maxRounds());
            assertEquals(8192, regen.config().blocksPerTick());
            assertEquals(8192, harness.settings.get().restoreBlocksPerTick());
        } finally {
            regen.shutdown();
        }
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
    void evacuationFailureRefusesToStartTheRound() {
        harness.player.teleport(new Location(harness.world, 5, 65, 5));
        harness.server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onTeleport(PlayerTeleportEvent event) {
                event.setCancelled(true);
            }
        }, harness.plugin);

        assertFalse(harness.service.startRound());

        assertEquals(RoundState.IDLE, harness.service.round().state());
        assertEquals(0, harness.restore.beginCount());
    }

    @Test
    void startRoundEvacuatesNonParticipantsAlreadyInside() {
        PlayerMock bystander = harness.server.addPlayer();
        bystander.teleport(new Location(harness.world, 3, 65, 3));

        assertTrue(harness.service.startRound());

        assertEquals("hub", bystander.getWorld().getName());
    }

    @Test
    void joinStartedRoundEvacuatesNonParticipantsAlreadyInside() {
        PlayerMock bystander = harness.server.addPlayer();
        bystander.teleport(new Location(harness.world, 3, 65, 3));

        assertTrue(harness.service.join(harness.player));

        assertEquals("hub", bystander.getWorld().getName());
        assertTrue(harness.service.round().isParticipant(harness.player.getUniqueId()));
    }

    @Test
    void deadNonParticipantInsideRefusesRoundStart() {
        PlayerMock bystander = harness.server.addPlayer();
        bystander.teleport(new Location(harness.world, 3, 65, 3));
        bystander.setHealth(0);

        assertFalse(harness.service.startRound());
        assertEquals(RoundState.IDLE, harness.service.round().state());
    }

    @Test
    void nonParticipantRespawningInsideIsEvacuated() {
        assertTrue(harness.service.join(harness.player));
        PlayerMock bystander = harness.server.addPlayer();
        bystander.setOp(true); // admin-exempt teleport into the footprint
        bystander.teleport(new Location(harness.world, 3, 65, 3));
        bystander.setOp(false);

        harness.service.onPostRespawn(bystander);

        assertEquals("hub", bystander.getWorld().getName());
    }

    @Test
    void leaveEvacuatesEvenWhenTheHubIsMisconfiguredInside() {
        harness.settings.set(harness.settings.get()
                .withHub(new Location(harness.world, 5, 65, 5)));
        assertTrue(harness.service.join(harness.player));

        harness.service.leave(harness.player);

        org.junit.jupiter.api.Assertions.assertFalse(
                harness.service.activeRegion().containsHorizontal(harness.player.getLocation()));
    }

    @Test
    void redirectedDeployTeleportIsRefused() {
        harness.player.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 2));
        harness.server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onTeleport(PlayerTeleportEvent event) {
                if (event.getTo() != null && "arena".equals(event.getTo().getWorld().getName())) {
                    event.setTo(new Location(harness.hubWorld, 0, 64, 0));
                }
            }
        }, harness.plugin);

        assertFalse(harness.service.join(harness.player));
        assertFalse(harness.service.round().isParticipant(harness.player.getUniqueId()));
        assertFalse(harness.sessions.hasPending(harness.player.getUniqueId()));
        assertEquals(Material.DIAMOND, harness.player.getInventory().getItem(0).getType());
        assertEquals(2, harness.player.getInventory().getItem(0).getAmount());
    }

    @Test
    void adminInsideTheArenaIsNotEvacuatedOnStart() {
        PlayerMock admin = harness.server.addPlayer();
        admin.setOp(true);
        admin.teleport(new Location(harness.world, 3, 65, 3));

        assertTrue(harness.service.startRound());

        assertEquals("arena", admin.getWorld().getName());
    }

    // -- Boundary confinement while RUNNING (issue 03): every cause, admins included,
    //    is confined as a participant; non-participant admins may still enter to moderate.

    private Location insideArena() {
        return new Location(harness.world, 8, 65, 8);
    }

    private Location outsideArena() {
        return new Location(harness.hubWorld, 0, 64, 0);
    }

    private PlayerTeleportEvent callTeleport(PlayerMock player, Location to, TeleportCause cause) {
        var event = new PlayerTeleportEvent(player, player.getLocation(), to, cause);
        harness.server.getPluginManager().callEvent(event);
        return event;
    }

    @Test
    void participantPluginTeleportOutCancelled() {
        assertTrue(harness.service.join(harness.player));
        Location atSpawn = harness.player.getLocation().clone();

        assertTrue(callTeleport(harness.player, outsideArena(), TeleportCause.PLUGIN).isCancelled());
        assertEquals(atSpawn, harness.player.getLocation());
        assertTrue(harness.service.round().isParticipant(harness.player.getUniqueId()));

        // End-to-end: a real teleport attempt is refused and the player stays put.
        assertFalse(harness.player.teleport(outsideArena(), TeleportCause.PLUGIN));
        assertTrue(harness.service.activeRegion().containsHorizontal(harness.player.getLocation()));
        assertTrue(harness.service.round().isParticipant(harness.player.getUniqueId()));
    }

    @Test
    void adminParticipantTeleportOutCancelled() {
        harness.player.setOp(true);
        assertTrue(harness.player.hasPermission("battlegrounds.admin"));
        assertTrue(harness.service.join(harness.player));

        assertTrue(callTeleport(harness.player, outsideArena(), TeleportCause.PLUGIN).isCancelled());
        assertTrue(harness.service.activeRegion().containsHorizontal(harness.player.getLocation()));
        assertTrue(harness.service.round().isParticipant(harness.player.getUniqueId()));
    }

    @Test
    void adminNonParticipantTeleportInAllowed() {
        PlayerMock admin = harness.server.addPlayer();
        admin.teleport(outsideArena());
        admin.setOp(true);
        assertTrue(admin.hasPermission("battlegrounds.admin"));
        assertTrue(harness.service.join(harness.player));

        assertFalse(callTeleport(admin, insideArena(), TeleportCause.PLUGIN).isCancelled());
    }

    @Test
    void participantTeleportWithinArenaAllowed() {
        assertTrue(harness.service.join(harness.player));

        assertFalse(callTeleport(harness.player,
                new Location(harness.world, 3, 65, 3), TeleportCause.PLUGIN).isCancelled());
    }

    @Test
    void participantPearlTeleportOutCancelled() {
        assertTrue(harness.service.join(harness.player));

        assertTrue(callTeleport(harness.player, outsideArena(),
                TeleportCause.ENDER_PEARL).isCancelled());
        assertTrue(harness.service.round().isParticipant(harness.player.getUniqueId()));
    }

    @Test
    void nonParticipantTeleportInCancelledWhileRunning() {
        PlayerMock outsider = harness.server.addPlayer();
        outsider.teleport(outsideArena());
        assertTrue(harness.service.join(harness.player));

        assertTrue(callTeleport(outsider, insideArena(), TeleportCause.PLUGIN).isCancelled());
    }

    @Test
    void teleportOutUnaffectedWhenNotRunning() {
        harness.player.teleport(insideArena());
        assertEquals(RoundState.IDLE, harness.service.round().state());

        assertFalse(callTeleport(harness.player, outsideArena(), TeleportCause.PLUGIN).isCancelled());
    }

    @Test
    void moveCrossingCancelled() {
        assertTrue(harness.service.join(harness.player));
        var event = new PlayerMoveEvent(harness.player, harness.player.getLocation(),
                new Location(harness.world, 20, 65, 8));
        harness.server.getPluginManager().callEvent(event);

        assertTrue(event.isCancelled());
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
                harness.mode, new RestoreProgress());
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
                harness.mode, new RestoreProgress());
        assertTrue(service.join(harness.player));
        service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);
        status.armed = true;

        service.tickRestore();

        assertEquals(RoundState.LOCKED, service.round().state());
        assertTrue(harness.protection.isRestoreInProgress());
    }

    @Test
    void verifiedRestoreMarksIntegrityClean() {
        ArenaIntegrity integrity = new ArenaIntegrity(
                tempDir.resolve("integrity"), java.util.logging.Logger.getLogger("test"));
        ArenaStatus status = new ArenaStatus(harness.store, harness.snapshots, integrity);
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, status, harness.restore, harness.protection,
                harness.mode, new RestoreProgress());
        assertTrue(service.join(harness.player));
        integrity.markDirty("default");
        service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);

        service.tickRestore();

        assertEquals(RoundState.IDLE, service.round().state());
        assertFalse(integrity.needsRestore("default"));
    }

    @Test
    void postRestoreReadinessFailureLeavesIntegrityNonClean() {
        ArenaIntegrity integrity = new ArenaIntegrity(
                tempDir.resolve("integrity"), java.util.logging.Logger.getLogger("test"));
        integrity.markClean("default");
        class ArmingStatus extends ArenaStatus {
            boolean armed;

            ArmingStatus() {
                super(harness.store, harness.snapshots, integrity);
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
                harness.mode, new RestoreProgress());
        assertTrue(service.join(harness.player));
        service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);
        status.armed = true;

        service.tickRestore();

        assertEquals(RoundState.LOCKED, service.round().state());
        assertTrue(integrity.needsRestore("default"));
    }

    @Test
    void respawnTargetIsHonoredDuringTheRound() {
        harness.service.join(harness.player);
        assertTrue(harness.service.onDeath(harness.player, null));

        Location target = harness.service.respawnLocation(harness.player);

        org.junit.jupiter.api.Assertions.assertNotNull(target);
        assertEquals("arena", target.getWorld().getName());
    }

    @Test
    void staleRespawnTargetIsReplacedByTheHub() {
        harness.service.join(harness.player);
        harness.service.onDeath(harness.player, null);
        harness.service.endRound(EndReason.ADMIN);

        Location target = harness.service.respawnLocation(harness.player);

        org.junit.jupiter.api.Assertions.assertNotNull(target);
        assertEquals("hub", target.getWorld().getName());
        // Consumed exactly once.
        org.junit.jupiter.api.Assertions.assertNull(harness.service.respawnLocation(harness.player));
    }

    @Test
    void failedLoadoutCompositionDoesNotAdmitThePlayer() {
        PluginSettings defaults = PluginSettings.defaults();
        ItemStack[] fullStorage = new ItemStack[36];
        for (int i = 0; i < fullStorage.length; i++) fullStorage[i] = new ItemStack(Material.STONE, 64);
        // 36 full stacks of a consumable plus an extra consumable cannot fit: composition fails.
        KitDefinition overflowingKit = new KitDefinition(fullStorage, new ItemStack[4],
                new ItemStack(Material.ARROW, 16));
        harness.settings.set(new PluginSettings(defaults.roundDurationSeconds(),
                defaults.roundWarningSeconds(), defaults.pauseWhenEmpty(),
                defaults.protectionEnabled(), defaults.restoreMsPerTick(),
                defaults.restoreBlocksPerTick(), defaults.restoreChunksPerTick(),
                new Location(harness.hubWorld, 0, 64, 0), defaults.startingCredits(),
                defaults.creditsPerKill(), overflowingKit, defaults.marketOffers(),
                defaults.marketEnabled(), java.util.Set.of(Material.STONE, Material.ARROW)));

        assertFalse(harness.service.join(harness.player));

        assertFalse(harness.service.round().isParticipant(harness.player.getUniqueId()));
        // The round started only for the failed join, so it is ended and reconciled.
        assertEquals(RoundState.RESTORING, harness.service.round().state());
        harness.restore.finish(false);
        harness.service.tickRestore();
        assertEquals(RoundState.IDLE, harness.service.round().state());
    }

    @Test
    void participantCannotDropDurableRoundEquipmentButMayDropConsumables() {
        harness.service.join(harness.player);
        ItemStack sword = harness.player.getInventory().getItem(0);
        org.bukkit.entity.Item swordDrop = harness.world.dropItem(
                new Location(harness.world, 5, 65, 5), sword);
        PlayerDropItemEvent durable = new PlayerDropItemEvent(harness.player, swordDrop);

        harness.server.getPluginManager().callEvent(durable);
        assertTrue(durable.isCancelled());

        org.bukkit.entity.Item foodDrop = harness.world.dropItem(
                new Location(harness.world, 5, 65, 5), new ItemStack(Material.COOKED_BEEF, 1));
        PlayerDropItemEvent consumable = new PlayerDropItemEvent(harness.player, foodDrop);

        harness.server.getPluginManager().callEvent(consumable);
        assertFalse(consumable.isCancelled());
    }

    @Test
    void participantCannotPickUpConsumablesOrArrows() {
        harness.service.join(harness.player);
        org.bukkit.entity.Item beef = harness.world.dropItem(new Location(harness.world, 5, 65, 5),
                new ItemStack(Material.COOKED_BEEF, 1));
        var pickup = new org.bukkit.event.entity.EntityPickupItemEvent(harness.player, beef, 1);
        harness.server.getPluginManager().callEvent(pickup);
        assertTrue(pickup.isCancelled());

        org.bukkit.entity.Arrow arrow = harness.world.spawn(new Location(harness.world, 5, 65, 5),
                org.bukkit.entity.Arrow.class);
        org.bukkit.entity.Item arrowItem = harness.world.dropItem(new Location(harness.world, 5, 65, 5),
                new ItemStack(Material.ARROW, 1));
        var arrowPickup = new org.bukkit.event.player.PlayerPickupArrowEvent(
                harness.player, arrowItem, arrow);
        harness.server.getPluginManager().callEvent(arrowPickup);
        assertTrue(arrowPickup.isCancelled());
    }

    @Test
    void participantCannotManipulateArenaFurniture() {
        harness.service.join(harness.player);
        var frame = harness.world.spawn(new Location(harness.world, 4, 62, 4),
                org.bukkit.entity.ItemFrame.class);
        var interact = new org.bukkit.event.player.PlayerInteractEntityEvent(harness.player, frame);
        harness.server.getPluginManager().callEvent(interact);
        assertTrue(harness.service.activeRegion().contains(frame.getLocation()),
                () -> "frame location: " + frame.getLocation());
        assertTrue(interact.isCancelled());

        var stand = harness.world.spawn(new Location(harness.world, 4, 62, 4),
                org.bukkit.entity.ArmorStand.class);
        var damage = new org.bukkit.event.entity.EntityDamageByEntityEvent(harness.player, stand,
                org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK, 1.0);
        harness.server.getPluginManager().callEvent(damage);
        assertTrue(damage.isCancelled());
    }

    @Test
    void participantCannotUseFlowerPotInArena() {
        harness.service.join(harness.player);
        org.bukkit.block.Block pot = harness.world.getBlockAt(4, 62, 4);
        pot.setType(Material.FLOWER_POT);
        var event = new org.bukkit.event.player.PlayerInteractEvent(harness.player,
                org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK,
                new ItemStack(Material.DIAMOND), pot, org.bukkit.block.BlockFace.UP);
        harness.server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void nonParticipantArrowCannotDamageParticipant() {
        harness.service.join(harness.player);
        PlayerMock outsider = harness.server.addPlayer();
        org.bukkit.entity.Arrow arrow = harness.world.spawn(new Location(harness.world, 5, 65, 5),
                org.bukkit.entity.Arrow.class);
        arrow.setShooter(outsider);
        org.junit.jupiter.api.Assertions.assertSame(outsider, arrow.getShooter());

        var event = new org.bukkit.event.entity.EntityDamageByEntityEvent(arrow, harness.player,
                org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE, 1.0);
        harness.server.getPluginManager().callEvent(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void participantCannotDamageOutsiderButParticipantsCanFight() {
        harness.service.join(harness.player);
        PlayerMock second = harness.server.addPlayer();
        assertTrue(harness.service.join(second));
        PlayerMock outsider = harness.server.addPlayer();

        var cross = new org.bukkit.event.entity.EntityDamageByEntityEvent(harness.player, outsider,
                org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK, 1.0);
        harness.server.getPluginManager().callEvent(cross);
        assertTrue(cross.isCancelled());

        var friendly = new org.bukkit.event.entity.EntityDamageByEntityEvent(harness.player, second,
                org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK, 1.0);
        harness.server.getPluginManager().callEvent(friendly);
        assertFalse(friendly.isCancelled());
    }

    @Test
    void participantCannotOpenAContainerInsideTheArena() {
        harness.service.join(harness.player);
        // MockBukkit's chest inventory does not report its block location; a real container
        // inventory does, and that location is what the policy checks.
        org.bukkit.inventory.InventoryHolder holder = () -> null;
        org.bukkit.inventory.Inventory container =
                new org.mockbukkit.mockbukkit.inventory.InventoryMock(holder, 27,
                        org.bukkit.event.inventory.InventoryType.CHEST) {
                    @Override
                    public org.bukkit.Location getLocation() {
                        return new Location(harness.world, 4, 62, 4);
                    }
                };
        var view = new org.mockbukkit.mockbukkit.inventory.SimpleInventoryViewMock(
                harness.player, container, harness.player.getInventory(),
                org.bukkit.event.inventory.InventoryType.CHEST);
        org.bukkit.event.inventory.InventoryOpenEvent event =
                new org.bukkit.event.inventory.InventoryOpenEvent(view);

        harness.server.getPluginManager().callEvent(event);

        assertTrue(event.isCancelled());
    }

    private org.bukkit.event.inventory.InventoryOpenEvent openEvent(
            org.bukkit.inventory.Inventory inventory) {
        var view = new org.mockbukkit.mockbukkit.inventory.SimpleInventoryViewMock(
                harness.player, inventory, harness.player.getInventory(), inventory.getType());
        return new org.bukkit.event.inventory.InventoryOpenEvent(view);
    }

    private org.bukkit.inventory.Inventory locatedInventory(
            org.bukkit.event.inventory.InventoryType type, Location location) {
        org.bukkit.inventory.InventoryHolder holder = () -> null;
        return new org.mockbukkit.mockbukkit.inventory.InventoryMock(holder, 27, type) {
            @Override
            public org.bukkit.Location getLocation() {
                return location;
            }
        };
    }

    @Test
    void participantCannotOpenEnderChest() {
        harness.service.join(harness.player);
        // A real Ender Chest inventory reports the player as its holder; type-based denial
        // must still catch it.
        org.bukkit.inventory.Inventory enderChest =
                new org.mockbukkit.mockbukkit.inventory.InventoryMock(harness.player, 27,
                        org.bukkit.event.inventory.InventoryType.ENDER_CHEST);
        org.bukkit.event.inventory.InventoryOpenEvent event = openEvent(enderChest);

        harness.server.getPluginManager().callEvent(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void participantCannotOpenAContainerOutsideTheRegion() {
        harness.service.join(harness.player);
        org.bukkit.event.inventory.InventoryOpenEvent event = openEvent(locatedInventory(
                org.bukkit.event.inventory.InventoryType.CHEST,
                new Location(harness.world, 100, 62, 100)));

        harness.server.getPluginManager().callEvent(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void participantCanOpenOwnInventoryAndCraftingGrid() {
        harness.service.join(harness.player);

        org.bukkit.event.inventory.InventoryOpenEvent own = openEvent(harness.player.getInventory());
        harness.server.getPluginManager().callEvent(own);
        assertFalse(own.isCancelled());

        org.bukkit.event.inventory.InventoryOpenEvent crafting = openEvent(locatedInventory(
                org.bukkit.event.inventory.InventoryType.CRAFTING, null));
        harness.server.getPluginManager().callEvent(crafting);
        assertFalse(crafting.isCancelled());
    }

    @Test
    void pluginMenuOpenIsExemptForParticipants() {
        harness.service.join(harness.player);
        harness.gui.register(harness.player);

        org.bukkit.event.inventory.InventoryOpenEvent event = openEvent(locatedInventory(
                org.bukkit.event.inventory.InventoryType.CHEST, null));
        harness.server.getPluginManager().callEvent(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void throwingRoundStartCallbackAbortsStartAndJoin() {
        GameMode throwingStart = new GameMode() {
            @Override
            public String id() {
                return "throwing-start";
            }

            @Override
            public void onRoundStart(Round round) {
                throw new IllegalStateException("mode boom");
            }
        };
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, harness.status, harness.restore, harness.protection,
                throwingStart, new RestoreProgress());

        // Admin start: rolled back to IDLE, no restore begun.
        assertFalse(service.startRound());
        assertEquals(RoundState.IDLE, service.round().state());
        assertEquals(0, harness.restore.beginCount());

        // First join: rolled back out of the roster; the aborted round is ended and reconciled.
        assertFalse(service.join(harness.player));
        assertFalse(service.round().isParticipant(harness.player.getUniqueId()));
        assertEquals(RoundState.RESTORING, service.round().state());
        assertEquals(1, harness.restore.beginCount());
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

    // -- Wave 4: integrity gate, lifecycle failures, elimination drops, exit teleports.

    @Test
    void dirtyArenaBlocksJoinAndStart() {
        ArenaIntegrity integrity = new ArenaIntegrity(
                tempDir.resolve("integrity"), java.util.logging.Logger.getLogger("test"));
        integrity.markDirty("default");
        ArenaStatus dirty = new ArenaStatus(harness.store, harness.snapshots, integrity);
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, dirty, harness.restore, harness.protection, harness.mode,
                new RestoreProgress());

        assertFalse(service.join(harness.player));
        assertEquals(RoundState.IDLE, service.round().state());
        assertFalse(service.startRound());
        assertEquals(RoundState.IDLE, service.round().state());
    }

    @Test
    void throwingModeOnClockTickEndsTheRoundOnceInsteadOfWedging() {
        GameMode throwing = new GameMode() {
            @Override
            public String id() {
                return "throwing-clock";
            }

            @Override
            public boolean isRoundComplete(Round round) {
                throw new IllegalStateException("clock boom");
            }
        };
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, harness.status, harness.restore, harness.protection, throwing,
                new RestoreProgress());
        assertTrue(service.join(harness.player));

        CountingHandler logs = new CountingHandler();
        harness.plugin.getLogger().addHandler(logs);
        try {
            service.tickClock();
            service.tickClock();
        } finally {
            harness.plugin.getLogger().removeHandler(logs);
        }

        assertEquals(RoundState.RESTORING, service.round().state());
        assertEquals(1, harness.restore.beginCount());
        assertEquals(1, logs.count("clock tick failed"), "the failure is reported once, not per tick");
    }

    @Test
    void throwingRoundEndCallbackLocksInsteadOfReopening() {
        RoundService service = serviceWithThrowingRoundEnd();

        assertTrue(service.join(harness.player));
        service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);
        service.tickRestore();

        assertEquals(RoundState.LOCKED, service.round().state());
    }

    @Test
    void retryAfterRoundEndFailureReopensWhenTheRestoreSucceeds() {
        RoundService service = serviceWithThrowingRoundEnd();
        assertTrue(service.join(harness.player));
        service.endRound(EndReason.ADMIN);
        harness.restore.finish(false);
        service.tickRestore();
        assertEquals(RoundState.LOCKED, service.round().state());

        assertTrue(service.retryRestore());
        harness.restore.finish(false);
        service.tickRestore();

        assertEquals(RoundState.IDLE, service.round().state());
    }

    private RoundService serviceWithThrowingRoundEnd() {
        GameMode throwing = new GameMode() {
            @Override
            public String id() {
                return "throwing-end";
            }

            @Override
            public void onRoundEnd(RoundResult result) {
                throw new IllegalStateException("end boom");
            }
        };
        return new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, harness.status, harness.restore, harness.protection, throwing,
                new RestoreProgress());
    }

    @Test
    void eliminatedParticipantDeathDropsNothing() {
        GameMode eliminate = new GameMode() {
            @Override
            public String id() {
                return "eliminate";
            }

            @Override
            public EliminationDecision onElimination(Round round, EliminationContext context) {
                return EliminationDecision.ELIMINATE;
            }
        };
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, harness.status, harness.restore, harness.protection, eliminate,
                new RestoreProgress());
        assertTrue(service.join(harness.player));
        RoundListener listener = new RoundListener(service, harness.loadouts, harness.gui);
        PlayerDeathEvent event = new PlayerDeathEvent(harness.player, null,
                new ArrayList<>(List.of(new ItemStack(Material.IRON_SWORD))), 0,
                Component.text("died"), false);

        listener.onDeath(event);

        assertTrue(event.getKeepInventory());
        assertTrue(event.getDrops().isEmpty());
        assertFalse(service.round().isParticipant(harness.player.getUniqueId()));
    }

    @Test
    void failedJoinRollbackTeleportsOutsideTheFootprintEvenWhenHubIsInside() {
        harness.settings.set(harness.settings.get()
                .withHub(new Location(harness.world, 5, 65, 5)));
        GameMode throwingJoin = new GameMode() {
            @Override
            public String id() {
                return "throwing-join";
            }

            @Override
            public void onJoin(Round round, org.bukkit.entity.Player player) {
                throw new IllegalStateException("join boom");
            }
        };
        RoundService service = new RoundService(harness.plugin, harness.settings, harness.store,
                harness.snapshots, harness.status, harness.restore, harness.protection, throwingJoin,
                new RestoreProgress());

        assertFalse(service.join(harness.player));

        assertFalse(service.activeRegion().containsHorizontal(harness.player.getLocation()));
    }

    @Test
    void leavingWhileMountedReleasesTheVehicleBeforeTeleport() {
        assertTrue(harness.service.join(harness.player));
        org.bukkit.entity.Boat boat = harness.world.spawn(
                new Location(harness.world, 5, 65, 5), org.bukkit.entity.Boat.class);
        assertTrue(boat.addPassenger(harness.player));
        org.junit.jupiter.api.Assertions.assertNotNull(harness.player.getVehicle());

        harness.service.leave(harness.player);

        org.junit.jupiter.api.Assertions.assertNull(harness.player.getVehicle());
        assertEquals("hub", harness.player.getWorld().getName());
    }

    private static final class CountingHandler extends Handler {
        private final List<LogRecord> records = new ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        long count(String needle) {
            return records.stream()
                    .filter(record -> record.getMessage() != null
                            && record.getMessage().contains(needle))
                    .count();
        }
    }
}
