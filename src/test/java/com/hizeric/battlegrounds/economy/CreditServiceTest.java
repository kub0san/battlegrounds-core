package com.hizeric.battlegrounds.economy;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.kit.KitDefinition;
import com.hizeric.battlegrounds.market.MarketCatalog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CreditServiceTest {

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static PluginSettings settings(int starting) {
        return new PluginSettings(1200, 15, true, true, 5, 256, 4, null,
                starting, 10, KitDefinition.defaults(), MarketCatalog.defaults(), true,
                PluginSettings.DEFAULT_CONSUMABLES);
    }

    @Test
    void registerGivesStartingBalanceOnce() {
        CreditService credits = new CreditService(() -> settings(50));
        UUID player = UUID.randomUUID();
        credits.register(player);
        assertEquals(50, credits.balance(player));
        assertTrue(credits.award(player, 10));
        credits.register(player);
        assertEquals(60, credits.balance(player));
    }

    @Test
    void zeroStartingBalanceByDefault() {
        CreditService credits = new CreditService(PluginSettings::defaults);
        UUID player = UUID.randomUUID();
        credits.register(player);
        assertEquals(0, credits.balance(player));
    }

    @Test
    void unregisteredPlayersCannotBePaidOrCharged() {
        CreditService credits = new CreditService(PluginSettings::defaults);
        UUID player = UUID.randomUUID();
        assertFalse(credits.award(player, 10));
        assertFalse(credits.trySpend(player, 0));
        assertEquals(0, credits.balance(player));
    }

    @Test
    void spendIsAtomicAndRejectsInsufficientFunds() {
        CreditService credits = new CreditService(() -> settings(30));
        UUID player = UUID.randomUUID();
        credits.register(player);
        assertFalse(credits.trySpend(player, 31));
        assertEquals(30, credits.balance(player));
        assertTrue(credits.trySpend(player, 30));
        assertEquals(0, credits.balance(player));
        assertFalse(credits.trySpend(player, -1));
    }

    @Test
    void clearRoundDiscardsAllBalances() {
        CreditService credits = new CreditService(() -> settings(10));
        UUID player = UUID.randomUUID();
        credits.register(player);
        credits.clearRound();
        assertFalse(credits.isRegistered(player));
        assertEquals(0, credits.balance(player));
    }
}
