package com.hizeric.battlegrounds.arena.restore.blockentity;

import org.bukkit.block.BlockState;
import org.bukkit.block.BrushableBlock;
import org.bukkit.inventory.ItemStack;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** The hidden item inside suspicious sand and gravel. Its loot table is handled by the loot handler. */
public final class BrushableEntityHandler implements BlockEntityHandler {

    @Override
    public String id() {
        return "brushable";
    }

    @Override
    public boolean supports(BlockState state) {
        return state instanceof BrushableBlock;
    }

    @Override
    public void write(BlockState state, DataOutputStream out) throws IOException {
        ItemStack item = ((BrushableBlock) state).getItem();
        boolean present = item != null && !item.isEmpty();
        out.writeBoolean(present);
        if (present) {
            byte[] bytes = item.serializeAsBytes();
            out.writeInt(bytes.length);
            out.write(bytes);
        }
    }

    private static ItemStack read(DataInputStream in) throws IOException {
        if (!in.readBoolean()) return null;
        int length = in.readInt();
        if (length < 0 || length > in.available()) throw new IOException("bad brushable item length " + length);
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return ItemStack.deserializeBytes(bytes);
    }

    @Override
    public boolean matches(BlockState live, DataInputStream in) throws IOException {
        return InventoryEntityHandler.sameItem(((BrushableBlock) live).getItem(), read(in));
    }

    @Override
    public boolean apply(BlockState live, DataInputStream in) throws IOException {
        ((BrushableBlock) live).setItem(read(in));
        return true;
    }
}
