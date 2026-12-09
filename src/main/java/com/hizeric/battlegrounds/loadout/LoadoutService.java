package com.hizeric.battlegrounds.loadout;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.kit.KitDefinition;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Authoritative round-owned loadouts. The live Bukkit inventory is a cache composed from
 * {@link RoundPlayerState} (base kit → purchased arrangement → consumable counts) and is
 * overwritten on join, purchase, editor close and respawn. Consumable counts only ever
 * decrease (min-rule reconciliation against the live inventory), so respawning or opening the
 * editor can never replenish them. Everything is discarded at round end. Main-thread only.
 */
public final class LoadoutService {

    /** Result of composing a state into concrete inventory arrays. */
    public record Composed(ItemStack[] storage, ItemStack[] armor, ItemStack offhand,
                           boolean overflow) {
    }

    private final Supplier<PluginSettings> settings;
    private final Map<UUID, RoundPlayerState> states = new HashMap<>();

    public LoadoutService(Supplier<PluginSettings> settings) {
        this.settings = settings;
    }

    public void clearRound() {
        states.clear();
    }

    public boolean has(UUID player) {
        return player != null && states.containsKey(player);
    }

    public void startPlayer(UUID player, BaseKitAssignment baseKit, PurchasedEquipment purchased) {
        if (player != null && baseKit != null) {
            states.put(player, new RoundPlayerState(baseKit.copy(),
                    purchased == null ? PurchasedEquipment.empty() : purchased.copy(), null));
        }
    }

    /** Live mutable state (services mutate through the documented helpers, not by replacement). */
    public Optional<RoundPlayerState> state(UUID player) {
        return player == null ? Optional.empty() : Optional.ofNullable(states.get(player));
    }

    public Optional<RoundPlayerState> snapshotState(UUID player) {
        RoundPlayerState state = player == null ? null : states.get(player);
        return state == null ? Optional.empty() : Optional.of(state.copy());
    }

    public void replaceState(UUID player, RoundPlayerState state) {
        if (player != null && state != null) states.put(player, state.copy());
    }

    public boolean isConsumable(Material material) {
        return isCountedMaterial(settings.get().consumables(), material);
    }

    /**
     * Materials tracked as authoritative counts rather than durable templates: the configured
     * consumables, plus every placeable block item. Placing a block must consume ownership —
     * as a durable template it would be re-issued by every rebuild.
     */
    public static boolean isCountedMaterial(java.util.Set<Material> configuredConsumables,
                                             Material material) {
        if (material == null) return false;
        if (configuredConsumables != null && configuredConsumables.contains(material)) return true;
        return material.isBlock();
    }

    public void markUndeployed(UUID player) {
        RoundPlayerState state = player == null ? null : states.get(player);
        if (state != null) state.markUndeployed();
    }

    /** Amount-1 signature key for similar-stack grouping. */
    public static ItemStack signature(ItemStack stack) {
        ItemStack key = stack.clone();
        key.setAmount(1);
        // An empty meta materialised by a CraftInventory round-trip must not split a group
        // from the same stack held without meta: equals/isSimilar treat them as different
        // (their data-component maps differ even when every getter reads as default), which
        // silently breaks arrangement conservation on a real server. Signature keys are
        // grouping-only clones, so clearing an empty meta here never touches a real stack.
        ItemMeta meta = key.getItemMeta();
        if (meta != null && isEmptyMeta(meta)) key.setItemMeta(null);
        return key;
    }

    private static boolean isEmptyMeta(ItemMeta meta) {
        if (meta.hasDisplayName() || meta.customName() != null || meta.hasLore()
                || !meta.getEnchants().isEmpty() || meta.hasCustomModelData()
                || meta.getItemModel() != null || meta.isUnbreakable()
                || !meta.getItemFlags().isEmpty() || meta.isHideTooltip()) {
            return false;
        }
        if (meta instanceof org.bukkit.inventory.meta.Damageable damageable
                && damageable.getDamage() != 0) {
            return false;
        }
        return !(meta instanceof org.bukkit.inventory.meta.Repairable repairable
                && repairable.getRepairCost() != 0);
    }

    /** Total authoritative consumable count for a material (base + purchased). */
    public int consumableCount(UUID player, Material material) {
        RoundPlayerState state = player == null ? null : states.get(player);
        if (state == null || material == null) return 0;
        int total = 0;
        total += countIn(state.baseKit().consumableCounts(), material);
        total += countIn(state.purchased().consumableCounts(), material);
        return total;
    }

