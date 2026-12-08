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
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.loadout.PurchasedEquipment;
import com.hizeric.battlegrounds.loadout.RoundPlayerState;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Staged editor for *purchased durable equipment only*. The immutable base kit is never shown
 * here, and consumables appear only as read-only counts — so saving, discarding or closing can
 * never move base-kit items or replenish consumables. Save commits only a staged arrangement
 * that conserves exactly the owned purchased durables (legal slots enforced); close without
 * saving discards and reapplies the authoritative composition.
 *
 * <p>Layout (6 rows): rows 0-3 purchased storage arrangement; row 4 purchased armor (x=1..4)
 * and offhand (x=6); row 5 footer Save (x=2), consumable counts (x=4), Discard (x=6).</p>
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

    public LoadoutEditorMenu(GuiService gui, Player player) {
        this.gui = gui;
        this.player = player;
    }

    public void show() {
        gui.loadouts().reconcileConsumables(player);
        Optional<RoundPlayerState> snapshot = gui.loadouts().snapshotState(player.getUniqueId());
        if (snapshot.isEmpty()) {
            GuiService.message(player, "<red>You have no round loadout right now.");
            return;
        }
        long menuToken = gui.register(player);
        PurchasedEquipment purchased = snapshot.get().purchased();

        chest = new ChestGui(ROWS, ComponentHolder.of(
                MiniMessage.miniMessage().deserialize("<dark_aqua>Loadout Editor")), gui.plugin());
        StaticPane pane = new StaticPane(9, ROWS);

        ItemStack[] storage = purchased.arrangementStorage();
        for (int slot = 0; slot < KitDefinition.STORAGE_SIZE; slot++) {
            if (storage[slot] != null) {
                pane.addItem(new GuiItem(storage[slot].clone(), gui.plugin()), slot % 9, slot / 9);
            }
        }
        ItemStack[] armor = purchased.arrangementArmor();
        for (int i = 0; i < KitDefinition.ARMOR_SIZE; i++) {
            if (armor[i] != null) {
                pane.addItem(new GuiItem(armor[i].clone(), gui.plugin()), 1 + i, ARMOR_ROW);
            }
        }
        if (purchased.arrangementOffhand() != null) {
            pane.addItem(new GuiItem(purchased.arrangementOffhand().clone(), gui.plugin()),
                    OFFHAND_X, ARMOR_ROW);
        }
        pane.addItem(new GuiItem(GuiItems.named(Material.GRAY_STAINED_GLASS_PANE,
                "<gray>Armor"), gui.plugin()), 0, ARMOR_ROW);
        pane.addItem(new GuiItem(GuiItems.named(Material.GRAY_STAINED_GLASS_PANE,
                "<gray>Offhand"), gui.plugin()), 5, ARMOR_ROW);
        pane.addItem(new GuiItem(GuiItems.named(Material.PAPER, "<gray>Consumables",
                consumableLore(snapshot.get())), gui.plugin()), 4, FOOTER_ROW);

        pane.addItem(new GuiItem(GuiItems.named(Material.LIME_WOOL, "<green>Save Loadout"),
                event -> onSave(), gui.plugin()), SAVE_X, FOOTER_ROW);
        pane.addItem(new GuiItem(GuiItems.named(Material.RED_WOOL, "<red>Discard"),
                event -> onDiscard(), gui.plugin()), DISCARD_X, FOOTER_ROW);

        GuiProtection.editable(chest, () -> gui.eligible(player), LoadoutEditorMenu::isEditable, ROWS * 9);
        chest.setOnClose(event -> onClose(menuToken));
        chest.addPane(Slot.fromXY(0, 0), pane);
        chest.show(player);
    }

    private static List<String> consumableLore(RoundPlayerState state) {
        Map<ItemStack, Integer> combined = new java.util.HashMap<>();
        state.baseKit().consumableCounts().forEach((k, v) ->
                LoadoutService.addConsumable(combined, k, v));
        state.purchased().consumableCounts().forEach((k, v) ->
                LoadoutService.addConsumable(combined, k, v));
        List<String> lore = new ArrayList<>();
        combined.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(
                        java.util.Comparator.comparing(s -> s.getType().name())))
                .limit(6)
                .forEach(e -> lore.add("<gray>" + e.getKey().getType().name().toLowerCase()
                        .replace('_', ' ') + " <white>×" + e.getValue()));
        if (combined.size() > 6) lore.add("<gray>+" + (combined.size() - 6) + " more");
        if (lore.isEmpty()) lore.add("<gray>None carried");
        return lore;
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
        Inventory top = chest.getInventory();
        ItemStack[] storage = new ItemStack[KitDefinition.STORAGE_SIZE];
        for (int slot = 0; slot < storage.length; slot++) storage[slot] = present(top.getItem(slot));
        ItemStack[] armor = new ItemStack[KitDefinition.ARMOR_SIZE];
        int rowStart = ARMOR_ROW * 9;
        for (int i = 0; i < armor.length; i++) armor[i] = present(top.getItem(rowStart + 1 + i));
        ItemStack offhand = present(top.getItem(rowStart + OFFHAND_X));

        if (gui.loadouts().commitArrangement(player.getUniqueId(), storage, armor, offhand)) {
            // Reconcile before dropping the cursor: anything held there still counts as owned.
            gui.loadouts().reconcileConsumables(player);
            clearCursor();
            gui.loadouts().applyTo(player);
            GuiService.message(player, "<green>Loadout saved.");
        } else {
            GuiService.message(player, "<red>That arrangement is not valid (items changed or do not fit); discarded.");
        }
        player.closeInventory();
    }

    private void onDiscard() {
        GuiService.message(player, "<yellow>Loadout changes discarded.");
        player.closeInventory();
    }

    private void onClose(long menuToken) {
        gui.unregister(player, menuToken);
        // Reconciling first keeps cursor-held consumables in the count; then the cursor is
        // cleared and the authoritative composition re-places everything exactly once.
        gui.loadouts().reconcileConsumables(player);
        clearCursor();
        gui.loadouts().applyTo(player);
    }

    private void clearCursor() {
        try {
            player.setItemOnCursor(null);
        } catch (RuntimeException ignored) {
            // applyTo in onClose overwrites inventory contents regardless
        }
    }

    private static ItemStack present(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return null;
        return stack.clone();
    }
}
