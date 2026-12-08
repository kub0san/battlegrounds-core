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

    private MarketCatalog catalogWith(java.util.Map<String, Object> offer) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("ffa.market.offers", List.of(offer));
        return MarketCatalog.from(config, Logger.getLogger("test"));
    }

    private static java.util.Map<String, Object> offerWith(Object price) {
        var offer = new java.util.LinkedHashMap<String, Object>();
        offer.put("id", "x");
        offer.put("material", "STONE");
        offer.put("price", price);
        offer.put("amount", 1);
        return offer;
    }

    @Test
    void nanPriceSkipsTheOfferInsteadOfMakingItFree() {
        MarketCatalog catalog = catalogWith(offerWith(Double.NaN));
        assertTrue(!catalog.enabled());
        assertTrue(catalog.find("x").isEmpty());
    }

    @Test
    void decimalPriceSkipsTheOffer() {
        assertTrue(catalogWith(offerWith(10.5)).find("x").isEmpty());
    }

    @Test
    void integralDoublePriceIsAccepted() {
        assertTrue(catalogWith(offerWith(10.0)).find("x").isPresent());
    }

    @Test
    void overflowingPriceSkipsTheOffer() {
        assertTrue(catalogWith(offerWith(3_000_000_000L)).find("x").isEmpty());
    }

    @Test
    void nanPurchaseLimitSkipsTheOfferInsteadOfBecomingUnlimited() {
        var offer = offerWith(10);
        offer.put("max-purchases", Double.NaN);
        assertTrue(catalogWith(offer).find("x").isEmpty());
        offer.put("max-purchases", Double.POSITIVE_INFINITY);
        assertTrue(catalogWith(offer).find("x").isEmpty());
    }

    @Test
    void moreThan36OffersDisablesMarketFailClosed() {
        YamlConfiguration config = new YamlConfiguration();
        java.util.List<Map<String, Object>> offers = new java.util.ArrayList<>();
        for (int i = 0; i < 37; i++) {
            offers.add(Map.of("id", "offer-" + i, "material", "STONE", "price", 1, "amount", 1));
        }
        config.set("ffa.market.offers", offers);

        MarketCatalog catalog = MarketCatalog.from(config, Logger.getLogger("test"));

        assertTrue(!catalog.enabled());
        assertTrue(catalog.find("offer-0").isEmpty());
    }

    @Test
    void consumablesDefaultAndParseFromConfig() {
        PluginSettings defaults = PluginSettings.defaults();
        assertTrue(defaults.consumables().contains(org.bukkit.Material.ARROW));
        assertTrue(defaults.consumables().contains(org.bukkit.Material.COOKED_BEEF));
        assertTrue(!defaults.consumables().contains(org.bukkit.Material.IRON_SWORD));

        YamlConfiguration config = new YamlConfiguration();
        config.set("ffa.consumables", java.util.List.of("ENDER_PEARL", "NOT_REAL_XYZ"));
        PluginSettings settings = PluginSettings.from(config, Logger.getLogger("test"));
        assertEquals(1, settings.consumables().size());
        assertTrue(settings.consumables().contains(org.bukkit.Material.ENDER_PEARL));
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

    @Test
    void negativeMaxPurchasesIsRejectedNotUnlimited() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("ffa.market.offers", List.of(
                Map.of("id", "good", "material", "STONE", "price", 25, "amount", 1),
                Map.of("id", "typo-limit", "material", "DIRT", "price", 1, "amount", 1,
                        "max-purchases", -1)));

        MarketCatalog catalog = MarketCatalog.from(config, Logger.getLogger("test"));

        assertEquals(1, catalog.offers().size());
        assertTrue(catalog.find("typo-limit").isEmpty());
    }

    @Test
    void unsafeOfferIdsAreRejected() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("ffa.market.offers", List.of(
                Map.of("id", "good", "material", "STONE", "price", 25, "amount", 1),
                Map.of("id", "Vitality", "material", "DIRT", "price", 1, "amount", 1),
                Map.of("id", "bad id", "material", "DIRT", "price", 1, "amount", 1),
                Map.of("id", "bad!", "material", "DIRT", "price", 1, "amount", 1)));

        MarketCatalog catalog = MarketCatalog.from(config, Logger.getLogger("test"));

        assertEquals(1, catalog.offers().size());
        assertTrue(catalog.find("Vitality").isEmpty());
    }
}
