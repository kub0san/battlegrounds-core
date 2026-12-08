package com.hizeric.battlegrounds.gui.loadout;

import com.github.stefvanschie.inventoryframework.adventuresupport.ComponentHolder;
import com.github.stefvanschie.inventoryframework.gui.GuiItem;
import com.github.stefvanschie.inventoryframework.gui.type.ChestGui;
import com.github.stefvanschie.inventoryframework.pane.StaticPane;
import com.github.stefvanschie.inventoryframework.pane.util.Slot;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.gui.common.GuiItems;
import com.hizeric.battlegrounds.gui.common.GuiProtection;
import com.hizeric.battlegrounds.kit.KitDefinition;
import com.hizeric.battlegrounds.loadout.LoadoutService.Loadout;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Optional;

/**
 * Staged loadout editor. Opening copies the authoritative loadout into the screen; the
 * authoritative state does not change while editing. Save commits only a staged result that
 * conserves every item (see {@code LoadoutService.commitIfConserved}); closing without saving
 * discards. Either way the close handler reapplies the authoritative loadout and clears the
 * cursor, so staged items can never leak into the player's real inventory.
 *
 * <p>Layout (6 rows): rows 0-3 storage 0-35; row 4 armor (FEET..HEAD at x=1..4) and offhand
 * (x=6); row 5 footer Save (x=2) / Discard (x=6).</p>
 */
public final class LoadoutEditorMenu {

    private static final int ROWS = 6;
    private static final int ARMOR_ROW = 4;
    private static final int FOOTER_ROW = 5;
    private static final int SAVE_X = 2;
    private static final int DISCARD_X = 6;
    private static final int OFFHAND_X = 6;

    private final GuiService gui;
    private final Player player;
    private ChestGui chest;
    private boolean committed;

    public LoadoutEditorMenu(GuiService gui, Player player) {
        this.gui = gui;
        this.player = player;
    }

    public void show() {
        Optional<Loadout> snapshot = gui.loadouts().snapshot(player.getUniqueId());
        if (snapshot.isEmpty()) {
            GuiService.message(player, "<red>You have no round loadout right now.");
            return;
        }
        long menuToken = gui.register(player);
        Loadout staged = snapshot.get();

        chest = new ChestGui(ROWS, ComponentHolder.of(
                MiniMessage.miniMessage().deserialize("<dark_aqua>Loadout Editor")), gui.plugin());
        StaticPane pane = new StaticPane(9, ROWS);

        ItemStack[] storage = staged.storage();
        for (int slot = 0; slot < KitDefinition.STORAGE_SIZE; slot++) {
            if (storage[slot] != null) {
                pane.addItem(new GuiItem(storage[slot].clone(), gui.plugin()), slot % 9, slot / 9);
            }
        }
        ItemStack[] armor = staged.armor();
        for (int i = 0; i < KitDefinition.ARMOR_SIZE; i++) {
            if (armor[i] != null) {
                pane.addItem(new GuiItem(armor[i].clone(), gui.plugin()), 1 + i, ARMOR_ROW);
            }
        }
        if (staged.offhand() != null) {
            pane.addItem(new GuiItem(staged.offhand().clone(), gui.plugin()), OFFHAND_X, ARMOR_ROW);
        }
        // Non-editable filler so the armor/offhand row reads as a labelled equipment strip.
        pane.addItem(new GuiItem(GuiItems.named(Material.GRAY_STAINED_GLASS_PANE,
                "<gray>Armor"), gui.plugin()), 0, ARMOR_ROW);
        pane.addItem(new GuiItem(GuiItems.named(Material.GRAY_STAINED_GLASS_PANE,
                "<gray>Offhand"), gui.plugin()), 5, ARMOR_ROW);

        pane.addItem(new GuiItem(GuiItems.named(Material.LIME_WOOL, "<green>Save Loadout"),
                event -> onSave(), gui.plugin()), SAVE_X, FOOTER_ROW);
        pane.addItem(new GuiItem(GuiItems.named(Material.RED_WOOL, "<red>Discard"),
                event -> onDiscard(), gui.plugin()), DISCARD_X, FOOTER_ROW);

        GuiProtection.editable(chest, () -> gui.eligible(player), LoadoutEditorMenu::isEditable, ROWS * 9);
        chest.setOnClose(event -> onClose(menuToken));
        chest.addPane(Slot.fromXY(0, 0), pane);
        chest.show(player);
    }

    static boolean isEditable(int rawSlot) {
        if (rawSlot >= 0 && rawSlot < 36) return true;
        int rowStart = ARMOR_ROW * 9;
        return rawSlot >= rowStart + 1 && rawSlot <= rowStart + 4
                || rawSlot == rowStart + OFFHAND_X;
    }

    private void onSave() {
        if (!gui.eligible(player)) {
            player.closeInventory();
            return;
        }
        Loadout staged = readStaged(chest.getInventory());
        if (gui.loadouts().commitIfConserved(player.getUniqueId(), staged)) {
            committed = true;
            clearCursor();
            gui.loadouts().applyTo(player);
            GuiService.message(player, "<green>Loadout saved.");
        } else {
            GuiService.message(player, "<red>That loadout is not valid (items changed); discarded.");
        }
        player.closeInventory();
    }

    private void onDiscard() {
        GuiService.message(player, "<yellow>Loadout changes discarded.");
        player.closeInventory();
    }

    private void onClose(long menuToken) {
        gui.unregister(player, menuToken);
        clearCursor();
        // Discard-or-confirm: the authoritative state always wins on close, which also
        // wipes anything staged that was moved toward the player's real inventory.
        gui.loadouts().applyTo(player);
    }

    private void clearCursor() {
        try {
            player.setItemOnCursor(null);
        } catch (RuntimeException ignored) {
            // applyTo in onClose overwrites inventory contents regardless
        }
    }

    private Loadout readStaged(Inventory inventory) {
        ItemStack[] storage = new ItemStack[KitDefinition.STORAGE_SIZE];
        for (int slot = 0; slot < storage.length; slot++) {
            storage[slot] = present(inventory.getItem(slot));
        }
        ItemStack[] armor = new ItemStack[KitDefinition.ARMOR_SIZE];
        int rowStart = ARMOR_ROW * 9;
        for (int i = 0; i < armor.length; i++) {
            armor[i] = present(inventory.getItem(rowStart + 1 + i));
        }
        ItemStack offhand = present(inventory.getItem(rowStart + OFFHAND_X));
        return new Loadout(storage, armor, offhand);
    }

    private static ItemStack present(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return null;
        return stack.clone();
    }
}
