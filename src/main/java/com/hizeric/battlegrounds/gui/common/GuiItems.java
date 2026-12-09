package com.hizeric.battlegrounds.gui.common;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/** Small rendering helpers shared by the menus. Names/lore are MiniMessage, like the rest of the plugin. */
public final class GuiItems {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private GuiItems() {
    }

    public static ItemStack named(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            applyMeta(meta, name, lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static ItemStack named(Material material, String name) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (name != null) meta.displayName(MINI.deserialize(name));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Clone with display name/lore applied and vanilla stat noise hidden (source is never mutated). */
    public static ItemStack display(ItemStack source, String name, List<String> lore) {
        ItemStack stack = source.clone();
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS,
                    ItemFlag.HIDE_UNBREAKABLE);
            applyMeta(meta, name, lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static void applyMeta(ItemMeta meta, String name, List<String> lore) {
        if (name != null) meta.displayName(MINI.deserialize(name));
        if (lore != null && !lore.isEmpty()) {
            List<Component> lines = new ArrayList<>(lore.size());
            for (String line : lore) lines.add(MINI.deserialize(line));
            meta.lore(lines);
        }
    }
}
