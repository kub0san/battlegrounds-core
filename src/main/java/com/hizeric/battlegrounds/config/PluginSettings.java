package com.hizeric.battlegrounds.config;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.logging.Logger;

/**
 * The few intentionally configurable values. Everything else is a Java constant.
 *
 * <p>{@link #hub()} is cloned on the way in and out, so a caller cannot move the stored point.</p>
 */
public record PluginSettings(
        int roundDurationSeconds,
        int roundWarningSeconds,
        boolean pauseWhenEmpty,
        boolean protectionEnabled,
        int restoreMsPerTick,
        int restoreBlocksPerTick,
        int restoreChunksPerTick,
        Location hub) {

    public PluginSettings {
        hub = hub == null ? null : hub.clone();
    }

    @Override
    public Location hub() {
        return hub == null ? null : hub.clone();
    }

    public PluginSettings withHub(Location hub) {
        return new PluginSettings(roundDurationSeconds, roundWarningSeconds, pauseWhenEmpty,
                protectionEnabled, restoreMsPerTick, restoreBlocksPerTick, restoreChunksPerTick, hub);
    }

    public static PluginSettings defaults() {
        return new PluginSettings(1200, 15, true, true, 5, 256, 4, null);
    }

    public static PluginSettings from(FileConfiguration config, Logger logger) {
        int duration = clamp(config, logger, "round.duration-seconds", 1200, 60, 86400);
        int warning = clamp(config, logger, "round.warning-seconds", 15, 1, 300);
        boolean pause = config.getBoolean("round.pause-when-empty", true);
        boolean protection = config.getBoolean("arena.protection-enabled", true);
        int ms = clamp(config, logger, "arena.restore.ms-per-tick", 5, 1, 50);
        int blocks = clamp(config, logger, "arena.restore.blocks-per-tick", 256, 1, 4096);
        int chunks = clamp(config, logger, "arena.restore.chunks-per-tick", 4, 1, 64);

        String worldName = config.getString("hub.world", "");
        World world = worldName == null || worldName.isBlank() ? null : Bukkit.getWorld(worldName);
        if (world == null && worldName != null && !worldName.isBlank()) {
            logger.warning("config hub.world='" + worldName + "' is not a loaded world; hub point disabled");
        }
        Location hub = world == null ? null : new Location(world,
                config.getDouble("hub.x", 0.5),
                config.getDouble("hub.y", 64.0),
                config.getDouble("hub.z", 0.5),
                (float) config.getDouble("hub.yaw", 0.0),
                (float) config.getDouble("hub.pitch", 0.0));

        return new PluginSettings(duration, warning, pause, protection, ms, blocks, chunks, hub);
    }

    private static int clamp(FileConfiguration config, Logger logger, String path,
                             int fallback, int min, int max) {
        int value = config.getInt(path, fallback);
        int clamped = Math.max(min, Math.min(max, value));
        if (clamped != value) {
            logger.warning("config " + path + "=" + value + " is outside [" + min + ", " + max
                    + "]; using " + clamped);
        }
        return clamped;
    }
}