    private static int countIn(Map<ItemStack, Integer> counts, Material material) {
        int total = 0;
        for (Map.Entry<ItemStack, Integer> entry : counts.entrySet()) {
            if (entry.getKey().getType() == material) total += entry.getValue();
        }
        return total;
    }

    /**
     * Min-rule reconciliation: authoritative consumable counts become
     * {@code min(authoritative, live)} per signature, decrementing the purchased bucket first.
     * Consumption/dropping/storing can only lower counts; pickups can never raise them.
     *
     * <p>Live totals include the cursor and armor contents: an item held on the cursor is still
     * owned, and leaving it out would silently delete its count when the cursor is cleared.</p>
     */
    public void reconcileConsumables(Player player) {
        if (player == null) return;
        RoundPlayerState state = states.get(player.getUniqueId());
        if (state == null) return;
        Map<ItemStack, Integer> live = new HashMap<>();
        PlayerInventory inventory = player.getInventory();
        for (ItemStack stack : inventory.getStorageContents()) addLive(live, stack);
        for (ItemStack stack : inventory.getArmorContents()) addLive(live, stack);
        addLive(live, inventory.getItemInOffHand());
        try {
            addLive(live, player.getItemOnCursor());
        } catch (RuntimeException ignored) {
            // no cursor on this player double; the rest of the inventory still counts
        }

        reconcileBucket(state.purchased().consumableCounts(), state.baseKit().consumableCounts(), live);
        reconcileBucket(state.baseKit().consumableCounts(), Map.of(), live);
    }

    private static void addLive(Map<ItemStack, Integer> live, ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return;
        ItemStack key = signature(stack);
        live.merge(key, stack.getAmount(), Integer::sum);
    }

    /**
     * For each signature in {@code primary} (and {@code secondary} when out of stock there),
     * cap the count at the live total minus what the other bucket already legitimately holds.
     * Purchased is reconciled first with the full live total as its cap; base then caps at the
     * remainder. Simpler equivalent used here: combined cap split purchased-first.
     */
    private static void reconcileBucket(Map<ItemStack, Integer> purchased,
                                        Map<ItemStack, Integer> base,
                                        Map<ItemStack, Integer> live) {
        // Union of signatures across both buckets.
        List<ItemStack> signatures = new ArrayList<>();
        for (ItemStack key : purchased.keySet()) signatures.add(key);
        for (ItemStack key : base.keySet()) {
            boolean seen = signatures.stream().anyMatch(k -> k.isSimilar(key));
            if (!seen) signatures.add(key);
        }
        for (ItemStack sig : signatures) {
            int authPurchased = valueFor(purchased, sig);
            int authBase = valueFor(base, sig);
            int liveTotal = 0;
            for (Map.Entry<ItemStack, Integer> entry : live.entrySet()) {
                if (entry.getKey().isSimilar(sig)) liveTotal += entry.getValue();
            }
            int allowed = Math.min(authPurchased + authBase, liveTotal);
            int newPurchased = Math.min(authPurchased, allowed);
            int newBase = allowed - newPurchased;
            putCount(purchased, sig, newPurchased);
            if (!base.isEmpty()) putCount(base, sig, newBase);
        }
    }

    private static int valueFor(Map<ItemStack, Integer> counts, ItemStack sig) {
        for (Map.Entry<ItemStack, Integer> entry : counts.entrySet()) {
            if (entry.getKey().isSimilar(sig)) return entry.getValue();
        }
        return 0;
    }

    private static void putCount(Map<ItemStack, Integer> counts, ItemStack sig, int value) {
        counts.entrySet().removeIf(e -> e.getKey().isSimilar(sig));
        if (value > 0) counts.put(sig.clone(), value);
    }

    /** Adds to a consumable bucket (used at kit assignment and purchase-prepare time). */
    public static void addConsumable(Map<ItemStack, Integer> counts, ItemStack template, int amount) {
        if (template == null || amount <= 0) return;
        ItemStack key = signature(template);
        boolean merged = false;
        for (Map.Entry<ItemStack, Integer> entry : counts.entrySet()) {
            if (entry.getKey().isSimilar(key)) {
                entry.setValue(entry.getValue() + amount);
                merged = true;
                break;
            }
        }
        if (!merged) counts.put(key, amount);
    }

    /** Places a purchased durable into the arrangement; false when no legal slot is free. */
    public static boolean placeDurable(PurchasedEquipment purchased, ItemStack stack) {
        if (purchased == null || stack == null) return false;
        ItemStack copy = stack.clone();
        int slot = armorSlotFor(copy.getType());
        if (slot >= 0 && purchased.arrangementArmor()[slot] == null) {
            purchased.arrangementArmor()[slot] = copy;
            return true;
        }
        for (int i = 0; i < purchased.arrangementStorage().length; i++) {
            if (purchased.arrangementStorage()[i] == null) {
                purchased.arrangementStorage()[i] = copy;
                return true;
            }
        }
        if (purchased.arrangementOffhand() == null) {
            purchased.arrangementOffhand(copy);
            return true;
        }
        return false;
    }

