package com.hizeric.battlegrounds.loadout;

import com.hizeric.battlegrounds.kit.KitDefinition;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;

/**
 * A player's assigned immutable base kit: durable template stacks in fixed slots plus the
 * remaining consumable counts for kit consumables (arrows/food from the template). The durable
 * slots never change after assignment; consumable counts only decrease via reconciliation.
 */
public final class BaseKitAssignment {

    private final String kitId;
    private final ItemStack[] storage;
    private final ItemStack[] armor;
    private ItemStack offhand;
    private final Map<ItemStack, Integer> consumableCounts;

    public BaseKitAssignment(String kitId, ItemStack[] storage, ItemStack[] armor,
                             ItemStack offhand, Map<ItemStack, Integer> consumableCounts) {
        this.kitId = kitId == null ? "ffa" : kitId;
        this.storage = LoadoutService.cloneArray(storage, KitDefinition.STORAGE_SIZE);
        this.armor = LoadoutService.cloneArray(armor, KitDefinition.ARMOR_SIZE);
        this.offhand = offhand == null ? null : offhand.clone();
        this.consumableCounts = new HashMap<>();
        if (consumableCounts != null) consumableCounts.forEach((k, v) -> {
            if (k != null && v != null && v > 0) this.consumableCounts.put(k.clone(), v);
        });
    }

    public String kitId() {
        return kitId;
    }

    /** Defensive copy: callers can never mutate the assigned durable template. */
    public ItemStack[] storage() {
        return LoadoutService.cloneArray(storage, KitDefinition.STORAGE_SIZE);
    }

    /** Defensive copy (see {@link #storage()}). */
    public ItemStack[] armor() {
        return LoadoutService.cloneArray(armor, KitDefinition.ARMOR_SIZE);
    }

    public ItemStack offhand() {
        return offhand == null ? null : offhand.clone();
    }

    /** Live mutable counts (amount-1 signature keys); mutated only by reconciliation. */
    public Map<ItemStack, Integer> consumableCounts() {
        return consumableCounts;
    }

    public BaseKitAssignment copy() {
        return new BaseKitAssignment(kitId, storage, armor, offhand, consumableCounts);
    }

    /** Syncs one durable template stack from live play (damage/meta) at its fixed slot. */
    void replaceDurable(int storageSlot, ItemStack stack) {
        if (storageSlot >= 0 && storageSlot < storage.length) {
            storage[storageSlot] = stack == null ? null : stack.clone();
        }
    }

    void replaceArmorDurable(int armorSlot, ItemStack stack) {
        if (armorSlot >= 0 && armorSlot < armor.length) {
            armor[armorSlot] = stack == null ? null : stack.clone();
        }
    }

    void replaceOffhandDurable(ItemStack stack) {
        offhand = stack == null ? null : stack.clone();
    }
}
