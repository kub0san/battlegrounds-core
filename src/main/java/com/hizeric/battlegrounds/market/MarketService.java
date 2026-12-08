package com.hizeric.battlegrounds.market;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.economy.CreditService;
import com.hizeric.battlegrounds.loadout.LoadoutService;
import com.hizeric.battlegrounds.round.Round;
import com.hizeric.battlegrounds.round.RoundState;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Purchase validation and execution. The GUI never prices or deducts anything: it calls
 * {@link #purchase(Player, String)} with a stable offer id and renders the result.
 *
 * <p>Atomicity: every check (running round, participation, known offer, purchase limit,
 * balance, loadout capacity) passes before credits are deducted; the grant that follows is
 * pre-validated, and any grant failure refunds the price in full. Main-thread only.</p>
 */
public final class MarketService {

    public enum PurchaseResult {
        SUCCESS,
        ROUND_NOT_RUNNING,
        NOT_PARTICIPANT,
        UNKNOWN_OFFER,
        LIMIT_REACHED,
        UNAFFORDABLE,
        NO_SPACE,
        GRANT_FAILED
    }

    private final Plugin plugin;
    private final Supplier<PluginSettings> settings;
    private final CreditService credits;
    private final LoadoutService loadouts;
    private final Map<UUID, Map<String, Integer>> counts = new HashMap<>();
    private final Map<UUID, Map<String, Integer>> upgradeLevels = new HashMap<>();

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
        return new MarketCatalog(settings.get().marketOffers());
    }

    public void clearRound() {
        counts.clear();
        upgradeLevels.clear();
    }

    public int purchaseCount(UUID player, String offerId) {
        return counts.getOrDefault(player, Map.of()).getOrDefault(offerId, 0);
    }

    public int upgradeLevel(UUID player, String offerId) {
        return upgradeLevels.getOrDefault(player, Map.of()).getOrDefault(offerId, 0);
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
        if (credits.balance(uuid) < offer.price() || !credits.isRegistered(uuid)) {
            return PurchaseResult.UNAFFORDABLE;
        }
        ItemStack grant = offer.kind() == MarketOffer.Kind.ITEM ? offer.grant() : null;
        if (grant != null && !loadouts.canFit(uuid, grant)) return PurchaseResult.NO_SPACE;

        if (!credits.trySpend(uuid, offer.price())) return PurchaseResult.UNAFFORDABLE;
        try {
            if (offer.kind() == MarketOffer.Kind.ITEM) {
                if (!loadouts.add(uuid, grant)) {
                    refund(uuid, offer.price());
                    return PurchaseResult.GRANT_FAILED;
                }
            } else {
                upgradeLevels.computeIfAbsent(uuid, k -> new HashMap<>())
                        .merge(offer.id(), 1, Integer::sum);
                applyUpgrades(player, catalog);
            }
        } catch (RuntimeException exception) {
            if (offer.kind() == MarketOffer.Kind.MAX_HEALTH) {
                Map<String, Integer> levels = upgradeLevels.get(uuid);
                if (levels != null) {
                    levels.merge(offer.id(), -1, Integer::sum);
                    if (levels.get(offer.id()) <= 0) levels.remove(offer.id());
                }
            }
            refund(uuid, offer.price());
            return PurchaseResult.GRANT_FAILED;
        }
        counts.computeIfAbsent(uuid, k -> new HashMap<>()).merge(offer.id(), 1, Integer::sum);
        return PurchaseResult.SUCCESS;
    }

    /** (Re)applies all purchased max-health upgrades, replacing any stale modifiers. */
    public void applyUpgrades(Player player) {
        if (player != null) applyUpgrades(player, catalog());
    }

    private void applyUpgrades(Player player, MarketCatalog catalog) {
        AttributeInstance attribute;
        try {
            attribute = player.getAttribute(Attribute.MAX_HEALTH);
        } catch (RuntimeException ignored) {
            return;
        }
        if (attribute == null) return;
        UUID uuid = player.getUniqueId();
        for (MarketOffer offer : catalog.offers()) {
            if (offer.kind() != MarketOffer.Kind.MAX_HEALTH) continue;
            NamespacedKey key = upgradeKey(offer.id());
            attribute.removeModifier(key);
            int level = upgradeLevel(uuid, offer.id());
            if (level > 0) {
                attribute.addModifier(new AttributeModifier(
                        key, offer.upgradeAmount() * level, AttributeModifier.Operation.ADD_NUMBER));
            }
        }
    }

    private NamespacedKey upgradeKey(String offerId) {
        String sanitized = offerId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
        return new NamespacedKey(plugin, "ffa_upgrade_" + sanitized);
    }

    private void refund(UUID player, int price) {
        if (price > 0) credits.award(player, price);
    }
}
