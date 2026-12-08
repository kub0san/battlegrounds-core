package com.hizeric.battlegrounds.command;

import com.hizeric.battlegrounds.round.RoundState;
import com.hizeric.battlegrounds.round.RoundTestHarness;
import org.bukkit.Location;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
                harness.snapshots, harness.settings, harness.protection, harness.status,
                new com.hizeric.battlegrounds.gui.GuiService(harness.plugin, harness.service,
                        harness.credits, harness.loadouts, harness.market));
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
    void captureIsAllowedWhileLockedForRecovery() throws Exception {
        harness.player.setOp(true);
        harness.player.teleport(new Location(harness.hubWorld, 0, 64, 0));
        harness.service.round().recover();
        harness.service.round().restoreFailed();
        harness.world.getBlockAt(1, 64, 1).setType(org.bukkit.Material.STONE);

        command.execute(harness.player, new String[]{"map", "capture"});

        assertEquals("minecraft:stone",
                harness.snapshots.load("default").stateAt(1, 64, 1));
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
