package com.hizeric.battlegrounds.gui.loadout;

import com.github.stefvanschie.inventoryframework.adventuresupport.ComponentHolder;
import com.github.stefvanschie.inventoryframework.gui.GuiItem;
import com.github.stefvanschie.inventoryframework.gui.type.ChestGui;
import com.github.stefvanschie.inventoryframework.pane.StaticPane;
import com.github.stefvanschie.inventoryframework.pane.util.Slot;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.gui.common.GuiItems;
import com.hizeric.battlegrounds.gui.common.GuiProtection;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/**
 * Shown when the editor is closed with unsaved staged changes. Resume reopens the editor with
 * the captured staged state; Discard runs the authoritative finalisation (reconcile + applyTo).
 */
public final class DiscardConfirmMenu {

    public record StagedState(ItemStack[] storage, ItemStack[] armor, ItemStack offhand) { }

    private final GuiService gui;
    private final Player player;
    private final StagedState staged;
    private boolean closingIntentionally;

    public DiscardConfirmMenu(GuiService gui, Player player, StagedState staged) {
        this.gui = gui;
        this.player = player;
        this.staged = staged;
    }

    public void show() {
        long menuToken = gui.register(player);
        try {
            ChestGui chest = new ChestGui(3, ComponentHolder.of(
                    MiniMessage.miniMessage().deserialize("<dark_aqua>Unsaved changes")), gui.plugin());
            StaticPane pane = new StaticPane(9, 3);
            pane.addItem(new GuiItem(GuiItems.named(Material.LIME_WOOL,
                    "<green>Resume editing",
                    List.of("<gray>Return to the editor with your", "<gray>staged arrangement intact.")),
                    event -> resume(menuToken), gui.plugin()), 2, 1);
            pane.addItem(new GuiItem(GuiItems.named(Material.RED_WOOL,
                    "<red>Discard changes",
                    List.of("<gray>Apply the saved loadout,", "<gray>throwing away your staged edits.")),
                    event -> discard(menuToken), gui.plugin()), 6, 1);

            GuiProtection.readOnly(chest, () -> gui.eligible(player), 3);
            chest.setOnClose(event -> onClose(menuToken));
            chest.addPane(Slot.fromXY(0, 0), pane);
            chest.show(player);
        } catch (RuntimeException e) {
            gui.unregister(player, menuToken);
            throw e;
        }
    }

    private void resume(long menuToken) {
        closingIntentionally = true;
        gui.unregister(player, menuToken);
        player.closeInventory();
        new LoadoutEditorMenu(gui, player, staged).show();
    }

    private void discard(long menuToken) {
        closingIntentionally = true;
        gui.unregister(player, menuToken);
        player.closeInventory();
        discardStaged();
    }

    /** Authoritative finalisation for the non-resume paths (discard click, forced close). */
    private void discardStaged() {
        gui.loadouts().reconcileConsumables(player);
        // Clear the cursor only after a successful applyTo, mirroring the editor: on
        // overflow applyTo returns false untouched, and a pre-clear would lose the stack.
        if (gui.loadouts().applyTo(player)) {
            try { player.setItemOnCursor(null); } catch (RuntimeException ignored) { }
        }
    }

    // Package-private for tests, as in LoadoutEditorMenu (see there).
    void onClose(long menuToken) {
        if (closingIntentionally) return;
        gui.unregister(player, menuToken);
        // Disabled (onDisable closeAll): scheduling the editor reopen would throw
        // IllegalPluginAccessException; finalise instead, as in the forced-close path.
        if (!gui.plugin().isEnabled() || !gui.eligible(player)) {
            // Forced close (round ended, quit handling, …): finalise instead of reopening.
            discardStaged();
            return;
        }
        // Escape → reopen editor with staged state, so the player isn't surprised.
        // Deferred: opening inside the close event re-fires it and recurses (see editor).
        Bukkit.getScheduler().runTask(gui.plugin(),
                () -> new LoadoutEditorMenu(gui, player, staged).show());
    }
}
