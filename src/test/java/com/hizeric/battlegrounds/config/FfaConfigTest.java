package com.hizeric.battlegrounds.config;

import com.hizeric.battlegrounds.market.MarketCatalog;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FfaConfigTest {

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
    void shippedConfigHasValidFfaSection() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in);
            YamlConfiguration config = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            PluginSettings settings = PluginSettings.from(config, Logger.getLogger("test"));

            assertEquals(0, settings.startingCredits());
            assertEquals(10, settings.creditsPerKill());
            assertNotNull(settings.kit().storageTemplate()[0]);
            assertEquals(9, settings.marketOffers().size());
        }
    }

    @Test
    void defaultsMatchShippedEconomy() {
        PluginSettings settings = PluginSettings.defaults();
        assertEquals(0, settings.startingCredits());
        assertEquals(10, settings.creditsPerKill());
        assertEquals(9, settings.marketOffers().size());
    }

    @Test
    void invalidOffersAreSkippedNeverFreeOrDuplicated() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("ffa.market.offers", List.of(
                Map.of("id", "good", "material", "STONE", "price", 25, "amount", 1),
                Map.of("id", "good", "material", "DIRT", "price", 1, "amount", 1),
                Map.of("id", "freebie", "material", "DIAMOND", "amount", 1),
                Map.of("id", "negative", "material", "DIAMOND", "price", -50, "amount", 1),
                Map.of("id", "bogus", "material", "NOT_REAL", "price", 1, "amount", 1),
                Map.of("id", "bad-upgrade", "type", "max-health", "material", "STONE",
                        "price", 10, "upgrade-amount", 0)));

        MarketCatalog catalog = MarketCatalog.from(config, Logger.getLogger("test"));

        assertEquals(1, catalog.offers().size());
        assertEquals(25, catalog.offers().get(0).price());
        assertTrue(catalog.find("freebie").isEmpty());
    }
}
