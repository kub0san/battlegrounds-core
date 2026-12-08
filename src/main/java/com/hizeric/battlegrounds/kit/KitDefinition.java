package com.hizeric.battlegrounds.kit;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.logging.Logger;

/**
 * The one fixed FFA starting kit template. Immutable: constructor and accessors deep-clone, so
 * gameplay can never mutate the definition and two players never share a stack.
 *
 * <p>Config shape ({@code ffa.kit}): {@code storage} entries are {@code {material, amount, slot}}
 * with slot 0-35; {@code armor} entries are {@code {material, slot: FEET|LEGS|CHEST|HEAD}};
 * {@code offhand} holds at most one entry. Invalid entries are skipped with a warning.</p>
 */
public final class KitDefinition {

    public static final int STORAGE_SIZE = 36;
    public static final int ARMOR_SIZE = 4;

    private final ItemStack[] storage;
    private final ItemStack[] armor;
    private final ItemStack offhand;

    public KitDefinition(ItemStack[] storage, ItemStack[] armor, ItemStack offhand) {
        this.storage = cloneArray(storage, STORAGE_SIZE);
        this.armor = cloneArray(armor, ARMOR_SIZE);
        this.offhand = offhand == null ? null : offhand.clone();
    }

    public ItemStack[] storageTemplate() {
        return cloneArray(storage, STORAGE_SIZE);
    }

    public ItemStack[] armorTemplate() {
        return cloneArray(armor, ARMOR_SIZE);
    }

    public ItemStack offhandTemplate() {
        return offhand == null ? null : offhand.clone();
    }

    public static KitDefinition defaults() {
        ItemStack[] storage = new ItemStack[STORAGE_SIZE];
        storage[0] = new ItemStack(Material.IRON_SWORD);
        storage[1] = new ItemStack(Material.BOW);
        storage[2] = new ItemStack(Material.ARROW, 16);
        storage[3] = new ItemStack(Material.COOKED_BEEF, 4);
        ItemStack[] armor = new ItemStack[ARMOR_SIZE];
        armor[3] = new ItemStack(Material.IRON_HELMET);
        armor[2] = new ItemStack(Material.IRON_CHESTPLATE);
        return new KitDefinition(storage, armor, null);
    }

    public static KitDefinition from(FileConfiguration config, Logger logger) {
        ConfigurationSection kit = config.getConfigurationSection("ffa.kit");
        if (kit == null) return defaults();

        ItemStack[] storage = new ItemStack[STORAGE_SIZE];
        for (var entry : kit.getMapList("storage")) {
            int slot = intValue(entry.get("slot"), -1);
            if (slot < 0 || slot >= STORAGE_SIZE) {
                logger.warning("ffa.kit.storage entry has invalid slot " + entry.get("slot") + "; skipped");
                continue;
            }
            if (storage[slot] != null) {
                logger.warning("ffa.kit.storage slot " + slot + " is defined twice; keeping the first");
                continue;
            }
            ItemStack stack = stackOf(entry, logger, "ffa.kit.storage");
            if (stack != null) storage[slot] = stack;
        }

        ItemStack[] armor = new ItemStack[ARMOR_SIZE];
        for (var entry : kit.getMapList("armor")) {
            String slotName = String.valueOf(entry.get("slot"));
            int index = switch (slotName.toUpperCase(java.util.Locale.ROOT)) {
                case "FEET" -> 0;
                case "LEGS" -> 1;
                case "CHEST" -> 2;
                case "HEAD" -> 3;
                default -> -1;
            };
            if (index < 0) {
                logger.warning("ffa.kit.armor entry has invalid slot '" + slotName + "'; skipped");
                continue;
            }
            if (armor[index] != null) {
                logger.warning("ffa.kit.armor slot " + slotName + " is defined twice; keeping the first");
                continue;
            }
            ItemStack stack = stackOf(entry, logger, "ffa.kit.armor");
            if (stack != null && com.hizeric.battlegrounds.loadout.LoadoutService
                    .armorSlotFor(stack.getType()) != index) {
                logger.warning("ffa.kit.armor entry '" + stack.getType() + "' does not belong in slot "
                        + slotName + "; skipped");
                continue;
            }
            if (stack != null) armor[index] = stack;
        }

        ItemStack offhand = null;
        var offhandEntries = kit.getMapList("offhand");
        if (!offhandEntries.isEmpty()) {
            offhand = stackOf(offhandEntries.getFirst(), logger, "ffa.kit.offhand");
        }
        return new KitDefinition(storage, armor, offhand);
    }

    private static ItemStack stackOf(java.util.Map<?, ?> entry, Logger logger, String where) {
        Object materialName = entry.get("material");
        Material material = materialName == null ? null
                : Material.matchMaterial(String.valueOf(materialName).trim().toUpperCase(java.util.Locale.ROOT));
        if (material == null || !material.isItem()) {
            logger.warning(where + " entry has unknown/non-item material '" + materialName + "'; skipped");
            return null;
        }
        // Supplied-but-invalid amounts skip the entry (like the market parser); only a missing
        // amount defaults to 1. Oversized amounts clamp to the stack limit with a warning.
        int amount = entry.containsKey("amount") ? intValue(entry.get("amount"), -1) : 1;
        if (amount < 1) {
            logger.warning(where + " amount " + entry.get("amount") + " is invalid; entry skipped");
            return null;
        }
        int clamped = Math.min(material.getMaxStackSize(), amount);
        if (clamped != amount) {
            logger.warning(where + " amount " + amount + " is outside [1, "
                    + material.getMaxStackSize() + "]; using " + clamped);
        }
        return new ItemStack(material, clamped);
    }

    /** Strict like the market parser: finite, integral, in-range only; anything else falls back. */
    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            double numberValue = number.doubleValue();
            if (!Double.isFinite(numberValue) || numberValue != Math.floor(numberValue)
                    || numberValue < Integer.MIN_VALUE || numberValue > Integer.MAX_VALUE) {
                return fallback;
            }
            return (int) numberValue;
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static ItemStack[] cloneArray(ItemStack[] source, int size) {
        ItemStack[] result = new ItemStack[size];
        if (source == null) return result;
        for (int i = 0; i < Math.min(size, source.length); i++) {
            result[i] = source[i] == null ? null : source[i].clone();
        }
        return result;
    }

    @Override
    public String toString() {
        return "KitDefinition" + Arrays.toString(storage) + Arrays.toString(armor) + offhand;
    }
}
