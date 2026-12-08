package com.hizeric.battlegrounds.market;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * Parses and validates the market catalogue from {@code ffa.market.offers}. Invalid entries
 * (unknown material, duplicate id, negative or missing price, unknown type, non-positive
 * upgrade) are skipped with a warning — they can never become free or duplicated offers.
 * When the section is absent entirely, {@link #defaults()} is used.
 */
public final class MarketCatalog {

    /** Offers beyond this count fail the whole catalogue closed (see {@link #from}). */
    public static final int MAX_OFFERS = 36;
    /** Hard cap for one max-health upgrade (the vanilla attribute ceiling is 1024). */
    public static final double MAX_UPGRADE_AMOUNT = 1024.0;

    private final List<MarketOffer> offers;
    private final Map<String, MarketOffer> byId;
    private final boolean enabled;

    public MarketCatalog(List<MarketOffer> offers) {
        this(offers, true);
    }

    public MarketCatalog(List<MarketOffer> offers, boolean enabled) {
        this.offers = offers == null ? List.of() : List.copyOf(offers);
        this.enabled = enabled;
        Map<String, MarketOffer> map = new LinkedHashMap<>();
        for (MarketOffer offer : this.offers) map.put(offer.id(), offer);
        this.byId = Map.copyOf(map);
    }

    public List<MarketOffer> offers() {
        return offers;
    }

    /** False when validation failed the catalogue closed (>36 offers, or none valid). */
    public boolean enabled() {
        return enabled;
    }

    public Optional<MarketOffer> find(String id) {
        if (!enabled || id == null) return Optional.empty();
        return Optional.ofNullable(byId.get(id));
    }

    public static MarketCatalog from(FileConfiguration config, Logger logger) {
        ConfigurationSection market = config.getConfigurationSection("ffa.market");
        if (market == null || !market.isSet("offers")) return new MarketCatalog(defaults());

        Map<String, MarketOffer> accepted = new LinkedHashMap<>();
        for (var entry : market.getMapList("offers")) {
            MarketOffer offer = parse(entry, logger);
            if (offer == null) continue;
            if (accepted.putIfAbsent(offer.id(), offer) != null) {
                logger.warning("ffa.market offer id '" + offer.id() + "' is defined twice; keeping the first");
            }
        }
        if (accepted.isEmpty()) {
            logger.severe("ffa.market.offers defined no valid offers; the market is DISABLED "
                    + "until the configuration is fixed and reloaded");
            return new MarketCatalog(List.of(), false);
        }
        if (accepted.size() > MAX_OFFERS) {
            logger.severe("ffa.market.offers defines " + accepted.size() + " offers (max "
                    + MAX_OFFERS + "); the market is DISABLED until the catalogue is reduced "
                    + "and reloaded");
            return new MarketCatalog(new ArrayList<>(accepted.values()), false);
        }
        return new MarketCatalog(new ArrayList<>(accepted.values()));
    }

    public static List<MarketOffer> defaults() {
        return List.of(
                MarketOffer.item("arrows", Material.ARROW, 16,
                        "<white>Arrows <gray>x16", List.of("<gray>Restock your bow."), 10, 0),
                MarketOffer.item("cooked_beef", Material.COOKED_BEEF, 4,
                        "<white>Cooked Beef <gray>x4", List.of("<gray>Food for the fight."), 20, 0),
                MarketOffer.item("bow", Material.BOW, 1,
                        "<white>Bow", List.of("<gray>A ranged option."), 40, 1),
                MarketOffer.item("golden_apple", Material.GOLDEN_APPLE, 1,
                        "<gold>Golden Apple", List.of("<gray>Instant health and absorption."), 40, 0),
                MarketOffer.item("shield", Material.SHIELD, 1,
                        "<white>Shield", List.of("<gray>Blocks melee and arrows."), 50, 1),
                MarketOffer.item("ender_pearls", Material.ENDER_PEARL, 2,
                        "<dark_purple>Ender Pearls <gray>x2", List.of("<gray>Blink around the arena."), 60, 0),
                MarketOffer.maxHealth("vitality", Material.HEART_OF_THE_SEA, 4.0,
                        "<red>Vitality <gray>+4 max health",
                        List.of("<gray>Permanent for this round.", "<gray>Max 3 purchases."), 80, 3),
                MarketOffer.item("diamond_sword", Material.DIAMOND_SWORD, 1,
                        "<aqua>Diamond Sword", List.of("<gray>A serious upgrade."), 150, 1),
                MarketOffer.item("diamond_chestplate", Material.DIAMOND_CHESTPLATE, 1,
                        "<aqua>Diamond Chestplate", List.of("<gray>Heavy protection."), 150, 1));
    }

    private static MarketOffer parse(Map<?, ?> entry, Logger logger) {
        Object idValue = entry.get("id");
        String id = idValue == null ? "" : String.valueOf(idValue).trim();
        if (id.isBlank()) {
            logger.warning("ffa.market offer without a valid id; skipped");
            return null;
        }
        // Ids double as modifier-key suffixes: restrict to a safe format so distinct ids
        // can never sanitize into the same key.
        if (!id.matches("[a-z0-9][a-z0-9_.-]*")) {
            logger.warning("ffa.market offer id '" + id + "' is not a safe id "
                    + "([a-z0-9][a-z0-9_.-]*); skipped");
            return null;
        }
        int price = intValue(entry.get("price"), -1);
        if (price < 0) {
            logger.warning("ffa.market offer '" + id + "' has no valid price (" + entry.get("price") + "); skipped");
            return null;
        }
        Object materialName = entry.get("material");
        Material material = materialName == null ? null
                : Material.matchMaterial(String.valueOf(materialName).trim().toUpperCase(Locale.ROOT));
        if (material == null || !material.isItem()) {
            logger.warning("ffa.market offer '" + id + "' has unknown/non-item material '"
                    + materialName + "'; skipped");
            return null;
        }
        String name = entry.get("name") == null ? null : String.valueOf(entry.get("name"));
        List<String> lore = stringList(entry.get("lore"));
        // Absent means unlimited (0); present-but-invalid must skip the offer, never fall back
        // to unlimited.
        int maxPurchases = entry.containsKey("max-purchases")
                ? intValue(entry.get("max-purchases"), -1) : 0;
        if (maxPurchases < 0) {
            // 0 means unlimited, so a negative value must never silently become unlimited.
            logger.warning("ffa.market offer '" + id + "' has negative max-purchases ("
                    + entry.get("max-purchases") + "); skipped");
            return null;
        }

        String type = entry.get("type") == null ? "item" : String.valueOf(entry.get("type")).trim();
        if (type.equalsIgnoreCase("max-health")) {
            double amount = doubleValue(entry.get("upgrade-amount"), 0);
            // Finite and bounded: +Infinity or a huge value would make one purchase unbeatable.
            if (!Double.isFinite(amount) || !(amount > 0) || amount > MAX_UPGRADE_AMOUNT) {
                logger.warning("ffa.market offer '" + id + "' is a max-health upgrade without a "
                        + "finite upgrade-amount in (0, " + MAX_UPGRADE_AMOUNT + "]; skipped");
                return null;
            }
            return MarketOffer.maxHealth(id, material, amount, name, lore, price, maxPurchases);
        }
        if (!type.equalsIgnoreCase("item")) {
            logger.warning("ffa.market offer '" + id + "' has unknown type '" + type + "'; skipped");
            return null;
        }
        int amount = entry.containsKey("amount")
                ? intValue(entry.get("amount"), -1) : 1;
        if (amount < 1 || amount > material.getMaxStackSize()) {
            logger.warning("ffa.market offer '" + id + "' amount " + amount + " is outside [1, "
                    + material.getMaxStackSize() + "]; skipped");
            return null;
        }
        return MarketOffer.item(id, material, amount, name, lore, price, maxPurchases);
    }

    /**
     * Strict integer reading: only finite, integral values inside the int range are accepted.
     * Decimals, NaN, infinity and overflow fall back instead of silently truncating (a NaN
     * price must never become a free offer, nor a NaN limit unlimited).
     */
    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            double numberValue = number.doubleValue();
            if (!Double.isFinite(numberValue) || numberValue != Math.floor(numberValue)
                    || numberValue < Integer.MIN_VALUE || numberValue > Integer.MAX_VALUE) {
                return fallback;
            }
            return (int) numberValue;
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static double doubleValue(Object value, double fallback) {
        if (value instanceof Number number) {
            double numberValue = number.doubleValue();
            return Double.isFinite(numberValue) ? numberValue : fallback;
        }
        if (value instanceof String text) {
            try {
                double parsed = Double.parseDouble(text.trim());
                return Double.isFinite(parsed) ? parsed : fallback;
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        List<String> result = new ArrayList<>();
        for (Object item : list) if (item != null) result.add(String.valueOf(item));
        return result;
    }
}
