package com.hizeric.battlegrounds.loadout;

import com.hizeric.battlegrounds.kit.KitDefinition;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Authoritative round-owned loadouts, one per participant. The player's live Bukkit inventory
 * is only a cache of this state: it is overwritten on join, editor close/save and respawn, so
 * death drops, cursor leftovers and world pickups can neither duplicate nor destroy purchases.
 * Everything is discarded at round end. Main-thread only.
 */
public final class LoadoutService {

    /** One player's full equipment arrays (storage 0-35, armor FEET..HEAD, offhand). Deep-cloned. */
    public record Loadout(ItemStack[] storage, ItemStack[] armor, ItemStack offhand) {

        public Loadout {
            storage = cloneArray(storage, KitDefinition.STORAGE_SIZE);
            armor = cloneArray(armor, KitDefinition.ARMOR_SIZE);
            offhand = offhand == null ? null : offhand.clone();
        }

        public static Loadout empty() {
            return new Loadout(new ItemStack[KitDefinition.STORAGE_SIZE],
                    new ItemStack[KitDefinition.ARMOR_SIZE], null);
        }

        public Loadout copy() {
            return new Loadout(storage, armor, offhand);
        }

        public List<ItemStack> allItems() {
            List<ItemStack> items = new ArrayList<>();
            for (ItemStack stack : storage) if (stack != null) items.add(stack);
            for (ItemStack stack : armor) if (stack != null) items.add(stack);
            if (offhand != null) items.add(offhand);
            return items;
        }
    }

    private final Map<UUID, Loadout> loadouts = new HashMap<>();

    public void clearRound() {
        loadouts.clear();
    }

    public boolean has(UUID player) {
        return player != null && loadouts.containsKey(player);
    }

    /** Starts (or replaces) a player's authoritative loadout from a template. */
    public void start(UUID player, Loadout template) {
        if (player != null && template != null) loadouts.put(player, template.copy());
    }

    /** Deep copy for the loadout editor; mutating it never affects the authoritative state. */
    public Optional<Loadout> snapshot(UUID player) {
        Loadout loadout = player == null ? null : loadouts.get(player);
        return loadout == null ? Optional.empty() : Optional.of(loadout.copy());
    }

    /** True when the stack fully fits (merging into similar stacks or empty slots) without changes. */
    public boolean canFit(UUID player, ItemStack stack) {
        Loadout loadout = player == null ? null : loadouts.get(player);
        return loadout != null && stack != null && tryAdd(loadout.copy(), stack.clone());
    }

    /** Adds a stack to the authoritative loadout. All-or-nothing: no partial grants. */
    public boolean add(UUID player, ItemStack stack) {
        Loadout loadout = player == null ? null : loadouts.get(player);
        if (loadout == null || stack == null) return false;
        Loadout working = loadout.copy();
        if (!tryAdd(working, stack.clone())) return false;
        loadouts.put(player, working);
        return true;
    }

    /**
     * Commits a staged editor result only when it conserves every item: same multiset of
     * similar stacks (grouped amounts) as the current authoritative loadout. Nothing is
     * created, destroyed or duplicated by a successful commit.
     */
    public boolean commitIfConserved(UUID player, Loadout staged) {
        Loadout current = player == null ? null : loadouts.get(player);
        if (current == null || staged == null) return false;
        if (!sameMultiset(current, staged)) return false;
        loadouts.put(player, staged.copy());
        return true;
    }

    /** True when both loadouts hold identical total amounts per similar-stack group. */
    public static boolean sameMultiset(Loadout a, Loadout b) {
        if (a == null || b == null) return false;
        return grouped(a).equals(grouped(b));
    }

    private static Map<ItemStack, Integer> grouped(Loadout loadout) {
        Map<ItemStack, Integer> totals = new HashMap<>();
        for (ItemStack stack : loadout.allItems()) {
            ItemStack key = stack.clone();
            key.setAmount(1);
            totals.merge(key, stack.getAmount(), Integer::sum);
        }
        return totals;
    }

    /** Overwrites the player's live inventory with the authoritative state (cursor untouched). */
    public boolean applyTo(Player player) {
        if (player == null) return false;
        Loadout loadout = loadouts.get(player.getUniqueId());
        if (loadout == null) return false;
        PlayerInventory inventory = player.getInventory();
        inventory.setStorageContents(cloneArray(loadout.storage(), KitDefinition.STORAGE_SIZE));
        inventory.setArmorContents(cloneArray(loadout.armor(), KitDefinition.ARMOR_SIZE));
        inventory.setItemInOffHand(loadout.offhand() == null ? null : loadout.offhand().clone());
        return true;
    }

    private static boolean tryAdd(Loadout working, ItemStack stack) {
        int remaining = stack.getAmount();
        if (remaining <= 0) return false;
        ItemStack[] storage = working.storage();
        // Merge into similar stacks first.
        for (int i = 0; i < storage.length && remaining > 0; i++) {
            ItemStack current = storage[i];
            if (current == null || !current.isSimilar(stack)) continue;
            int room = current.getMaxStackSize() - current.getAmount();
            if (room <= 0) continue;
            int moved = Math.min(room, remaining);
            current.setAmount(current.getAmount() + moved);
            remaining -= moved;
        }
        // Then empty slots, splitting across stacks of max size when needed.
        for (int i = 0; i < storage.length && remaining > 0; i++) {
            if (storage[i] != null) continue;
            int moved = Math.min(stack.getMaxStackSize(), remaining);
            ItemStack placed = stack.clone();
            placed.setAmount(moved);
            storage[i] = placed;
            remaining -= moved;
        }
        return remaining == 0;
    }

    static ItemStack[] cloneArray(ItemStack[] source, int size) {
        ItemStack[] result = new ItemStack[size];
        if (source == null) return result;
        for (int i = 0; i < Math.min(size, source.length); i++) {
            result[i] = source[i] == null ? null : source[i].clone();
        }
        return result;
    }
}
