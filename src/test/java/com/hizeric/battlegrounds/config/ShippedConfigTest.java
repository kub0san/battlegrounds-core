package com.hizeric.battlegrounds.config;

import com.hizeric.battlegrounds.arena.ArenaConfig;
import com.hizeric.battlegrounds.arena.ArenaConfigLoader;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShippedConfigTest {

    private ServerMock server;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void shippedConfigIsValid() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in);
            YamlConfiguration config = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(in, StandardCharsets.UTF_8));

            PluginSettings settings = PluginSettings.from(config, Logger.getLogger("test"));

            assertEquals(1200, settings.roundDurationSeconds());
            assertEquals(5, settings.restoreMsPerTick());
            assertNotNull(settings.hub());
        }
    }

    @Test
    void shippedConfigSurfacesRestoreKnobsWithDefaults() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in);
            YamlConfiguration config = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(in, StandardCharsets.UTF_8));

            // Every extended knob is present (uncommented) in the shipped section.
            for (String key : new String[]{"arena.restore.chunks-in-flight", "arena.restore.scans-in-flight",
                    "arena.restore.worker-threads", "arena.restore.max-rounds",
                    "arena.restore.max-chunk-retries", "arena.restore.nms-section-threshold",
                    "arena.restore.full-final-verify", "arena.restore.strict-block-entities"}) {
                assertTrue(config.isSet(key), "missing shipped knob " + key);
            }

            PluginSettings settings = PluginSettings.from(config, Logger.getLogger("test"));
            ArenaConfig built = ArenaConfigLoader.load(settings,
                    config.getConfigurationSection("arena"), new ArrayList<>());
            ArenaConfig d = ArenaConfig.defaults();
            assertEquals(d.chunksInFlight(), built.chunksInFlight());
            assertEquals(d.scansInFlight(), built.scansInFlight());
            assertEquals(3, built.workerThreads()); // shipped value; code default is CPU-derived, capped at 3
            assertEquals(d.maxRounds(), built.maxRounds());
            assertEquals(d.maxChunkRetries(), built.maxChunkRetries());
            assertEquals(d.nmsSectionThreshold(), built.nmsSectionThreshold());
            assertEquals(d.fullFinalVerify(), built.fullFinalVerify());
            assertEquals(d.strictBlockEntities(), built.strictBlockEntities());
        }
    }
}
