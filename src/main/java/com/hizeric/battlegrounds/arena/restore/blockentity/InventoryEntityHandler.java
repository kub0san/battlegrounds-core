package com.hizeric.battlegrounds.arena.restore.blockentity;

import io.papermc.paper.block.TileStateInventoryHolder;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.bukkit.loot.Lootable;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Chests, barrels, shulker boxes, hoppers, furnaces, brewing stands, crafters, lecterns, jukeboxes,
 * decorated pots, chiseled bookshelves: anything exposing a tile-state snapshot inventory. Loot
 * tables are part of the state, so an unopened loot chest is restored as an unopened loot chest
 * (same table, same seed) rather than as an empty one.
 */
public final class InventoryEntityHandler implements BlockEntityHandler {

    private record Parsed(boolean loot, String lootKey, long seed, ItemStack[] items) {
    }

    @Override
    public String id() {
        return "inventory";
    }

    @Override
    public boolean supports(BlockState state) {
        return state instanceof TileStateInventoryHolder;
    }

    @Override
    public void write(BlockState state, DataOutputStream out) throws IOException {
        TileStateInventoryHolder holder = (TileStateInventoryHolder) state;
        boolean loot = false;
        String key = "";
        long seed = 0L;
        if (state instanceof Lootable lootable && lootable.hasLootTable()) {
            LootTable table = lootable.getLootTable();
            if (table != null) {
                loot = true;
                key = table.getKey().toString();
                seed = lootable.getSeed();
            }
        }
        out.writeBoolean(loot);
        if (loot) {
            out.writeUTF(key);
            out.writeLong(seed);
        }
        byte[] items = ItemStack.serializeItemsAsBytes(holder.getSnapshotInventory().getContents());
        out.writeInt(items.length);
        out.write(items);
    }

    private static Parsed read(DataInputStream in) throws IOException {
        boolean loot = in.readBoolean();
        String key = "";
        long seed = 0L;
        if (loot) {
            key = in.readUTF();
            seed = in.readLong();
        }
        int length = in.readInt();
        if (length < 0 || length > in.available()) throw new IOException("bad inventory payload length " + length);
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new Parsed(loot, key, seed, ItemStack.deserializeItemsFromBytes(bytes));
    }

    @Override
    public boolean matches(BlockState live, DataInputStream in) throws IOException {
        Parsed expected = read(in);
        TileStateInventoryHolder holder = (TileStateInventoryHolder) live;

        boolean liveLoot = false;
        String liveKey = "";
        long liveSeed = 0L;
        if (live instanceof Lootable lootable && lootable.hasLootTable()) {
            LootTable table = lootable.getLootTable();
            if (table != null) {
                liveLoot = true;
                liveKey = table.getKey().toString();
                liveSeed = lootable.getSeed();
            }
        }
        if (expected.loot() != liveLoot) return false;
        if (liveLoot && (!expected.lootKey().equals(liveKey) || expected.seed() != liveSeed)) return false;

        ItemStack[] actual = holder.getSnapshotInventory().getContents();
        int slots = Math.max(actual.length, expected.items().length);
        for (int i = 0; i < slots; i++) {
            ItemStack a = i < actual.length ? actual[i] : null;
            ItemStack e = i < expected.items().length ? expected.items()[i] : null;
            boolean aEmpty = a == null || a.isEmpty();
            boolean eEmpty = e == null || e.isEmpty();
            if (aEmpty != eEmpty) return false;
            if (!aEmpty && !a.equals(e)) return false;
        }
        return true;
    }

    @Override
    public boolean apply(BlockState live, DataInputStream in) throws IOException {
        Parsed expected = read(in);
        TileStateInventoryHolder holder = (TileStateInventoryHolder) live;

        if (live instanceof Lootable lootable) {
            if (expected.loot()) {
                NamespacedKey key = NamespacedKey.fromString(expected.lootKey());
                LootTable table = key == null ? null : Bukkit.getLootTable(key);
                if (table != null) lootable.setLootTable(table, expected.seed());
                else lootable.clearLootTable();
            } else {
                lootable.clearLootTable();
            }
        }
        Inventory inventory = holder.getSnapshotInventory();
        ItemStack[] fitted = new ItemStack[inventory.getSize()];
        System.arraycopy(expected.items(), 0, fitted, 0, Math.min(fitted.length, expected.items().length));
        inventory.setContents(fitted);
        return true;
    }
}
