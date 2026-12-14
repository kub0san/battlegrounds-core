package com.hizeric.battlegrounds.gui.market;

import com.github.stefvanschie.inventoryframework.adventuresupport.ComponentHolder;
import com.github.stefvanschie.inventoryframework.gui.GuiItem;
import com.github.stefvanschie.inventoryframework.gui.type.ChestGui;
import com.github.stefvanschie.inventoryframework.pane.StaticPane;
import com.github.stefvanschie.inventoryframework.pane.util.Slot;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.gui.common.GuiItems;
import com.hizeric.battlegrounds.gui.common.GuiProtection;
import com.hizeric.battlegrounds.market.MarketOffer;
import com.hizeric.battlegrounds.market.MarketService;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Read-only market screen. Clicking an offer delegates the whole purchase to
 * {@link MarketService} by stable offer id; this class renders state and results only.
 * The catalogue is capped at the rows above the footer (starter catalogues are far smaller).
 */
public final class MarketMenu {

    private static final int MAX_OFFERS_SHOWN = 36;

    private final GuiService gui;
    private final Player player;

    public MarketMenu(GuiService gui, Player player) {
        this.gui = gui;
        this.player = player;
    }

    public void show() {
        if (!gui.market().catalog().enabled()) {
            GuiService.message(player, "<red>The market is currently unavailable.");
            return;
        }
        long menuToken = gui.register(player);
        try {
            List<MarketOffer> offers = gui.market().catalog().offers();
            int shown = Math.min(offers.size(), MAX_OFFERS_SHOWN);
            int rows = Math.max(2, Math.min(6, (int) Math.ceil(shown / 9.0) + 1));
            int balance = gui.credits().balance(player.getUniqueId());

            ChestGui chest = new ChestGui(rows, ComponentHolder.of(
                    MiniMessage.miniMessage().deserialize(
                            "<dark_aqua>Market <gray>(" + balance + " credits)")), gui.plugin());
            StaticPane pane = new StaticPane(9, rows);

            for (int i = 0; i < shown; i++) {
                MarketOffer offer = offers.get(i);
                int purchased = gui.market().purchaseCount(player.getUniqueId(), offer.id());
                List<String> lore = new ArrayList<>(offer.lore());
                lore.add("<gold>Price: <white>" + offer.price() + " credits");
                lore.add(offer.maxPurchases() > 0
                        ? "<gray>Purchased: <white>" + purchased + "/" + offer.maxPurchases()
                        : "<gray>Purchased: <white>" + purchased);
                ItemStack icon = GuiItems.display(new ItemStack(offer.icon()), offer.name(), lore);
                pane.addItem(new GuiItem(icon, event -> onBuy(offer.id()), gui.plugin()), i % 9, i / 9);
            }

            int footerRow = rows - 1;
            List<String> balanceLore = offers.size() > MAX_OFFERS_SHOWN
                    ? List.of("<gray>Showing " + MAX_OFFERS_SHOWN + " of " + offers.size() + " offers")
                    : List.of();
            pane.addItem(new GuiItem(GuiItems.named(Material.GOLD_INGOT,
                    "<gold>Balance: <white>" + balance + " credits", balanceLore), gui.plugin()),
                    4, footerRow);
            pane.addItem(new GuiItem(GuiItems.named(Material.BARRIER, "<red>Close"),
                    event -> player.closeInventory(), gui.plugin()), 8, footerRow);

            GuiProtection.readOnly(chest, () -> gui.eligible(player), rows);
            chest.setOnClose(event -> gui.unregister(player, menuToken));
            chest.addPane(Slot.fromXY(0, 0), pane);
            chest.show(player);
        } catch (RuntimeException e) {
            gui.unregister(player, menuToken);
            throw e;
        }
    }

    private void onBuy(String offerId) {
        if (!gui.eligible(player)) {
            player.closeInventory();
            return;
        }
        MarketService.PurchaseResult result = gui.market().purchase(player, offerId);
        switch (result) {
            case SUCCESS -> {
                GuiService.message(player, "<green>Purchase complete.");
                new MarketMenu(gui, player).show();
            }
            // MarketService already messaged the player honestly (charged, not yet placed);
            // refresh so balance/counts reflect the committed purchase. No "complete" text.
            case FAILURE_TO_APPLY -> new MarketMenu(gui, player).show();
            case UNAFFORDABLE -> GuiService.message(player, "<red>Not enough credits.");
            case LIMIT_REACHED -> GuiService.message(player, "<red>Purchase limit reached for this offer.");
            case NO_SPACE -> GuiService.message(player, "<red>Your loadout has no room for that.");
            case UNKNOWN_OFFER -> GuiService.message(player, "<red>That offer is no longer available.");
            case NOT_PARTICIPANT, ROUND_NOT_RUNNING -> {
                GuiService.message(player, "<red>The round is no longer active for you.");
                player.closeInventory();
            }
        }
    }
}
