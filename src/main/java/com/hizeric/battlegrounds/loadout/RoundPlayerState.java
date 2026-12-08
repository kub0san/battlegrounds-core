package com.hizeric.battlegrounds.loadout;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * All round-scoped loadout state for one participant: immutable base kit, purchased equipment,
 * and upgrade levels. Credits/stats live in their own services; this type is the loadout half
 * of round-player state (design spec §8.1) and is discarded wholesale at round end.
 */
public final class RoundPlayerState {

    private BaseKitAssignment baseKit;
    private PurchasedEquipment purchased;
    private final Map<String, Integer> upgrades;

    public RoundPlayerState(BaseKitAssignment baseKit, PurchasedEquipment purchased,
                            Map<String, Integer> upgrades) {
        this.baseKit = Objects.requireNonNull(baseKit, "baseKit");
        this.purchased = purchased == null ? PurchasedEquipment.empty() : purchased;
        this.upgrades = upgrades == null ? new HashMap<>() : new HashMap<>(upgrades);
    }

    public BaseKitAssignment baseKit() {
        return baseKit;
    }

    public PurchasedEquipment purchased() {
        return purchased;
    }

    /** Live mutable upgrade levels (offerId → level). */
    public Map<String, Integer> upgrades() {
        return upgrades;
    }

    public void replacePurchased(PurchasedEquipment purchased) {
        this.purchased = Objects.requireNonNull(purchased, "purchased");
    }

    public RoundPlayerState copy() {
        return new RoundPlayerState(baseKit.copy(), purchased.copy(), upgrades);
    }
}
