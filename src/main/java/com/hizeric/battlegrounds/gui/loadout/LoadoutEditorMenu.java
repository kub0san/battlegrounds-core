package com.hizeric.battlegrounds.gui.loadout;

import com.github.stefvanschie.inventoryframework.adventuresupport.ComponentHolder;
import com.github.stefvanschie.inventoryframework.gui.GuiItem;
import com.github.stefvanschie.inventoryframework.gui.type.ChestGui;
import com.github.stefvanschie.inventoryframework.pane.StaticPane;
import com.github.stefvanschie.inventoryframework.pane.util.Slot;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.gui.common.GuiItems;
import com.hizeric.battlegrounds.gui.common.GuiProtection;
import com.hizeric.battlegrounds.kit.KitDefinition;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.loadout.PurchasedEquipment;
import com.hizeric.battlegrounds.loadout.RoundPlayerState;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Staged editor for *purchased durable equipment only*. The immutable base kit is never shown
 * here, and consumables appear only as read-only counts — so saving, discarding or closing can
 * never move base-kit items or replenish consumables. Save commits only a staged arrangement
 * that conserves exactly the owned purchased durables (legal slots enforced); close without
 * saving discards and reapplies the authoritative composition.
 *
 * <p>Staged state is preserved across the unsaved-changes confirmation via
 * {@link DiscardConfirmMenu}. {@code applyTo} is the single authoritative writer on close —
 * do not call it from {@code onSave}.</p>
 *
 * <p>Layout (6 rows): rows 0-3 purchased storage arrangement; row 4 purchased armor (x=1..4)
 * and offhand (x=6); row 5 footer Save (x=2), consumable counts (x=4), Discard (x=6).</p>
 */
public final class LoadoutEditorMenu {

    private static final int ROWS = 6;
    private static final int ARMOR_ROW = 4;
    private static final int FOOTER_ROW = 5;
    private static final int SAVE_X = 2;
    private static final int DISCARD_X = 6;
    private static final int OFFHAND_X = 6;

    private final GuiService gui;
    private final Player player;
    private final DiscardConfirmMenu.StagedState initialStaged; // nullable on first open
    private ChestGui chest;
    private RoundPlayerState snapshot;
    // Set by the Save/Discard footer buttons: their close must finalise directly, not prompt.
    private boolean intentionalClose;

    public LoadoutEditorMenu(GuiService gui, Player player) {
        this(gui, player, null);
    }

    public LoadoutEditorMenu(GuiService gui, Player player, DiscardConfirmMenu.StagedState initialStaged) {
        this.gui = gui;
        this.player = player;
        this.initialStaged = initialStaged;
    }

    public void show() {
        gui.loadouts().reconcileConsumables(player);
        Optional<RoundPlayerState> opt = gui.loadouts().snapshotState(player.getUniqueId());
        if (opt.isEmpty()) {
            GuiService.message(player, "<red>You have no round loadout right now.");
            return;
        }
        long menuToken = gui.register(player);
        try {
            this.snapshot = opt.get();
            PurchasedEquipment purchased = snapshot.purchased();

            chest = new ChestGui(ROWS, ComponentHolder.of(
                    MiniMessage.miniMessage().deserialize("<dark_aqua>Loadout Editor")), gui.plugin());
            StaticPane pane = new StaticPane(9, ROWS);

            ItemStack[] storage = initialStaged != null
                    ? initialStaged.storage() : purchased.arrangementStorage();
            for (int slot = 0; slot < KitDefinition.STORAGE_SIZE; slot++) {
                if (storage[slot] != null) {
                    pane.addItem(new GuiItem(storage[slot].clone(), gui.plugin()), slot % 9, slot / 9);
                }
            }
            ItemStack[] armor = initialStaged != null
                    ? initialStaged.armor() : purchased.arrangementArmor();
            for (int i = 0; i < KitDefinition.ARMOR_SIZE; i++) {
                if (armor[i] != null) {
                    pane.addItem(new GuiItem(armor[i].clone(), gui.plugin()), 1 + i, ARMOR_ROW);
                }
            }
            ItemStack offhand = initialStaged != null
                    ? initialStaged.offhand() : purchased.arrangementOffhand();
            if (offhand != null) {
                pane.addItem(new GuiItem(offhand.clone(), gui.plugin()), OFFHAND_X, ARMOR_ROW);
            }

            pane.addItem(new GuiItem(GuiItems.named(Material.GRAY_STAINED_GLASS_PANE,
                    "<gray>Armor",
                    List.of("<dark_gray>Helmet, Chestplate, Leggings, Boots",
                            "<dark_gray>Your inventory is locked while editing.")), gui.plugin()),
                    0, ARMOR_ROW);
            pane.addItem(new GuiItem(GuiItems.named(Material.GRAY_STAINED_GLASS_PANE,
                    "<gray>Offhand"), gui.plugin()), 5, ARMOR_ROW);
            pane.addItem(new GuiItem(GuiItems.named(Material.PAPER, "<gray>Consumables",
                    consumableLore(snapshot)), gui.plugin()), 4, FOOTER_ROW);
            if (purchased.ownedDurables().isEmpty()) {
                pane.addItem(new GuiItem(GuiItems.named(Material.BOOK,
                        "<gray>No purchased gear to arrange yet",
                        List.of("<dark_gray>Base kit is always applied",
                                "<dark_gray>This editor arranges purchased gear.",
                                "<dark_gray>Earn credits with kills to buy more.")), gui.plugin()), 0, FOOTER_ROW);
            }

            pane.addItem(new GuiItem(GuiItems.named(Material.LIME_WOOL, "<green>Save Loadout"),
                    event -> onSave(), gui.plugin()), SAVE_X, FOOTER_ROW);
            pane.addItem(new GuiItem(GuiItems.named(Material.BARRIER, "<red>Discard changes"),
                    event -> onDiscard(), gui.plugin()), DISCARD_X, FOOTER_ROW);

            GuiProtection.editable(chest, () -> gui.eligible(player),
                    LoadoutEditorMenu::isEditable, ROWS * 9);
            chest.setOnClose(event -> onClose(menuToken));
            chest.addPane(Slot.fromXY(0, 0), pane);
            chest.show(player);
        } catch (RuntimeException e) {
            gui.unregister(player, menuToken);
            throw e;
        }
    }

