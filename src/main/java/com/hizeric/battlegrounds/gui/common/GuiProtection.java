package com.hizeric.battlegrounds.gui.common;

import com.github.stefvanschie.inventoryframework.gui.type.ChestGui;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;

import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;

/**
 * Click/drag protection for battlegrounds GUIs, adapted from pvp-core's GuiGuard shapes.
 * Eligibility is re-checked on every click; ineligible players are cancelled and closed.
 * Note IF dispatch order (global → top/bottom → GuiItem handlers): cancelling stops the
 * vanilla inventory action, never a button handler, so handlers re-check eligibility too.
 */
public final class GuiProtection {

    private GuiProtection() {
    }

    /**
     * Buttons-only screen: nothing moves in or out; drags into the screen and cross-inventory
     * click actions are cancelled globally. Tradeoff documented inline.
     */
    public static void readOnly(ChestGui chest, BooleanSupplier eligible, int rows) {
        int size = rows * 9;
        chest.setOnGlobalClick(event -> {
            if (!(event.getWhoClicked() instanceof Player player)) {
                event.setCancelled(true);
                return;
            }
            if (!eligible.getAsBoolean()) {
                event.setCancelled(true);
                player.closeInventory();
                return;
            }
            InventoryAction action = event.getAction();
            // Both actions are cross-inventory by definition (MOVE_TO_OTHER_INVENTORY moves
            // bottom→top or top→bottom; COLLECT_TO_CURSOR pulls matching items from both).
            // They are cancelled globally to guarantee nothing enters or leaves the screen.
            // Tradeoff: the player cannot shift-click or double-click within their own inventory
            // while this menu is open. Acceptable for short-lived read-only screens.
            if (action == InventoryAction.MOVE_TO_OTHER_INVENTORY
                    || action == InventoryAction.COLLECT_TO_CURSOR) {
                event.setCancelled(true);
            }
        });
        chest.setOnTopClick(event -> event.setCancelled(true));
        chest.setOnGlobalDrag(event -> {
            for (int raw : event.getRawSlots()) {
                if (raw >= 0 && raw < size) {
                    event.setCancelled(true);
                    return;
                }
            }
        });
    }

    /**
     * Staged editor screen: only editable top slots accept vanilla movement. The player's own
     * (bottom) inventory is frozen for the duration — any click or drag touching it is cancelled,
     * so real items can never be moved into the staged top inventory (and lost on discard) or
     * staged items moved out. Collect-to-cursor, number-key swaps into the screen, shift-clicks
     * from the player's inventory into the screen, and drags touching non-editable screen slots
     * are all cancelled. Cancels all cross-inventory movement (shift-click, double-click collect,
     * Q-drop, F-swap) in addition to bottom-inventory clicks. The cursor may only hold items that
     * originated in the top staging area; callers must guard against committing with a non-empty cursor.
     */
    public static void editable(ChestGui chest, BooleanSupplier eligible,
                                IntPredicate editableSlot, int topSize) {
        chest.setOnGlobalClick(event -> {
            if (!(event.getWhoClicked() instanceof Player player)) {
                event.setCancelled(true);
                return;
            }
            if (!eligible.getAsBoolean()) {
                event.setCancelled(true);
                player.closeInventory();
                return;
            }
            InventoryAction action = event.getAction();

            // Actions that move items outside the staging area regardless of raw slot:
            //  - COLLECT_TO_CURSOR   pulls matching items from both inventories onto the cursor
            //  - DROP_*_CURSOR       Q while holding an item (rawSlot is -999)
            //  - MOVE_TO_OTHER_INVENTORY (shift-click) crosses between top and bottom
            switch (action) {
                case COLLECT_TO_CURSOR,
                     DROP_ONE_CURSOR, DROP_ALL_CURSOR,
                     MOVE_TO_OTHER_INVENTORY -> {
                    event.setCancelled(true);
                    return;
                }
                default -> { }
            }
            // F-swap swaps the real offhand into the hovered slot. There is no SWAP_OFFHAND
            // InventoryAction constant in Paper 1.21.11/26.3, so match the ClickType (and the
            // action name, in case a future Paper adds the constant).
            if (event.getClick() == ClickType.SWAP_OFFHAND
                    || action.name().equals("SWAP_OFFHAND")) {
                event.setCancelled(true);
                return;
            }

            int raw = event.getRawSlot();
            // Anything not inside the top inventory (bottom inventory, outside click) is off-limits.
            if (raw < 0 || raw >= topSize) {
                event.setCancelled(true);
                return;
            }

            // Slot-targeted actions that remove a staged item: Q-drop and number-key hotbar swap.
            switch (action) {
                case DROP_ONE_SLOT, DROP_ALL_SLOT, HOTBAR_SWAP -> {
                    event.setCancelled(true);
                    return;
                }
                default -> { }
            }
            // HOTBAR_MOVE_AND_READD is deprecated/removed in newer Paper APIs; match by name.
            if (action.name().equals("HOTBAR_MOVE_AND_READD")) {
                event.setCancelled(true);
            }
        });
        chest.setOnTopClick(event -> {
            if (!editableSlot.test(event.getRawSlot())) event.setCancelled(true);
        });
        chest.setOnGlobalDrag(event -> {
            for (int raw : event.getRawSlots()) {
                if (raw >= topSize || (raw >= 0 && raw < topSize && !editableSlot.test(raw))) {
                    event.setCancelled(true);
                    return;
                }
            }
        });
    }
}
