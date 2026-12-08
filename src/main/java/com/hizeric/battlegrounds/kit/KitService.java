package com.hizeric.battlegrounds.kit;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.loadout.BaseKitAssignment;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Builds fresh immutable base-kit assignments from the configured fixed kit definition. */
public final class KitService {

    private final Supplier<PluginSettings> settings;

    public KitService(Supplier<PluginSettings> settings) {
        this.settings = settings;
    }

    /**
     * A new assignment for the configured FFA kit: durable template stacks keep their slots;
     * consumable-material stacks become consumable counts (their template amounts).
     */
    public BaseKitAssignment freshBaseKit() {
        PluginSettings current = settings.get();
        KitDefinition kit = current.kit();
        Set<org.bukkit.Material> consumables = current.consumables();
        Map<ItemStack, Integer> counts = new HashMap<>();
        ItemStack[] storage = kit.storageTemplate();
        ItemStack[] armor = kit.armorTemplate();
        ItemStack offhand = kit.offhandTemplate();

        for (int i = 0; i < storage.length; i++) {
            if (storage[i] != null && LoadoutService.isCountedMaterial(consumables, storage[i].getType())) {
                LoadoutService.addConsumable(counts, storage[i], storage[i].getAmount());
                storage[i] = null;
            }
        }
        for (int i = 0; i < armor.length; i++) {
            if (armor[i] != null && LoadoutService.isCountedMaterial(consumables, armor[i].getType())) {
                LoadoutService.addConsumable(counts, armor[i], armor[i].getAmount());
                armor[i] = null;
            }
        }
        if (offhand != null && LoadoutService.isCountedMaterial(consumables, offhand.getType())) {
            LoadoutService.addConsumable(counts, offhand, offhand.getAmount());
            offhand = null;
        }
        return new BaseKitAssignment("ffa", storage, armor, offhand, counts);
    }
}
