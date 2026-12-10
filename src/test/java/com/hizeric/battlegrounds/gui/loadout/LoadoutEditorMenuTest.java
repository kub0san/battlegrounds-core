package com.hizeric.battlegrounds.gui.loadout;

import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.round.RoundTestHarness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadoutEditorMenuTest {

    private RoundTestHarness harness;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        harness = new RoundTestHarness(tempDir);
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void editableSlotsAreStorageArmorAndOffhandOnly() {
        assertTrue(LoadoutEditorMenu.isEditable(0));
        assertTrue(LoadoutEditorMenu.isEditable(35));
        assertFalse(LoadoutEditorMenu.isEditable(36)); // armor label filler
        assertTrue(LoadoutEditorMenu.isEditable(37));  // FEET
        assertTrue(LoadoutEditorMenu.isEditable(40));  // HEAD
        assertFalse(LoadoutEditorMenu.isEditable(41)); // offhand label filler
        assertTrue(LoadoutEditorMenu.isEditable(42));  // offhand
        assertFalse(LoadoutEditorMenu.isEditable(45)); // footer (save/discard)
        assertFalse(LoadoutEditorMenu.isEditable(-1));
    }

    @Test
    void marketAndLoadoutRefuseNonParticipants() {
        GuiService gui = new GuiService(harness.plugin, harness.service, harness.credits,
                harness.loadouts, harness.market);
        PlayerMock outsider = harness.server.addPlayer();

        assertFalse(gui.openMarket(outsider));
        assertFalse(gui.openLoadout(outsider));
    }

    @Test
    void editorShowsPurchasedEquipmentButNotBaseKit() {
        GuiService gui = harness.gui;
        harness.service.join(harness.player);
        harness.credits.award(harness.player.getUniqueId(), 1000);
        assertTrue(harness.market.purchase(harness.player, "shield")
                == com.hizeric.battlegrounds.market.MarketService.PurchaseResult.SUCCESS);

        assertTrue(gui.openLoadout(harness.player));

        var top = harness.player.getOpenInventory().getTopInventory();
        boolean hasShield = false;
        boolean hasBaseSword = false;
        for (org.bukkit.inventory.ItemStack stack : top.getStorageContents()) {
            if (stack == null) continue;
            if (stack.getType() == org.bukkit.Material.SHIELD) hasShield = true;
            if (stack.getType() == org.bukkit.Material.IRON_SWORD) hasBaseSword = true;
        }
        assertTrue(hasShield);
        assertFalse(hasBaseSword);
    }

    @Test
    void emptyEditorShowsHintAndStaysClean() {
        resetInventoryFrameworkListenerRegistration();
        harness.service.join(harness.player);

        assertTrue(harness.gui.openLoadout(harness.player));

        var top = harness.player.getOpenInventory().getTopInventory();
        var hint = top.getItem(45);
        assertTrue(hint != null && !hint.getType().isAir());
        var lore = hint.getItemMeta().lore();
        assertTrue(lore != null);
        String loreText = lore.stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(loreText.contains("Base kit"));
        for (int slot = 0; slot < 36; slot++) {
            var stack = top.getItem(slot);
            assertTrue(stack == null || stack.getType().isAir());
        }

        harness.player.closeInventory();
        harness.server.getScheduler().performTicks(2);

        assertFalse(harness.gui.hasOpenMenu(harness.player));
    }

    @Test
    void hintDisappearsWhenGearPurchased() {
        resetInventoryFrameworkListenerRegistration();
        harness.service.join(harness.player);
        harness.credits.award(harness.player.getUniqueId(), 1000);
        assertTrue(harness.market.purchase(harness.player, "shield")
                == com.hizeric.battlegrounds.market.MarketService.PurchaseResult.SUCCESS);

        assertTrue(harness.gui.openLoadout(harness.player));

        var top = harness.player.getOpenInventory().getTopInventory();
        var slot45 = top.getItem(45);
        assertTrue(slot45 == null || slot45.getType().isAir());
        boolean hasShield = false;
        for (int slot = 0; slot < 36; slot++) {
            var stack = top.getItem(slot);
            if (stack != null && stack.getType() == org.bukkit.Material.SHIELD) hasShield = true;
        }
        assertTrue(hasShield);
    }

    @Test
    void cleanCloseDoesNotOpenDiscardConfirm() {
        var top = openEditorWithShield();
        int slot = findShieldSlot(top);

        // Simulate the CraftInventory round-trip from a real server: the capture side
        // materialises a default/empty ItemMeta while the snapshot side holds the plain
        // grant clone (see LoadoutService.signature, bf38679). Same type/amount, arrangement
        // unchanged, so the close must be clean.
        var stack = top.getItem(slot);
        var roundTripped = stack.clone();
        roundTripped.setItemMeta(roundTripped.getItemMeta());
        top.setItem(slot, roundTripped);

        harness.player.closeInventory(); // fires InventoryCloseEvent -> IF onClose
        harness.server.getScheduler().performTicks(2); // DiscardConfirm opens deferred via runTask

        assertFalse(harness.gui.hasOpenMenu(harness.player));
        // Real Bukkit shows the player's own inventory here; MockBukkit represents the
        // closed view with a null top inventory (both lanes). Either means "no menu open".
        var topAfter = harness.player.getOpenInventory().getTopInventory();
        assertTrue(topAfter == null || topAfter.equals(harness.player.getInventory()));
    }

    @Test
    void sameStackIgnoresMaterialisedEmptyMetaButNotAmountOrMaterial() {
        var plain = new org.bukkit.inventory.ItemStack(org.bukkit.Material.SHIELD);
        var roundTripped = plain.clone();
        roundTripped.setItemMeta(roundTripped.getItemMeta());

        assertTrue(LoadoutEditorMenu.sameStack(plain, roundTripped));
        assertTrue(LoadoutEditorMenu.sameStack(roundTripped, plain));

        var differentAmount = plain.clone();
        differentAmount.setAmount(2);
        assertFalse(LoadoutEditorMenu.sameStack(plain, differentAmount));

        assertFalse(LoadoutEditorMenu.sameStack(plain,
                new org.bukkit.inventory.ItemStack(org.bukkit.Material.IRON_SWORD)));

        assertTrue(LoadoutEditorMenu.sameStack(null, null));
        assertTrue(LoadoutEditorMenu.sameStack(null,
                new org.bukkit.inventory.ItemStack(org.bukkit.Material.AIR)));
        assertFalse(LoadoutEditorMenu.sameStack(null, plain));
        assertFalse(LoadoutEditorMenu.sameStack(plain, null));
    }

    @Test
    void dirtyCloseStillOpensDiscardConfirm() {
        var top = openEditorWithShield();
        int slot = findShieldSlot(top);
        int emptySlot = -1;
        for (int i = 0; i < 36; i++) {
            var candidate = top.getItem(i);
            if (candidate == null || candidate.getType().isAir()) {
                emptySlot = i;
                break;
            }
        }
        assertTrue(emptySlot >= 0 && emptySlot != slot);
        top.setItem(emptySlot, top.getItem(slot));
        top.setItem(slot, null);

        harness.player.closeInventory();
        harness.server.getScheduler().performTicks(2);

        assertTrue(harness.gui.hasOpenMenu(harness.player));
        var topAfter = harness.player.getOpenInventory().getTopInventory();
        assertTrue(topAfter != null);
        assertTrue(topAfter.getSize() == 27);
        var discard = topAfter.getItem(15); // RED_WOOL Discard at x=6, y=1
        assertTrue(discard != null && discard.getType() == org.bukkit.Material.RED_WOOL);
    }

    private org.bukkit.inventory.Inventory openEditorWithShield() {
        // InventoryFramework registers its GuiListener only once per JVM (static flag in
        // Gui), on whatever server exists at first construction. MockBukkit recreates the
        // server per test, so without this reset later tests never get IF close callbacks.
        resetInventoryFrameworkListenerRegistration();
        harness.service.join(harness.player);
        harness.credits.award(harness.player.getUniqueId(), 1000);
        assertTrue(harness.market.purchase(harness.player, "shield")
                == com.hizeric.battlegrounds.market.MarketService.PurchaseResult.SUCCESS);
        assertTrue(harness.gui.openLoadout(harness.player));
        return harness.player.getOpenInventory().getTopInventory();
    }

    private static void resetInventoryFrameworkListenerRegistration() {
        try {
            var field = com.github.stefvanschie.inventoryframework.gui.type.util.Gui.class
                    .getDeclaredField("hasRegisteredListeners");
            field.setAccessible(true);
            field.setBoolean(null, false);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("could not reset InventoryFramework listener registration", e);
        }
    }

    private static int findShieldSlot(org.bukkit.inventory.Inventory top) {
        for (int i = 0; i < top.getSize(); i++) {
            var stack = top.getItem(i);
            if (stack != null && stack.getType() == org.bukkit.Material.SHIELD) return i;
        }
        throw new AssertionError("shield not found in editor top inventory");
    }

    @Test
    void participantOpensMarketInMockBukkit() {
        GuiService gui = harness.gui;
        harness.service.join(harness.player);

        assertTrue(gui.openMarket(harness.player));
        // The market is a chest GUI, not the player's own inventory.
        assertFalse(harness.player.getOpenInventory().getTopInventory()
                .equals(harness.player.getInventory()));
    }

    @Test
    void editorFreezesThePlayersOwnInventory() {
        GuiService gui = harness.gui;
        harness.service.join(harness.player);

        assertTrue(gui.openLoadout(harness.player));

        // Six-row editor: raw slot 54 is the first bottom-inventory slot. Moving real items
        // into the staged top (or staged items out) must be impossible while it is open.
        var view = harness.player.getOpenInventory();
        var bottomClick = harness.player.simulateInventoryClick(
                view, org.bukkit.event.inventory.ClickType.LEFT, 54);
        assertTrue(bottomClick.isCancelled());
    }
}
