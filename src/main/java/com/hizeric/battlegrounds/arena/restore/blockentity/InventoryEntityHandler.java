package com.hizeric.battlegrounds.arena.restore.blockentity;

import io.papermc.paper.block.TileStateInventoryHolder;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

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
}
