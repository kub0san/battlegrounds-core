package com.hizeric.battlegrounds.kit;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.loadout.LoadoutService;

import java.util.function.Supplier;

/** Builds fresh round loadouts from the configured fixed kit definition. */
public final class KitService {

    private final Supplier<PluginSettings> settings;

    public KitService(Supplier<PluginSettings> settings) {
        this.settings = settings;
    }

    /** A brand-new loadout holding clones of the kit template stacks. */
    public LoadoutService.Loadout freshLoadout() {
        KitDefinition kit = settings.get().kit();
        return new LoadoutService.Loadout(
                kit.storageTemplate(), kit.armorTemplate(), kit.offhandTemplate());
    }
}
