package com.hizeric.battlegrounds.market;

import com.hizeric.battlegrounds.loadout.LoadoutService.Loadout;
import com.hizeric.battlegrounds.market.MarketService.PurchaseResult;
import com.hizeric.battlegrounds.round.EndReason;
import com.hizeric.battlegrounds.round.RoundTestHarness;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarketServiceTest {

    private RoundTestHarness harness;
    private PlayerMock player;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        harness = new RoundTestHarness(tempDir);
        player = harness.player;
        harness.service.join(player);
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    private boolean loadoutHas(Material material) {
        Loadout loadout = harness.loadouts.snapshot(player.getUniqueId()).orElseThrow();
        return loadout.allItems().stream().anyMatch(s -> s.getType() == material);
    }

    @Test
    void successfulPurchaseDeductsGrantsAndCounts() {
        harness.credits.award(player.getUniqueId(), 100);

        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "golden_apple"));
        assertEquals(60, harness.credits.balance(player.getUniqueId()));
        assertTrue(loadoutHas(Material.GOLDEN_APPLE));
        assertEquals(1, harness.market.purchaseCount(player.getUniqueId(), "golden_apple"));
    }

    @Test
    void insufficientFundsLeavesBalanceAndLoadoutUntouched() {
        assertEquals(PurchaseResult.UNAFFORDABLE, harness.market.purchase(player, "golden_apple"));
        assertEquals(0, harness.credits.balance(player.getUniqueId()));
        assertTrue(loadoutHas(Material.IRON_SWORD)); // kit intact, nothing granted/removed
    }

    @Test
    void unknownOfferIsRejectedByIdNeverByName() {
        harness.credits.award(player.getUniqueId(), 1000);
        assertEquals(PurchaseResult.UNKNOWN_OFFER, harness.market.purchase(player, "free-diamonds"));
        assertEquals(1000, harness.credits.balance(player.getUniqueId()));
    }

    @Test
    void purchaseLimitIsEnforced() {
        harness.credits.award(player.getUniqueId(), 1000);
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "shield"));
        int afterFirst = harness.credits.balance(player.getUniqueId());
        assertEquals(PurchaseResult.LIMIT_REACHED, harness.market.purchase(player, "shield"));
        assertEquals(afterFirst, harness.credits.balance(player.getUniqueId()));
    }

    @Test
    void nonParticipantCannotBuy() {
        PlayerMock outsider = harness.server.addPlayer();
        assertEquals(PurchaseResult.NOT_PARTICIPANT, harness.market.purchase(outsider, "arrows"));
    }

    @Test
    void noSpaceFailsAtomically() {
        ItemStack[] full = new ItemStack[36];
        for (int i = 0; i < full.length; i++) full[i] = new ItemStack(Material.STONE, 64);
        harness.loadouts.start(player.getUniqueId(), new Loadout(full, new ItemStack[4], null));
        harness.credits.award(player.getUniqueId(), 1000);

        assertEquals(PurchaseResult.NO_SPACE, harness.market.purchase(player, "golden_apple"));
        assertEquals(1000, harness.credits.balance(player.getUniqueId()));
        assertEquals(0, harness.market.purchaseCount(player.getUniqueId(), "golden_apple"));
    }

    @Test
    void maxHealthUpgradeIncrementsLevel() {
        harness.credits.award(player.getUniqueId(), 1000);
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "vitality"));
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "vitality"));
        assertEquals(2, harness.market.upgradeLevel(player.getUniqueId(), "vitality"));
        assertEquals(1000 - 160, harness.credits.balance(player.getUniqueId()));
    }

    @Test
    void roundEndClearsPurchasesAndBalances() {
        harness.credits.award(player.getUniqueId(), 100);
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "golden_apple"));

        harness.service.endRound(EndReason.ADMIN);

        assertEquals(0, harness.market.purchaseCount(player.getUniqueId(), "golden_apple"));
        assertEquals(0, harness.credits.balance(player.getUniqueId()));
    }
}