    /**
     * Armor index using Bukkit's armor-contents order (0=feet, 1=legs, 2=chest, 3=head),
     * or -1 when the material is not equippable armor. Elytra count as chestplate.
     */
    public static int armorSlotFor(Material material) {
        if (material == null) return -1;
        String name = material.name();
        if (name.endsWith("_BOOTS")) return 0;
        if (name.endsWith("_LEGGINGS")) return 1;
        if (name.endsWith("_CHESTPLATE") || material == Material.ELYTRA) return 2;
        if (name.endsWith("_HELMET") || material == Material.CARVED_PUMPKIN
                || name.endsWith("_SKULL") || name.endsWith("_HEAD")) return 3;
        return -1;
    }

    /**
     * Commits a staged arrangement (editor Save) only when it conserves exactly the owned
     * purchased durables and respects slot legality (armor only in armor slots).
     */
    public boolean commitArrangement(UUID player, ItemStack[] storage, ItemStack[] armor,
                                     ItemStack offhand) {
        RoundPlayerState state = player == null ? null : states.get(player);
        if (state == null) return false;
        for (int i = 0; i < armor.length; i++) {
            ItemStack stack = armor[i];
            if (stack != null && armorSlotFor(stack.getType()) != i) return false;
        }
        Map<ItemStack, Integer> proposed = grouped(storage, armor, offhand);
        Map<ItemStack, Integer> owned = grouped(state.purchased().arrangementStorage(),
                state.purchased().arrangementArmor(), state.purchased().arrangementOffhand());
        if (!proposed.equals(owned)) return false;
        PurchasedEquipment purchased = state.purchased();
        ItemStack[] newStorage = cloneArray(storage, KitDefinition.STORAGE_SIZE);
        ItemStack[] newArmor = cloneArray(armor, KitDefinition.ARMOR_SIZE);
        for (int i = 0; i < newStorage.length; i++) {
            if (newStorage[i] != null && newStorage[i].getType().isAir()) newStorage[i] = null;
        }
        for (int i = 0; i < newArmor.length; i++) {
            if (newArmor[i] != null && newArmor[i].getType().isAir()) newArmor[i] = null;
        }
        // Validate the complete composed result before mutating: a valid arrangement can still
        // overflow once consumables are placed, and that must not silently drop items.
        RoundPlayerState probe = state.copy();
        replaceArray(probe.purchased().arrangementStorage(), newStorage);
        replaceArray(probe.purchased().arrangementArmor(), newArmor);
        probe.purchased().arrangementOffhand(offhand);
        if (compose(probe).overflow()) return false;
        replaceArray(purchased.arrangementStorage(), newStorage);
        replaceArray(purchased.arrangementArmor(), newArmor);
        purchased.arrangementOffhand(
                offhand == null || offhand.getType().isAir() ? null : offhand);
        return true;
    }

    private static void replaceArray(ItemStack[] target, ItemStack[] source) {
        for (int i = 0; i < target.length; i++) target[i] = source[i];
    }

    private static Map<ItemStack, Integer> grouped(ItemStack[] storage, ItemStack[] armor,
                                                   ItemStack offhand) {
        Map<ItemStack, Integer> totals = new HashMap<>();
        for (ItemStack stack : storage) if (stack != null && !stack.getType().isAir()) {
            totals.merge(signature(stack), stack.getAmount(), Integer::sum);
        }
        for (ItemStack stack : armor) if (stack != null && !stack.getType().isAir()) {
            totals.merge(signature(stack), stack.getAmount(), Integer::sum);
        }
        if (offhand != null && !offhand.getType().isAir()) {
            totals.merge(signature(offhand), offhand.getAmount(), Integer::sum);
        }
        return totals;
    }

    /** True when the composed inventory fits without overflow. */
    public boolean fits(RoundPlayerState state) {
        return state != null && !compose(state).overflow();
    }

