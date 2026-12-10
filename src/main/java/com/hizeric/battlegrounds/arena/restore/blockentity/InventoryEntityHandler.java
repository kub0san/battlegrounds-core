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
 * tables are handled separately by {@link LootableEntityHandler}.
 */
public final class InventoryEntityHandler implements BlockEntityHandler {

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
        byte[] items = ItemStack.serializeItemsAsBytes(holder.getSnapshotInventory().getContents());
        out.writeInt(items.length);
        out.write(items);
    }

    private static ItemStack[] read(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available()) throw new IOException("bad inventory payload length " + length);
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return ItemStack.deserializeItemsFromBytes(bytes);
    }

    @Override
    public boolean matches(BlockState live, DataInputStream in) throws IOException {
        ItemStack[] expected = read(in);
        ItemStack[] actual = ((TileStateInventoryHolder) live).getSnapshotInventory().getContents();
        int slots = Math.max(actual.length, expected.length);
        for (int i = 0; i < slots; i++) {
            ItemStack a = i < actual.length ? actual[i] : null;
            ItemStack e = i < expected.length ? expected[i] : null;
            if (!sameItem(a, e)) return false;
        }
        return true;
    }

    static boolean sameItem(ItemStack a, ItemStack e) {
        boolean aEmpty = a == null || a.isEmpty();
        boolean eEmpty = e == null || e.isEmpty();
        if (aEmpty || eEmpty) return aEmpty == eEmpty;
        return a.equals(e);
    }

    @Override
    public boolean apply(BlockState live, DataInputStream in) throws IOException {
        ItemStack[] expected = read(in);
        Inventory inventory = ((TileStateInventoryHolder) live).getSnapshotInventory();
        ItemStack[] fitted = new ItemStack[inventory.getSize()];
        System.arraycopy(expected, 0, fitted, 0, Math.min(fitted.length, expected.length));
        inventory.setContents(fitted);
        return true;
    }

    // ------------------------------------------------------------------ legacy (format v2)

    /**
     * Reads a pre-split (format v2) inventory payload: {@code boolean loot | UTF key | long seed |
     * int itemBytes | items}. The loot fields were folded into the inventory handler back then;
     * they are compared/applied here so v2 snapshots restore identically to v3 ones.
     */
    private record LegacyParsed(boolean loot, String lootKey, long seed, ItemStack[] items) {
    }

    private static LegacyParsed readLegacy(DataInputStream in) throws IOException {
        boolean loot = in.readBoolean();
        String key = "";
        long seed = 0L;
        if (loot) {
            key = in.readUTF();
            seed = in.readLong();
        }
        return new LegacyParsed(loot, key, seed, read(in));
    }

    static boolean matchesLegacy(BlockState live, DataInputStream in) throws IOException {
        LegacyParsed expected = readLegacy(in);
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
        ItemStack[] actual = ((TileStateInventoryHolder) live).getSnapshotInventory().getContents();
        int slots = Math.max(actual.length, expected.items().length);
        for (int i = 0; i < slots; i++) {
            ItemStack a = i < actual.length ? actual[i] : null;
            ItemStack e = i < expected.items().length ? expected.items()[i] : null;
            if (!sameItem(a, e)) return false;
        }
        return true;
    }

    static boolean applyLegacy(BlockState live, DataInputStream in) throws IOException {
        LegacyParsed expected = readLegacy(in);
        if (live instanceof Lootable lootable) {
            LootTable table = null;
            if (expected.loot()) {
                NamespacedKey key = NamespacedKey.fromString(expected.lootKey());
                table = key == null ? null : Bukkit.getLootTable(key);
            }
            if (table != null) lootable.setLootTable(table, expected.seed());
            else lootable.clearLootTable();
        }
        Inventory inventory = ((TileStateInventoryHolder) live).getSnapshotInventory();
        ItemStack[] fitted = new ItemStack[inventory.getSize()];
        System.arraycopy(expected.items(), 0, fitted, 0,
                Math.min(fitted.length, expected.items().length));
        inventory.setContents(fitted);
        return true;
    }
}
