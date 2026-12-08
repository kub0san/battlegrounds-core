package com.hizeric.battlegrounds.loadout;

import com.hizeric.battlegrounds.kit.KitDefinition;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything a player bought this round: durable items held in an editable arrangement
 * (storage/armor/offhand slots) plus consumable counts. The arrangement *is* the owned
 * durable set — the editor may only rearrange these stacks (conservation is checked against
 * them), never create, delete or duplicate.
 */
public final class PurchasedEquipment {

    private final ItemStack[] arrangementStorage;
    private final ItemStack[] arrangementArmor;
    private ItemStack arrangementOffhand;
    private final Map<ItemStack, Integer> consumableCounts;

    public PurchasedEquipment(ItemStack[] arrangementStorage, ItemStack[] arrangementArmor,
                              ItemStack arrangementOffhand,
                              Map<ItemStack, Integer> consumableCounts) {
        this.arrangementStorage = LoadoutService.cloneArray(arrangementStorage, KitDefinition.STORAGE_SIZE);
        this.arrangementArmor = LoadoutService.cloneArray(arrangementArmor, KitDefinition.ARMOR_SIZE);
        this.arrangementOffhand = arrangementOffhand == null ? null : arrangementOffhand.clone();
        this.consumableCounts = new HashMap<>();
        if (consumableCounts != null) consumableCounts.forEach((k, v) -> {
            if (k != null && v != null && v > 0) this.consumableCounts.put(k.clone(), v);
        });
    }

    public static PurchasedEquipment empty() {
        return new PurchasedEquipment(new ItemStack[KitDefinition.STORAGE_SIZE],
                new ItemStack[KitDefinition.ARMOR_SIZE], null, Map.of());
    }

    public ItemStack[] arrangementStorage() {
        return arrangementStorage;
    }

    public ItemStack[] arrangementArmor() {
        return arrangementArmor;
    }

    public ItemStack arrangementOffhand() {
        return arrangementOffhand;
    }

    public void arrangementOffhand(ItemStack offhand) {
        this.arrangementOffhand = offhand == null ? null : offhand.clone();
    }

    public Map<ItemStack, Integer> consumableCounts() {
        return consumableCounts;
    }

    /** All owned durable stacks currently in the arrangement (live references). */
    public List<ItemStack> ownedDurables() {
        List<ItemStack> items = new ArrayList<>();
        for (ItemStack stack : arrangementStorage) if (stack != null) items.add(stack);
        for (ItemStack stack : arrangementArmor) if (stack != null) items.add(stack);
        if (arrangementOffhand != null) items.add(arrangementOffhand);
        return items;
    }

    public PurchasedEquipment copy() {
        return new PurchasedEquipment(arrangementStorage, arrangementArmor,
                arrangementOffhand, consumableCounts);
    }
}
