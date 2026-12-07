package com.hizeric.battlegrounds.round;

import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;

/**
 * Boss-bar progress for an arena reconcile. Shown to every online player, because round-end
 * evacuation usually puts the players in another world while the arena rebuilds.
 */
public final class RestoreProgress {

    private BossBar bossBar;

    public void start() {
        finish();
        bossBar = Bukkit.createBossBar("Restoring arena 0%", BarColor.BLUE, BarStyle.SEGMENTED_20);
        bossBar.setProgress(0.0);
        for (Player player : Bukkit.getOnlinePlayers()) bossBar.addPlayer(player);
    }

    /** Lets a player who joined mid-restore see the bar. */
    public void add(Player player) {
        if (bossBar != null && player != null) bossBar.addPlayer(player);
    }

    public void update(int percent) {
        if (bossBar == null) return;
        int clamped = Math.max(0, Math.min(100, percent));
        bossBar.setProgress(clamped / 100.0);
        bossBar.setTitle("Restoring arena " + clamped + "%");
    }

    public void finish() {
        if (bossBar == null) return;
        bossBar.removeAll();
        bossBar = null;
    }
}
