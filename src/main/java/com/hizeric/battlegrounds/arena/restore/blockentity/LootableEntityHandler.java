package com.hizeric.battlegrounds.arena.restore.blockentity;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.loot.LootTable;
import org.bukkit.loot.Lootable;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Loot table and seed of any lootable block entity (chests, barrels, decorated pots, suspicious
 * sand...). An unopened loot chest is restored as an unopened loot chest rather than as an empty
 * one, so the loot rolls again every round.
 */
public final class LootableEntityHandler implements BlockEntityHandler {

    @Override
    public String id() {
        return "loot";
    }

    @Override
    public boolean supports(BlockState state) {
        return state instanceof Lootable;
    }

    @Override
    public void write(BlockState state, DataOutputStream out) throws IOException {
        Lootable lootable = (Lootable) state;
        LootTable table = lootable.hasLootTable() ? lootable.getLootTable() : null;
        out.writeBoolean(table != null);
        if (table != null) {
            out.writeUTF(table.getKey().toString());
            out.writeLong(lootable.getSeed());
        }
    }

    @Override
    public boolean matches(BlockState live, DataInputStream in) throws IOException {
        Lootable lootable = (Lootable) live;
        boolean expectedLoot = in.readBoolean();
        String key = expectedLoot ? in.readUTF() : "";
        long seed = expectedLoot ? in.readLong() : 0L;
        LootTable table = lootable.hasLootTable() ? lootable.getLootTable() : null;
        if (expectedLoot != (table != null)) return false;
        return table == null || (table.getKey().toString().equals(key) && lootable.getSeed() == seed);
    }

    @Override
    public boolean apply(BlockState live, DataInputStream in) throws IOException {
        Lootable lootable = (Lootable) live;
        boolean loot = in.readBoolean();
        String key = loot ? in.readUTF() : "";
        long seed = loot ? in.readLong() : 0L;
        LootTable table = null;
        if (loot) {
            NamespacedKey namespaced = NamespacedKey.fromString(key);
            table = namespaced == null ? null : Bukkit.getLootTable(namespaced);
        }
        if (table != null) lootable.setLootTable(table, seed);
        else lootable.clearLootTable();
        return true;
    }
}
