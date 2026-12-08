package com.hizeric.battlegrounds.market;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Objects;

/**
 * One purchasable offer, identified by a stable {@code id} (never by display name).
 * An ITEM offer grants a cloned template stack; a MAX_HEALTH offer grants a permanent-for-the-
 * round max-health increase. {@code maxPurchases} 0 means unlimited.
 */
public record MarketOffer(
        String id,
        Kind kind,
        Material icon,
        String name,
        List<String> lore,
        int price,
        int maxPurchases,
        ItemStack grant,
        double upgradeAmount) {

    public enum Kind {
        ITEM,
        MAX_HEALTH
    }

    public MarketOffer {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(icon, "icon");
        name = name == null || name.isBlank() ? id : name;
        lore = lore == null ? List.of() : List.copyOf(lore);
        grant = grant == null ? null : grant.clone();
    }

    @Override
    public ItemStack grant() {
        return grant == null ? null : grant.clone();
    }

    public static MarketOffer item(String id, Material material, int amount,
                                   String name, List<String> lore, int price, int maxPurchases) {
        ItemStack grant = new ItemStack(Objects.requireNonNull(material, "material"),
                Math.max(1, amount));
        return new MarketOffer(id, Kind.ITEM, material, name, lore, price, maxPurchases, grant, 0);
    }

    public static MarketOffer maxHealth(String id, Material icon, double amount,
                                        String name, List<String> lore, int price, int maxPurchases) {
        return new MarketOffer(id, Kind.MAX_HEALTH, icon, name, lore, price, maxPurchases, null, amount);
    }
}