    // ---- Consumable lore (fixed keying: amount-normalised ItemStack keys) --------------

    private static List<String> consumableLore(RoundPlayerState state) {
        Map<ItemStack, Integer> combined = new HashMap<>();
        state.baseKit().consumableCounts().forEach((k, v) ->
                LoadoutService.addConsumable(combined, normalised(k), v));
        state.purchased().consumableCounts().forEach((k, v) ->
                LoadoutService.addConsumable(combined, normalised(k), v));
        List<String> lore = new ArrayList<>();
        combined.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(
                        java.util.Comparator.comparing((ItemStack s) -> s.getType().name())))
                .limit(6)
                .forEach(e -> lore.add("<gray>" + e.getKey().getType().name().toLowerCase()
                        .replace('_', ' ') + " <white>×" + e.getValue()));
        if (combined.size() > 6) lore.add("<gray>+" + (combined.size() - 6) + " more");
        if (lore.isEmpty()) lore.add("<gray>None carried");
        return lore;
    }

    private static ItemStack normalised(ItemStack stack) {
        ItemStack copy = stack.clone();
        copy.setAmount(1);
        return copy;
    }

    // ---- Editable slots ----------------------------------------------------------------

    static boolean isEditable(int rawSlot) {
        if (rawSlot >= 0 && rawSlot < 36) return true;
        int rowStart = ARMOR_ROW * 9;
        return rawSlot >= rowStart + 1 && rawSlot <= rowStart + 4
                || rawSlot == rowStart + OFFHAND_X;
    }

    // ---- Save / discard ----------------------------------------------------------------

    private void onSave() {
        if (!gui.eligible(player)) {
            player.closeInventory();
            return;
        }
        // A cursor-held item would be missing from the committed arrangement and then
        // re-added by applyTo on close, duplicating a purchased consumable. Refuse.
        if (!isEmpty(player.getItemOnCursor())) {
            GuiService.message(player, "<red>Place the item you're holding before saving.");
            return;
        }
        ItemStack[] storage = new ItemStack[KitDefinition.STORAGE_SIZE];
        for (int slot = 0; slot < storage.length; slot++) {
            storage[slot] = present(chest.getInventory().getItem(slot));
        }
        ItemStack[] armor = new ItemStack[KitDefinition.ARMOR_SIZE];
        int rowStart = ARMOR_ROW * 9;
        for (int i = 0; i < armor.length; i++) {
            armor[i] = present(chest.getInventory().getItem(rowStart + 1 + i));
        }
        ItemStack offhand = present(chest.getInventory().getItem(rowStart + OFFHAND_X));

        if (gui.loadouts().commitArrangement(player.getUniqueId(), storage, armor, offhand)) {
            GuiService.message(player, "<green>Loadout saved.");
        } else {
            GuiService.message(player,
                    "<red>That arrangement is not valid (items changed or do not fit); changes were not saved.");
        }
        // onClose owns reconcile + applyTo (single execution, no double side-effects).
        intentionalClose = true;
        player.closeInventory();
    }

    private void onDiscard() {
        GuiService.message(player, "<yellow>Loadout changes discarded.");
        intentionalClose = true;
        player.closeInventory();
    }

    // ---- Close handling: confirm when dirty --------------------------------------------

    // Package-private: tests invoke the close handler directly (MockBukkit event dispatch
    // skips disabled plugins' listeners, so a real close event cannot reach it disabled).
    void onClose(long menuToken) {
        gui.unregister(player, menuToken);
        // During onDisable, closeAll() fires this while the plugin is disabled: scheduling
        // the DiscardConfirm reopen would throw IllegalPluginAccessException. Finalise below.
        if (!intentionalClose && gui.plugin().isEnabled() && gui.eligible(player) && isDirty()) {
            // Opening a GUI inside the close event re-fires this same close event for the
            // editor inventory (openInventory closes the current one), recursing until
            // StackOverflow. Capture now, open next tick.
            DiscardConfirmMenu.StagedState staged = captureStaged();
            Bukkit.getScheduler().runTask(gui.plugin(),
                    () -> new DiscardConfirmMenu(gui, player, staged).show());
            return;
        }
        finishClose();
    }

    /** Authoritative finalisation on close; {@code onSave} must not call {@code applyTo} itself. */
    void finishClose() {
        // Reconciling first keeps cursor-held consumables in the count. The cursor is
        // cleared only after a successful applyTo: on overflow applyTo leaves the live
        // inventory untouched (and returns false), so a pre-clear would lose the stack.
        gui.loadouts().reconcileConsumables(player);
        if (gui.loadouts().applyTo(player)) clearCursor();
    }

    private boolean isDirty() {
        if (snapshot == null) return false;
        DiscardConfirmMenu.StagedState current = captureStaged();
        PurchasedEquipment purchased = snapshot.purchased();
        return !sameStacks(current.storage(), purchased.arrangementStorage())
                || !sameStacks(current.armor(), purchased.arrangementArmor())
                || !sameStack(current.offhand(), purchased.arrangementOffhand());
    }

    // Raw ItemStack equality splits a plain grant clone from its CraftInventory read-back,
    // which materialises a default/empty meta (see LoadoutService.signature, bf38679).
    // Compare amount plus the amount-1 signature instead; the snapshot is never re-baselined.
    static boolean sameStack(ItemStack a, ItemStack b) {
        boolean aEmpty = isEmpty(a);
        boolean bEmpty = isEmpty(b);
        if (aEmpty || bEmpty) return aEmpty && bEmpty;
        return a.getAmount() == b.getAmount()
                && LoadoutService.signature(a).equals(LoadoutService.signature(b));
    }

    static boolean sameStacks(ItemStack[] a, ItemStack[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (!sameStack(a[i], b[i])) return false;
        }
        return true;
    }

    DiscardConfirmMenu.StagedState captureStaged() {
        Inventory top = chest.getInventory();
        ItemStack[] storage = new ItemStack[KitDefinition.STORAGE_SIZE];
        for (int slot = 0; slot < storage.length; slot++) storage[slot] = present(top.getItem(slot));
        ItemStack[] armor = new ItemStack[KitDefinition.ARMOR_SIZE];
        int rowStart = ARMOR_ROW * 9;
        for (int i = 0; i < armor.length; i++) armor[i] = present(top.getItem(rowStart + 1 + i));
        ItemStack offhand = present(top.getItem(rowStart + OFFHAND_X));
        return new DiscardConfirmMenu.StagedState(storage, armor, offhand);
    }

    private void clearCursor() {
        try {
            player.setItemOnCursor(null);
        } catch (RuntimeException e) {
            // Defensive: if clearing fails (e.g. concurrent modification), applyTo still
            // restores the authoritative composition on the next tick / next open.
            gui.plugin().getLogger().warning(
                    "Failed to clear cursor for " + player.getName() + ": " + e.getMessage());
        }
    }

    private static ItemStack present(ItemStack stack) {
        return isEmpty(stack) ? null : stack.clone();
    }

    private static boolean isEmpty(ItemStack stack) {
        return stack == null || stack.getType().isAir();
    }
}
