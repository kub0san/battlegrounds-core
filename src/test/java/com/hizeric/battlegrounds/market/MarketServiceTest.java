package com.hizeric.battlegrounds.market;

import com.hizeric.battlegrounds.loadout.BaseKitAssignment;
import com.hizeric.battlegrounds.loadout.PurchasedEquipment;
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
import java.util.Map;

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

    private boolean ownsMaterial(Material material) {
        if (harness.loadouts.consumableCount(player.getUniqueId(), material) > 0) return true;
        var state = harness.loadouts.snapshotState(player.getUniqueId()).orElseThrow();
        boolean inBase = java.util.Arrays.stream(state.baseKit().storage())
                .anyMatch(s -> s != null && s.getType() == material);
        return inBase || state.purchased().ownedDurables().stream()
                .anyMatch(s -> s.getType() == material);
    }

    @Test
    void successfulPurchaseDeductsGrantsAndCounts() {
        harness.credits.award(player.getUniqueId(), 100);

        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "golden_apple"));
        assertEquals(60, harness.credits.balance(player.getUniqueId()));
        assertTrue(ownsMaterial(Material.GOLDEN_APPLE));
        assertEquals(1, harness.loadouts.consumableCount(player.getUniqueId(), Material.GOLDEN_APPLE));
        assertEquals(1, harness.market.purchaseCount(player.getUniqueId(), "golden_apple"));
    }

    @Test
    void insufficientFundsLeavesBalanceAndLoadoutUntouched() {
        assertEquals(PurchaseResult.UNAFFORDABLE, harness.market.purchase(player, "golden_apple"));
        assertEquals(0, harness.credits.balance(player.getUniqueId()));
        assertTrue(ownsMaterial(Material.IRON_SWORD)); // base kit intact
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
        harness.loadouts.startPlayer(player.getUniqueId(),
                new BaseKitAssignment("ffa", full, new ItemStack[4], null, Map.of()),
                PurchasedEquipment.empty());
        harness.credits.award(player.getUniqueId(), 1000);

        assertEquals(PurchaseResult.NO_SPACE, harness.market.purchase(player, "golden_apple"));
        assertEquals(1000, harness.credits.balance(player.getUniqueId()));
        assertEquals(0, harness.market.purchaseCount(player.getUniqueId(), "golden_apple"));
        assertEquals(0, harness.loadouts.consumableCount(player.getUniqueId(), Material.GOLDEN_APPLE));
    }

    @Test
    void maxHealthUpgradeIncrementsLevel() {
        harness.credits.award(player.getUniqueId(), 1000);
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "vitality"));
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "vitality"));
        assertEquals(2, harness.market.upgradeLevel(player.getUniqueId(), "vitality"));
        assertEquals(1000 - 160, harness.credits.balance(player.getUniqueId()));
    }

    private void installOffers(java.util.List<MarketOffer> offers) {
        var defaults = com.hizeric.battlegrounds.config.PluginSettings.defaults();
        harness.settings.set(new com.hizeric.battlegrounds.config.PluginSettings(
                defaults.roundDurationSeconds(), defaults.roundWarningSeconds(),
                defaults.pauseWhenEmpty(), defaults.protectionEnabled(),
                defaults.restoreMsPerTick(), defaults.restoreBlocksPerTick(),
                defaults.restoreChunksPerTick(), null, defaults.startingCredits(),
                defaults.creditsPerKill(), defaults.kit(), offers, true,
                defaults.consumables()));
    }

    @Test
    void cumulativeMaxHealthBonusIsCapped() {
        installOffers(java.util.List.of(MarketOffer.maxHealth("vitality",
                Material.HEART_OF_THE_SEA, 600.0, "<red>Vitality", java.util.List.of(), 10, 0)));
        harness.credits.award(player.getUniqueId(), 1000);

        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "vitality"));
        // 600 + 600 would exceed the 1024 cumulative cap: refused, nothing committed.
        assertEquals(PurchaseResult.LIMIT_REACHED, harness.market.purchase(player, "vitality"));
        assertEquals(1, harness.market.upgradeLevel(player.getUniqueId(), "vitality"));
        assertEquals(990, harness.credits.balance(player.getUniqueId()));
    }

    @Test
    void blockOfferIsGrantedAsTrackedCountNotDurable() {
        installOffers(java.util.List.of(MarketOffer.item("stone", Material.STONE, 4,
                "Stone", java.util.List.of(), 10, 0)));
        harness.credits.award(player.getUniqueId(), 100);

        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "stone"));

        // Placing the blocks later consumes the count; they are never re-issued as durables.
        assertEquals(4, harness.loadouts.consumableCount(player.getUniqueId(), Material.STONE));
        var state = harness.loadouts.snapshotState(player.getUniqueId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertTrue(state.purchased().ownedDurables().stream()
                .noneMatch(s -> s.getType() == Material.STONE));
    }

    @Test
    void removeUpgradesRemovesOnlyBattlegroundsModifiers() {
        harness.credits.award(player.getUniqueId(), 1000);
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "vitality"));

        var attribute = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        var foreignKey = new org.bukkit.NamespacedKey(harness.plugin, "foreign_test");
        attribute.addModifier(new org.bukkit.attribute.AttributeModifier(
                foreignKey, 2.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER));
        double before = attribute.getValue();

        harness.market.removeUpgrades(player);

        assertEquals(null, attribute.getModifier(
                new org.bukkit.NamespacedKey(harness.plugin, "ffa_upgrade_vitality")));
        org.junit.jupiter.api.Assertions.assertNotNull(attribute.getModifier(foreignKey));
        org.junit.jupiter.api.Assertions.assertTrue(attribute.getValue() < before);
    }

    @Test
    void removeUpgradesCleansModifiersWhoseOfferWasRemovedFromConfig() {
        var attribute = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        // A modifier from a previous catalog (offer since deleted/renamed) — cleanup must
        // find it by ownership (our namespace + key prefix), not by consulting the catalog.
        var staleKey = new org.bukkit.NamespacedKey(harness.plugin, "ffa_upgrade_removed_offer");
        attribute.addModifier(new org.bukkit.attribute.AttributeModifier(
                staleKey, 6.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER));

        harness.market.removeUpgrades(player);

        assertEquals(null, attribute.getModifier(staleKey));
    }

    @Test
    void roundEndClearsPurchasesAndBalances() {
        harness.credits.award(player.getUniqueId(), 100);
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "golden_apple"));

        harness.service.endRound(EndReason.ADMIN);

        assertEquals(0, harness.market.purchaseCount(player.getUniqueId(), "golden_apple"));
        assertEquals(0, harness.credits.balance(player.getUniqueId()));
    }

    @Test
    void eatingFoodThenBuyingSomethingElseDoesNotReplenishTheFood() {
        // Regression: a purchase rebuilds the inventory from authoritative counts, so the
        // counts must be reconciled against live items first.
        int before = countInInventory(Material.COOKED_BEEF);
        assertTrue(before >= 2, "the default kit starts with cooked beef");

        // The player eats two cooked beef.
        ItemStack beef = findStack(Material.COOKED_BEEF);
        beef.setAmount(beef.getAmount() - 2);

        harness.credits.award(player.getUniqueId(), 100);
        assertEquals(PurchaseResult.SUCCESS, harness.market.purchase(player, "arrows"));

        assertEquals(before - 2, countInInventory(Material.COOKED_BEEF));
        assertEquals(before - 2,
                harness.loadouts.consumableCount(player.getUniqueId(), Material.COOKED_BEEF));
    }

    @Test
    void applyFailureAfterCommitIsSurfacedAndChargedExactlyOnce() {
        // fits() passes on the proposed copy (slot 35 holds a x1 golden-apple template, so
        // the purchased apple merges in), but applyTo harvests the live x64 apple stack
        // into that slot first — the merge then has no room and applyTo returns false.
        ItemStack[] baseStorage = new ItemStack[36];
        for (int i = 0; i < 35; i++) baseStorage[i] = new ItemStack(Material.STONE, 64);
        baseStorage[35] = new ItemStack(Material.GOLDEN_APPLE);
        harness.loadouts.startPlayer(player.getUniqueId(),
                new com.hizeric.battlegrounds.loadout.BaseKitAssignment("ffa", baseStorage,
                        new ItemStack[4], null, Map.of()),
                PurchasedEquipment.empty());
        harness.loadouts.state(player.getUniqueId()).orElseThrow().markDeployed();
        ItemStack[] live = new ItemStack[36];
        for (int i = 0; i < 35; i++) live[i] = new ItemStack(Material.STONE, 64);
        live[35] = new ItemStack(Material.GOLDEN_APPLE, 64);
        player.getInventory().setStorageContents(live);
        harness.credits.award(player.getUniqueId(), 100);
        while (player.nextMessage() != null) { /* drain join-era messages */ }

        assertEquals(PurchaseResult.FAILURE_TO_APPLY, harness.market.purchase(player, "golden_apple"));

        // Committed exactly once: charged once, counted once, owned in authoritative state.
        assertEquals(60, harness.credits.balance(player.getUniqueId()));
        assertEquals(1, harness.market.purchaseCount(player.getUniqueId(), "golden_apple"));
        assertEquals(1, harness.loadouts.consumableCount(player.getUniqueId(), Material.GOLDEN_APPLE));

        // Honest surfacing: told it is charged but not yet placed; never told "complete".
        StringBuilder messages = new StringBuilder();
        for (String m = player.nextMessage(); m != null; m = player.nextMessage()) {
            messages.append(m).append('\n');
        }
        assertTrue(messages.toString().contains("could not be placed"),
                "expected honest failure message, got: " + messages);
        assertTrue(!messages.toString().contains("Purchase complete"),
                "must not claim success, got: " + messages);
    }

    private ItemStack findStack(Material material) {
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == material) return stack;
        }
        throw new AssertionError("missing " + material);
    }

    private int countInInventory(Material material) {
        int total = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == material) total += stack.getAmount();
        }
        return total;
    }
}
