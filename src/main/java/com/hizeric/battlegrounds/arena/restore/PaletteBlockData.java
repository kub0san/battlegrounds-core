package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

import java.util.List;

/**
 * A snapshot palette parsed once into Bukkit objects, so neither the diff workers nor the write
 * loop ever parse a state string. Built on the main thread, immutable afterwards and therefore
 * safe to share with worker threads.
 *
 * <p>A state is "stateless" when its block has no properties at all (stone, air, dirt...); for
 * those the material alone decides equality, which avoids materialising a {@code BlockData} per
 * compared cell.</p>
 */
public final class PaletteBlockData {

    public final BlockData[] data;
    public final Material[] materials;
    public final boolean[] stateless;

    private static volatile boolean[] specialMaterials;

    /** True for blocks that are block entities or points of interest. Computed once from material names. */
    public static boolean isSpecial(Material material) {
        boolean[] table = specialMaterials;
        if (table == null) {
            Material[] all = Material.values();
            table = new boolean[all.length];
            for (int i = 0; i < all.length; i++) {
                table[i] = all[i].isBlock() && WritePlanner.isPoiState(all[i].name());
            }
            specialMaterials = table;
        }
        return table[material.ordinal()];
    }

    private PaletteBlockData(BlockData[] data, Material[] materials, boolean[] stateless) {
        this.data = data;
        this.materials = materials;
        this.stateless = stateless;
    }

    /** @throws IllegalArgumentException when a palette state does not parse on this server */
    public static PaletteBlockData parse(ArenaSnapshot snapshot) {
        List<String> palette = snapshot.palette();
        BlockData[] data = new BlockData[palette.size()];
        Material[] materials = new Material[palette.size()];
        boolean[] stateless = new boolean[palette.size()];
        for (int i = 0; i < data.length; i++) {
            data[i] = Bukkit.createBlockData(palette.get(i));
            materials[i] = data[i].getMaterial();
            stateless[i] = data[i].getAsString().indexOf('[') < 0;
        }
        return new PaletteBlockData(data, materials, stateless);
    }
}
