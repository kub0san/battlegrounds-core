package com.hizeric.battlegrounds.arena;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.logging.Logger;

/**
 * Moves every online player out of an arena footprint before a restore.
 *
 * <p>The configured hub is preferred and may live in another world. When it is missing, unsafe or
 * inside the footprint, fallback destinations inside the arena world (world spawn, then the four
 * corners 32 blocks outside the bounds) are tried. Returns true only when no online player remains
 * horizontally inside the region afterwards.</p>
 */
public final class ArenaEvacuation {

    private ArenaEvacuation() {
    }

    public static boolean evacuate(ArenaRegion region, Location hub, Logger logger) {
        if (region == null) return true;
        boolean success = true;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!region.containsHorizontal(player.getLocation())) continue;
            Location destination = safeDestination(region, hub, player.getWorld());
            if (destination == null || !player.teleport(destination)
                    || region.containsHorizontal(player.getLocation())) {
                success = false;
                if (logger != null) {
                    logger.warning("Could not evacuate " + player.getName()
                            + " from the arena; regeneration must not start.");
                }
            }
        }
        return success;
    }

    /**
     * A safe destination for a player inside {@code region}: the hub when valid, otherwise a point
     * in the arena world outside the footprint. {@code null} when nothing safe exists.
     */
    public static Location safeDestination(ArenaRegion region, Location hub, World fallbackWorld) {
        if (region == null) return hub == null || hub.getWorld() == null ? null : hub.clone();
        World arenaWorld = fallbackWorld != null ? fallbackWorld : region.world();
        if (hub != null && safeHub(region, hub)) return hub.clone();
        if (arenaWorld == null) return null;

        Location spawn = arenaWorld.getSpawnLocation();
        if (safeFallback(region, spawn, arenaWorld)) return spawn;

        int y = Math.max(arenaWorld.getMinHeight(),
                Math.min(region.max().y() + 5, arenaWorld.getMaxHeight() - 1));
        int[][] offsets = {{-32, -32}, {-32, 32}, {32, -32}, {32, 32}};
        for (int[] offset : offsets) {
            int x = offset[0] < 0 ? region.min().x() + offset[0] : region.max().x() + offset[0];
            int z = offset[1] < 0 ? region.min().z() + offset[1] : region.max().z() + offset[1];
            Location candidate = new Location(arenaWorld, x + 0.5, y + 0.5, z + 0.5);
            if (safeFallback(region, candidate, arenaWorld)) return candidate;
        }
        return null;
    }

    private static boolean safeHub(ArenaRegion region, Location hub) {
        World world = hub.getWorld();
        if (world == null) return false;
        if (hub.getBlockY() < world.getMinHeight() || hub.getBlockY() >= world.getMaxHeight()) return false;
        if (!world.getWorldBorder().isInside(hub)) return false;
        // A hub inside the arena world must be outside the footprint; any other world is outside.
        return !region.inWorld(world) || !region.containsHorizontal(hub);
    }

    private static boolean safeFallback(ArenaRegion region, Location location, World arenaWorld) {
        if (location == null || location.getWorld() == null
                || !arenaWorld.equals(location.getWorld())) return false;
        if (location.getBlockY() < arenaWorld.getMinHeight()
                || location.getBlockY() >= arenaWorld.getMaxHeight()) return false;
        if (!arenaWorld.getWorldBorder().isInside(location)) return false;
        return !region.containsHorizontal(location);
    }
}
