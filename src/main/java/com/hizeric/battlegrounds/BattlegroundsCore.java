package com.hizeric.battlegrounds;

import org.bukkit.plugin.java.JavaPlugin;

public final class BattlegroundsCore extends JavaPlugin {

    @Override
    public void onEnable() {
        getLogger().info("battlegrounds-core enabled.");
    }

    @Override
    public void onDisable() {
        getLogger().info("battlegrounds-core disabled.");
    }
}
