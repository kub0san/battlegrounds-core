package com.hizeric.battlegrounds.gui.common;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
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
            if (name != null) meta.displayName(MINI.deserialize(name));
            if (lore != null && !lore.isEmpty()) {
                List<net.kyori.adventure.text.Component> lines = new ArrayList<>();
                for (String line : lore) lines.add(MINI.deserialize(line));
                meta.lore(lines);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static ItemStack named(Material material, String name) {
        return named(material, name, List.of());
    }

    /** Clone with display name/lore applied (the source stack is never mutated). */
    public static ItemStack display(ItemStack source, String name, List<String> lore) {
        ItemStack stack = source.clone();
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (name != null) meta.displayName(MINI.deserialize(name));
            if (lore != null && !lore.isEmpty()) {
                List<net.kyori.adventure.text.Component> lines = new ArrayList<>();
                for (String line : lore) lines.add(MINI.deserialize(line));
                meta.lore(lines);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
