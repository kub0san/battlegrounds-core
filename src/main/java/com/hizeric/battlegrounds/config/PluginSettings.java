package com.hizeric.battlegrounds.config;

import com.hizeric.battlegrounds.kit.KitDefinition;
import com.hizeric.battlegrounds.market.MarketCatalog;
import com.hizeric.battlegrounds.market.MarketOffer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The intentionally configurable values. Everything else is a Java constant.
 *
 * <p>{@link #hub()} is cloned on the way in and out, so a caller cannot move the stored point.
 * The FFA kit and market catalogue are parsed (and validated) on every load; see
 * {@link KitDefinition} and {@link MarketCatalog}.</p>
 */
public record PluginSettings(
        int roundDurationSeconds,
        int roundWarningSeconds,
        boolean pauseWhenEmpty,
        boolean protectionEnabled,
        int restoreMsPerTick,
        int restoreBlocksPerTick,
        int restoreChunksPerTick,
        Location hub,
        int startingCredits,
        int creditsPerKill,
        KitDefinition kit,
        List<MarketOffer> marketOffers,
        boolean marketEnabled,
        Set<Material> consumables) {

    /** Shared {@code arena.restore.blocks-per-tick} range; {@code ArenaConfig} clamps to the same bounds. */
    public static final int MIN_RESTORE_BLOCKS_PER_TICK = 16;
    public static final int MAX_RESTORE_BLOCKS_PER_TICK = 100_000;

    /** Materials treated as consumable counts (never arrangement items, never refilled). */
    public static final Set<Material> DEFAULT_CONSUMABLES = Set.of(
            Material.ARROW, Material.BREAD, Material.BEEF, Material.COOKED_BEEF,
            Material.PORKCHOP, Material.COOKED_PORKCHOP, Material.CHICKEN, Material.COOKED_CHICKEN,
            Material.MUTTON, Material.COOKED_MUTTON, Material.RABBIT, Material.COOKED_RABBIT,
            Material.COD, Material.COOKED_COD, Material.SALMON, Material.COOKED_SALMON,
            Material.GOLDEN_APPLE, Material.ENCHANTED_GOLDEN_APPLE, Material.ENDER_PEARL,
            Material.CHORUS_FRUIT, Material.SNOWBALL, Material.EGG,
            Material.SPLASH_POTION, Material.LINGERING_POTION,
            Material.FIREWORK_ROCKET, Material.MILK_BUCKET, Material.HONEY_BOTTLE,
            Material.OMINOUS_BOTTLE, Material.MUSHROOM_STEW, Material.RABBIT_STEW,
            Material.BEETROOT_SOUP, Material.SUSPICIOUS_STEW, Material.PUFFERFISH);

    public PluginSettings {
        hub = hub == null ? null : hub.clone();
        kit = kit == null ? KitDefinition.defaults() : kit;
        marketOffers = marketOffers == null ? MarketCatalog.defaults() : List.copyOf(marketOffers);
        consumables = consumables == null ? DEFAULT_CONSUMABLES : Set.copyOf(consumables);
    }

    @Override
    public Location hub() {
        return hub == null ? null : hub.clone();
    }

    /** Test seam: a copy pointed at a different hub world; production reads the hub from config. */
    public PluginSettings withHub(Location hub) {
        return new PluginSettings(roundDurationSeconds, roundWarningSeconds, pauseWhenEmpty,
                protectionEnabled, restoreMsPerTick, restoreBlocksPerTick, restoreChunksPerTick, hub,
                startingCredits, creditsPerKill, kit, marketOffers, marketEnabled, consumables);
    }

    public static PluginSettings defaults() {
        return new PluginSettings(1200, 15, true, true, 5, 256, 4, null,
                0, 10, KitDefinition.defaults(), MarketCatalog.defaults(), true, DEFAULT_CONSUMABLES);
    }

    public static PluginSettings from(FileConfiguration config, Logger logger) {
        int duration = clamp(config, logger, "round.duration-seconds", 1200, 60, 86400);
        int warning = clamp(config, logger, "round.warning-seconds", 15, 1, 300);
        boolean pause = config.getBoolean("round.pause-when-empty", true);
        boolean protection = config.getBoolean("arena.protection-enabled", true);
        int ms = clamp(config, logger, "arena.restore.ms-per-tick", 5, 1, 50);
        int blocks = clamp(config, logger, "arena.restore.blocks-per-tick", 256,
                MIN_RESTORE_BLOCKS_PER_TICK, MAX_RESTORE_BLOCKS_PER_TICK);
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

        int startingCredits = clamp(config, logger, "ffa.starting-credits", 0, 0, 1_000_000);
        int creditsPerKill = clamp(config, logger, "ffa.credits-per-kill", 10, 0, 10_000);
        KitDefinition kit = KitDefinition.from(config, logger);
        MarketCatalog catalog = MarketCatalog.from(config, logger);
        Set<Material> consumables = parseConsumables(config, logger);

        return new PluginSettings(duration, warning, pause, protection, ms, blocks, chunks, hub,
                startingCredits, creditsPerKill, kit, catalog.offers(), catalog.enabled(), consumables);
    }

    private static Set<Material> parseConsumables(FileConfiguration config, Logger logger) {
        if (!config.isSet("ffa.consumables")) return DEFAULT_CONSUMABLES;
        Set<Material> result = EnumSet.noneOf(Material.class);
        for (String name : config.getStringList("ffa.consumables")) {
            Material material = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
            if (material == null || !material.isItem()) {
                logger.warning("config ffa.consumables entry '" + name + "' is not a valid item; skipped");
                continue;
            }
            result.add(material);
        }
        return result;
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
