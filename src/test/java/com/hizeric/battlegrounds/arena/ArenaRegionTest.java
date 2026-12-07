package com.hizeric.battlegrounds.arena;

import org.bukkit.Location;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaRegionTest {

    private ServerMock server;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void normalizesSwappedBoundsAndIsImmutable() {
        ArenaRegion region = new ArenaRegion(UUID.randomUUID(), "arena",
                new BlockPosition(10, 20, 30), new BlockPosition(-5, -6, -7));

        assertEquals(-5, region.min().x());
        assertEquals(-6, region.min().y());
        assertEquals(-7, region.min().z());
        assertEquals(10, region.max().x());
        assertEquals(16, region.sizeX());
        assertEquals(27, region.sizeY());
        assertEquals(38, region.sizeZ());
    }

    @Test
    void containmentSeparatesFullBlockFromHorizontal() {
        WorldMock world = server.addSimpleWorld("arena");
        ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 60, 0), new BlockPosition(15, 70, 15));

        assertTrue(region.containsBlock(1, 61, 1));
        assertFalse(region.containsBlock(1, 59, 1));
        assertTrue(region.containsHorizontal(new Location(world, 1, 200, 1)));
        assertFalse(region.containsHorizontal(new Location(world, 16, 65, 1)));
        assertTrue(region.inWorld(world));
        assertFalse(region.inWorld(null));
    }

    @Test
    void worldIdIsNotBypassedByANameMatch() {
        WorldMock world = server.addSimpleWorld("arena");
        ArenaRegion region = new ArenaRegion(UUID.randomUUID(), "arena",
                new BlockPosition(0, 60, 0), new BlockPosition(1, 61, 1));

        assertNull(region.world());
        assertFalse(region.inWorld(world));
    }

    @Test
    void legacyRegionWithoutWorldIdResolvesByName() {
        WorldMock world = server.addSimpleWorld("arena");
        ArenaRegion region = new ArenaRegion(null, "arena",
                new BlockPosition(0, 60, 0), new BlockPosition(1, 61, 1));

        assertEquals(world, region.world());
        assertTrue(region.inWorld(world));
    }
}
