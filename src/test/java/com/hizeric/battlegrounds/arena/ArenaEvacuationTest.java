package com.hizeric.battlegrounds.arena;

import org.bukkit.Location;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaEvacuationTest {

    private ServerMock server;
    private WorldMock world;
    private PlayerMock player;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("arena");
        player = server.addPlayer();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void evacuatesAPlayerInsideTheRegionToAHubInAnotherWorld() {
        ArenaRegion region = region(0, 0, 0, 10, 10, 10);
        WorldMock hubWorld = server.addSimpleWorld("hub");
        player.teleport(new Location(world, 5, 65, 5));

        assertTrue(ArenaEvacuation.evacuate(region, new Location(hubWorld, 0, 64, 0), Logger.getLogger("test")));
        assertEquals("hub", player.getWorld().getName());
    }

    @Test
    void fallsBackOutsideTheFootprintWhenTheHubIsInside() {
        ArenaRegion region = region(0, 0, 0, 10, 10, 10);
        player.teleport(new Location(world, 5, 65, 5));

        assertTrue(ArenaEvacuation.evacuate(region, new Location(world, 5, 65, 5), Logger.getLogger("test")));
        assertFalse(region.containsHorizontal(player.getLocation()));
    }

    @Test
    void safeDestinationRejectsAHubInsideTheFootprint() {
        ArenaRegion region = region(0, 0, 0, 10, 10, 10);
        Location destination = ArenaEvacuation.safeDestination(region, new Location(world, 5, 65, 5), world);
        assertNotNull(destination);
        assertFalse(region.containsHorizontal(destination));
    }

    @Test
    void safeDestinationKeepsAValidHubInAnotherWorld() {
        ArenaRegion region = region(0, 0, 0, 10, 10, 10);
        WorldMock hubWorld = server.addSimpleWorld("hub");
        Location hub = new Location(hubWorld, 0, 64, 0);
        assertEquals(hub, ArenaEvacuation.safeDestination(region, hub, world));
    }

    private static ArenaRegion region(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        WorldMock world = (WorldMock) MockBukkit.getMock().getWorld("arena");
        return new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(minX, minY, minZ), new BlockPosition(maxX, maxY, maxZ));
    }
}
