package com.hizeric.battlegrounds.gui.loadout;

import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.round.RoundTestHarness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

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
