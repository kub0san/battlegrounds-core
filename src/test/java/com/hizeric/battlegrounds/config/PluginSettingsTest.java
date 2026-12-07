package com.hizeric.battlegrounds.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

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
        assertEquals(1, settings.restoreBlocksPerTick());
        assertEquals(1, settings.restoreChunksPerTick());
        assertEquals(1.0, settings.hub().getX());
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
