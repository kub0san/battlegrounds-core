package com.hizeric.battlegrounds.config;

import com.hizeric.battlegrounds.arena.ArenaConfig;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginSettingsTest {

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
    void clampsOutOfRangeValuesAndResolvesHub() {
        WorldMock world = server.addSimpleWorld("hub");
        YamlConfiguration config = new YamlConfiguration();
        config.set("round.duration-seconds", 5);
        config.set("round.warning-seconds", 999);
        config.set("arena.restore.ms-per-tick", 500);
        config.set("arena.restore.blocks-per-tick", 0);
        config.set("arena.restore.chunks-per-tick", -1);
        config.set("hub.world", world.getName());
        config.set("hub.x", 1.0);
        config.set("hub.y", 64.0);
        config.set("hub.z", 2.0);

        PluginSettings settings = PluginSettings.from(config, Logger.getLogger("test"));

        assertEquals(60, settings.roundDurationSeconds());
        assertEquals(300, settings.roundWarningSeconds());
        assertEquals(50, settings.restoreMsPerTick());
        assertEquals(16, settings.restoreBlocksPerTick());
        assertEquals(1, settings.restoreChunksPerTick());
        assertEquals(1.0, settings.hub().getX());
    }

    @Test
    void blocksPerTickBoundariesAgreeAcrossLayers() {
        int[][] cases = {{0, 16}, {15, 16}, {16, 16}, {8192, 8192}, {100_000, 100_000}, {100_001, 100_000}};
        for (int[] c : cases) {
            YamlConfiguration config = new YamlConfiguration();
            config.set("arena.restore.blocks-per-tick", c[0]);
            int fromSettings = PluginSettings.from(config, Logger.getLogger("test")).restoreBlocksPerTick();
            ArenaConfig raw = new ArenaConfig(5, c[0], 4, 8, 12, 2, 5, 3, 512, true, true, false);
            List<String> warnings = new ArrayList<>();
            int fromArena = ArenaConfig.clamped(raw, warnings).blocksPerTick();
            assertEquals(c[1], fromSettings, "PluginSettings for input " + c[0]);
            assertEquals(c[1], fromArena, "ArenaConfig for input " + c[0]);
        }
    }

    @Test
    void defaultsUseASmallRestoreBudget() {
        PluginSettings settings = PluginSettings.from(new YamlConfiguration(), Logger.getLogger("test"));

        assertEquals(1200, settings.roundDurationSeconds());
        assertEquals(5, settings.restoreMsPerTick());
        assertNull(settings.hub());
        assertTrue(settings.pauseWhenEmpty());
        assertTrue(settings.protectionEnabled());
    }

    @Test
    void holderPublishesTheLatestSettings() {
        SettingsHolder holder = new SettingsHolder(PluginSettings.defaults());
        PluginSettings next = PluginSettings.from(new YamlConfiguration(), Logger.getLogger("test"));
        holder.set(next);
        assertSame(next, holder.get());
    }
}
