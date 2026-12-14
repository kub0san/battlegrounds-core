package com.hizeric.battlegrounds.market;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.economy.CreditService;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.loadout.RoundPlayerState;
import com.hizeric.battlegrounds.round.Round;
import com.hizeric.battlegrounds.round.RoundState;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Purchase validation and execution by prepare-and-commit: every check and the complete
 * proposed state are validated on copies first; only then are balance, purchased equipment
 * and upgrade levels committed together. There is no deduct-then-refund path. The GUI never
 * prices or deducts anything. Main-thread only.
 */
public final class MarketService {

    /**
     * Hard cap on a player's total purchased max-health bonus: the vanilla attribute ceiling
     * (1024) minus the base value (20), so the effective attribute can never exceed it either.
     */
    public static final double MAX_CUMULATIVE_HEALTH_BONUS = 1004.0;

    public enum PurchaseResult {
        SUCCESS,
        ROUND_NOT_RUNNING,
        NOT_PARTICIPANT,
        UNKNOWN_OFFER,
        LIMIT_REACHED,
        UNAFFORDABLE,
        NO_SPACE,
        /**
         * Economics committed (charged exactly once, authoritative state complete) but the
         * live projection failed: the player has paid and owns the item, it just is not in
         * their inventory until the next loadout apply. Never reported as SUCCESS.
         */
        FAILURE_TO_APPLY
    }

    private final Plugin plugin;
    private final Supplier<PluginSettings> settings;
    private final CreditService credits;
    private final LoadoutService loadouts;
    private final Map<UUID, Map<String, Integer>> counts = new HashMap<>();

    private Supplier<Round> roundSupplier = () -> null;

    public MarketService(Plugin plugin, Supplier<PluginSettings> settings,
                         CreditService credits, LoadoutService loadouts) {
        this.plugin = plugin;
        this.settings = settings;
        this.credits = credits;
        this.loadouts = loadouts;
    }

    /** Wired after RoundService exists; purchases fail safe (ROUND_NOT_RUNNING) until bound. */
    public void bindRound(Supplier<Round> roundSupplier) {
        this.roundSupplier = roundSupplier;
    }

    public MarketCatalog catalog() {
        PluginSettings current = settings.get();
        return new MarketCatalog(current.marketOffers(), current.marketEnabled());
    }

    public void clearRound() {
        counts.clear();
    }

    public int purchaseCount(UUID player, String offerId) {
        return counts.getOrDefault(player, Map.of()).getOrDefault(offerId, 0);
    }

    public int upgradeLevel(UUID player, String offerId) {
        RoundPlayerState state = loadouts.state(player).orElse(null);
        return state == null ? 0 : state.upgrades().getOrDefault(offerId, 0);
    }

    public PurchaseResult purchase(Player player, String offerId) {
        if (player == null) return PurchaseResult.NOT_PARTICIPANT;
        Round round = roundSupplier.get();
        if (round == null || round.state() != RoundState.RUNNING) return PurchaseResult.ROUND_NOT_RUNNING;
        UUID uuid = player.getUniqueId();
        if (!round.isParticipant(uuid)) return PurchaseResult.NOT_PARTICIPANT;
        MarketCatalog catalog = catalog();
        MarketOffer offer = catalog.find(offerId).orElse(null);
        if (offer == null) return PurchaseResult.UNKNOWN_OFFER;
        if (offer.maxPurchases() > 0 && purchaseCount(uuid, offer.id()) >= offer.maxPurchases()) {
            return PurchaseResult.LIMIT_REACHED;
        }
        if (!credits.isRegistered(uuid) || credits.balance(uuid) < offer.price()) {
            return PurchaseResult.UNAFFORDABLE;
        }
        // Reconcile first: rebuilds come from authoritative counts, so eating/dropping since the
        // last rebuild must be reflected before anything is recomposed (else it replenishes).
        loadouts.reconcileConsumables(player);
        RoundPlayerState current = loadouts.state(uuid).orElse(null);
        if (current == null) return PurchaseResult.NO_SPACE;

        // Prepare on a copy and validate the complete proposed state.
        RoundPlayerState proposed = current.copy();
        if (offer.kind() == MarketOffer.Kind.ITEM) {
            var grant = offer.grant();
            if (loadouts.isConsumable(grant.getType())) {
                LoadoutService.addConsumable(proposed.purchased().consumableCounts(),
                        grant, grant.getAmount());
            } else if (!LoadoutService.placeDurable(proposed.purchased(), grant)) {
                return PurchaseResult.NO_SPACE;
            }
            if (!loadouts.fits(proposed)) return PurchaseResult.NO_SPACE;
        } else {
            if (maxHealthOf(player) == null) return PurchaseResult.NO_SPACE;
            int level = proposed.upgrades().getOrDefault(offer.id(), 0) + 1;
            proposed.upgrades().put(offer.id(), level);
            // Explicit cumulative cap: per-offer limits are not enough when max-purchases is 0
            // (unlimited) — the total bonus is bounded here, not by attribute clamping.
            if (cumulativeHealthBonus(proposed, catalog) > MAX_CUMULATIVE_HEALTH_BONUS) {
                return PurchaseResult.LIMIT_REACHED;
            }
        }

        // Commit balance + state together, then reflect into the live player.
        if (!credits.trySpend(uuid, offer.price())) return PurchaseResult.UNAFFORDABLE;
        counts.computeIfAbsent(uuid, k -> new HashMap<>()).merge(offer.id(), 1, Integer::sum);
        loadouts.replaceState(uuid, proposed);
        if (offer.kind() == MarketOffer.Kind.ITEM) {
            if (!loadouts.applyTo(player)) {
                // Economics stay committed (no refund/re-charge): the purchase is owned and
                // lands on the next apply. Tell the player honestly instead of SUCCESS.
                plugin.getLogger().warning("Purchased loadout for " + uuid
                        + " could not be fully projected into the inventory");
                player.sendMessage(net.kyori.adventure.text.Component.text(
                        "Purchase charged, but it could not be placed in your inventory yet"
                                + " — it will appear when your loadout is next applied.",
                        net.kyori.adventure.text.format.NamedTextColor.YELLOW));
                return PurchaseResult.FAILURE_TO_APPLY;
            }
        } else {
            applyUpgrades(player, catalog);
        }
        return PurchaseResult.SUCCESS;
    }