    /** Composes base kit → purchased arrangement → consumable counts into inventory arrays. */
    public Composed compose(RoundPlayerState state) {
        ItemStack[] storage = new ItemStack[KitDefinition.STORAGE_SIZE];
        ItemStack[] armor = new ItemStack[KitDefinition.ARMOR_SIZE];
        ItemStack[] offhandRef = new ItemStack[1];
        boolean overflow = false;

        BaseKitAssignment base = state.baseKit();
        ItemStack[] baseStorage = base.storage();
        ItemStack[] baseArmor = base.armor();
        for (int i = 0; i < storage.length; i++) {
            if (baseStorage[i] != null) storage[i] = baseStorage[i].clone();
        }
        for (int i = 0; i < armor.length; i++) {
            if (baseArmor[i] != null) armor[i] = baseArmor[i].clone();
        }
        if (base.offhand() != null) offhandRef[0] = base.offhand().clone();

        PurchasedEquipment purchased = state.purchased();
        for (int i = 0; i < purchased.arrangementStorage().length; i++) {
            ItemStack stack = purchased.arrangementStorage()[i];
            if (stack == null) continue;
            overflow |= placeComposed(storage, armor, offhandRef, stack.clone(), i, -1);
        }
        for (int i = 0; i < purchased.arrangementArmor().length; i++) {
            ItemStack stack = purchased.arrangementArmor()[i];
            if (stack == null) continue;
            overflow |= placeComposed(storage, armor, offhandRef, stack.clone(), -1, i);
        }
        if (purchased.arrangementOffhand() != null) {
            overflow |= placeComposed(storage, armor, offhandRef,
                    purchased.arrangementOffhand().clone(), -1, -2);
        }
        overflow |= placeConsumables(storage, state);
        return new Composed(storage, armor, offhandRef[0], overflow);
    }

    private static boolean placeComposed(ItemStack[] storage, ItemStack[] armor,
                                         ItemStack[] offhandRef, ItemStack stack,
                                         int preferredStorage, int preferredArmor) {
        int slot = armorSlotFor(stack.getType());
        // Explicitly arranged armor is worn at its own slot, overriding the base piece there
        // (a purchased chestplate is an upgrade, not boots). Base state is untouched.
        if (preferredArmor >= 0 && slot == preferredArmor) {
            armor[slot] = stack;
            return false;
        }
        if (preferredStorage >= 0 && storage[preferredStorage] == null) {
            storage[preferredStorage] = stack;
            return false;
        }
        if (preferredArmor == -2 && offhandRef[0] == null) {
            offhandRef[0] = stack;
            return false;
        }
        if (slot >= 0 && armor[slot] == null) {
            armor[slot] = stack;
            return false;
        }
        for (int i = 0; i < storage.length; i++) {
            if (storage[i] == null) {
                storage[i] = stack;
                return false;
            }
        }
        if (offhandRef[0] == null) {
            offhandRef[0] = stack;
            return false;
        }
        return true;
    }

    private static boolean placeConsumables(ItemStack[] storage, RoundPlayerState state) {
        Map<ItemStack, Integer> combined = new HashMap<>();
        state.baseKit().consumableCounts().forEach((k, v) ->
                addConsumable(combined, k, v));
        state.purchased().consumableCounts().forEach((k, v) ->
                addConsumable(combined, k, v));
        List<ItemStack> signatures = new ArrayList<>(combined.keySet());
        signatures.sort(Comparator.comparing(s -> s.getType().name()));
        boolean overflow = false;
        for (ItemStack sig : signatures) {
            int remaining = combined.get(sig);
            while (remaining > 0) {
                int placed = 0;
                // Merge into a similar stack with room first.
                for (int i = 0; i < storage.length && remaining > 0; i++) {
                    ItemStack current = storage[i];
                    if (current != null && current.isSimilar(sig)) {
                        int room = current.getMaxStackSize() - current.getAmount();
                        if (room > 0) {
                            int moved = Math.min(room, remaining);
                            current.setAmount(current.getAmount() + moved);
                            remaining -= moved;
                            placed += moved;
                        }
                    }
                }
                if (remaining == 0) break;
                boolean placedNew = false;
                for (int i = 0; i < storage.length; i++) {
                    if (storage[i] == null) {
                        int moved = Math.min(sig.getMaxStackSize(), remaining);
                        ItemStack stack = sig.clone();
                        stack.setAmount(moved);
                        storage[i] = stack;
                        remaining -= moved;
                        placedNew = true;
                        break;
                    }
                }
                if (!placedNew && placed == 0) {
                    overflow = true;
                    break;
                }
            }
            if (overflow) break;
        }
        return overflow;
    }

