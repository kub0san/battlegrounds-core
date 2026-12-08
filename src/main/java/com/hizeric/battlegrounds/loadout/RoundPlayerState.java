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
    /** True once this state has been projected into a live round inventory (harvest gate). */
    private boolean deployed;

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

    public RoundPlayerState copy() {
        RoundPlayerState copy = new RoundPlayerState(baseKit.copy(), purchased.copy(), upgrades);
        copy.deployed = deployed;
        return copy;
    }

    public boolean isDeployed() {
        return deployed;
    }

    public void markDeployed() {
        deployed = true;
    }

    public void markUndeployed() {
        deployed = false;
    }
}