    /** Total max-health bonus of a proposed state across every max-health offer. */
    private static double cumulativeHealthBonus(RoundPlayerState state, MarketCatalog catalog) {
        double total = 0.0;
        for (MarketOffer offer : catalog.offers()) {
            if (offer.kind() == MarketOffer.Kind.MAX_HEALTH) {
                total += offer.upgradeAmount() * state.upgrades().getOrDefault(offer.id(), 0);
            }
        }
        return total;
    }

    /** (Re)applies purchased max-health upgrades: remove own keys, re-add current levels. */
    public void applyUpgrades(Player player) {
        if (player != null) applyUpgrades(player, catalog());
    }

    /** Removes only battlegrounds-owned max-health modifiers and clamps health if needed. */
    public void removeUpgrades(Player player) {
        if (player == null) return;
        AttributeInstance attribute = maxHealthOf(player);
        if (attribute == null) return;
        removeOwnUpgrades(attribute);
        if (!player.isDead() && player.getHealth() > attribute.getValue()) {
            player.setHealth(attribute.getValue());
        }
    }

    private void applyUpgrades(Player player, MarketCatalog catalog) {
        AttributeInstance attribute = maxHealthOf(player);
        if (attribute == null) return;
        removeOwnUpgrades(attribute);
        UUID uuid = player.getUniqueId();
        for (MarketOffer offer : catalog.offers()) {
            if (offer.kind() != MarketOffer.Kind.MAX_HEALTH) continue;
            int level = upgradeLevel(uuid, offer.id());
            if (level > 0) {
                attribute.addModifier(new AttributeModifier(
                        upgradeKey(offer.id()), offer.upgradeAmount() * level,
                        AttributeModifier.Operation.ADD_NUMBER));
            }
        }
    }

    /**
     * Removes every modifier owned by this plugin (our namespace + {@code ffa_upgrade_}
     * prefix), independent of the current catalog — so an offer deleted from the config
     * can never strand its modifier, including on offline crash recovery.
     */
    private void removeOwnUpgrades(AttributeInstance attribute) {
        for (AttributeModifier modifier : new java.util.ArrayList<>(attribute.getModifiers())) {
            NamespacedKey key = modifier.getKey();
            if (key.getNamespace().equalsIgnoreCase(plugin.getName())
                    && key.getKey().startsWith("ffa_upgrade_")) {
                attribute.removeModifier(modifier);
            }
        }
    }

    private AttributeInstance maxHealthOf(Player player) {
        try {
            return player.getAttribute(Attribute.MAX_HEALTH);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private NamespacedKey upgradeKey(String offerId) {
        String sanitized = offerId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
        return new NamespacedKey(plugin, "ffa_upgrade_" + sanitized);
    }
}