    /**
     * Syncs durable templates from the live round inventory before a rebuild, so mutable item
     * state (durability damage, meta) survives purchases/editor closes/respawns instead of
     * being reset to pristine templates. Only called for already-deployed states, where the
     * live inventory is round gear — never on first join, where it is the player's originals.
     * Templates whose item is missing from the live inventory keep their pristine stack.
     */
    private void harvestDurableState(Player player, RoundPlayerState state) {
        List<ItemStack> live = new ArrayList<>();
        PlayerInventory inventory = player.getInventory();
        for (ItemStack stack : inventory.getStorageContents()) addLiveStack(live, stack);
        for (ItemStack stack : inventory.getArmorContents()) addLiveStack(live, stack);
        addLiveStack(live, inventory.getItemInOffHand());
        try {
            addLiveStack(live, player.getItemOnCursor());
        } catch (RuntimeException ignored) {
            // no cursor on this player double
        }

        BaseKitAssignment base = state.baseKit();
        ItemStack[] baseStorage = base.storage();
        for (int i = 0; i < baseStorage.length; i++) {
            if (baseStorage[i] != null) {
                ItemStack found = takeLiveMatch(live, baseStorage[i]);
                if (found != null) base.replaceDurable(i, found);
            }
        }
        ItemStack[] baseArmor = base.armor();
        for (int i = 0; i < baseArmor.length; i++) {
            if (baseArmor[i] != null) {
                ItemStack found = takeLiveMatch(live, baseArmor[i]);
                if (found != null) base.replaceArmorDurable(i, found);
            }
        }
        if (base.offhand() != null) {
            ItemStack found = takeLiveMatch(live, base.offhand());
            if (found != null) base.replaceOffhandDurable(found);
        }

        PurchasedEquipment purchased = state.purchased();
        harvestArray(live, purchased.arrangementStorage());
        harvestArray(live, purchased.arrangementArmor());
        if (purchased.arrangementOffhand() != null) {
            ItemStack found = takeLiveMatch(live, purchased.arrangementOffhand());
            if (found != null) purchased.arrangementOffhand(found);
        }
    }

    private static void harvestArray(List<ItemStack> live, ItemStack[] arrangement) {
        for (int i = 0; i < arrangement.length; i++) {
            if (arrangement[i] != null) {
                ItemStack found = takeLiveMatch(live, arrangement[i]);
                if (found != null) arrangement[i] = found.clone();
            }
        }
    }

    private static void addLiveStack(List<ItemStack> live, ItemStack stack) {
        if (stack != null && !stack.getType().isAir()) live.add(stack.clone());
    }

    /** Removes and returns the first live stack matching the template, ignoring damage. */
    private static ItemStack takeLiveMatch(List<ItemStack> live, ItemStack template) {
        for (int i = 0; i < live.size(); i++) {
            ItemStack candidate = live.get(i);
            if (candidate.getType() == template.getType()
                    && similarIgnoringDamage(candidate, template)) {
                live.remove(i);
                return candidate;
            }
        }
        return null;
    }

    private static boolean similarIgnoringDamage(ItemStack a, ItemStack b) {
        ItemStack first = a.clone();
        ItemStack second = b.clone();
        stripDamage(first);
        stripDamage(second);
        return first.isSimilar(second);
    }

    private static void stripDamage(ItemStack stack) {
        try {
            org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
            if (meta instanceof org.bukkit.inventory.meta.Damageable damageable) {
                damageable.setDamage(0);
                stack.setItemMeta(meta);
            }
        } catch (RuntimeException ignored) {
            // meta unavailable on this stack double; similarity falls back to raw comparison
        }
    }

    /**
     * Overwrites the player's live inventory with the composed authoritative state. The
     * composition is validated before anything is touched: on overflow the live inventory
     * (including the cursor) is left exactly as it was and false is returned.
     */
    public boolean applyTo(Player player) {
        if (player == null) return false;
        RoundPlayerState state = states.get(player.getUniqueId());
        if (state == null) return false;
        if (state.isDeployed()) harvestDurableState(player, state);
        Composed composed = compose(state);
        if (composed.overflow()) return false;
        // The composed state has no cursor slot: anything held on the cursor is not part of
        // the authoritative loadout and must not survive (or duplicate through) an overwrite.
        try {
            player.setItemOnCursor(null);
        } catch (RuntimeException ignored) {
            // no cursor handling on this player double; inventory below is authoritative
        }
        PlayerInventory inventory = player.getInventory();
        inventory.setStorageContents(cloneArray(composed.storage(), KitDefinition.STORAGE_SIZE));
        inventory.setArmorContents(cloneArray(composed.armor(), KitDefinition.ARMOR_SIZE));
        inventory.setItemInOffHand(composed.offhand() == null ? null : composed.offhand().clone());
        state.markDeployed();
        return true;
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
