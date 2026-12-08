package com.hizeric.battlegrounds.gui.common;

import com.github.stefvanschie.inventoryframework.gui.type.ChestGui;
import org.bukkit.entity.Player;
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

    /** Buttons-only screen: nothing moves in or out, drags into the screen are cancelled. */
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
     * are all cancelled.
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
            if (action == InventoryAction.COLLECT_TO_CURSOR) {
                event.setCancelled(true);
                return;
            }
            int raw = event.getRawSlot();
            if (raw >= topSize) {
                // Bottom inventory is read-only while staging: nothing enters or leaves it.
                event.setCancelled(true);
                return;
            }
            // HOTBAR_MOVE_AND_READD is deprecated/removed in newer Paper APIs; match by name.
            if (raw >= 0 && raw < topSize
                    && (action == InventoryAction.HOTBAR_SWAP
                    || action.name().equals("HOTBAR_MOVE_AND_READD"))) {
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
