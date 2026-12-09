package com.hizeric.battlegrounds.arena;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Moves every online player out of an arena footprint before a restore.
 *
 * <p>The configured hub is preferred and may live in another world. When it is missing, unsafe or
 * inside the footprint, fallback destinations inside the arena world (world spawn, then the four
 * corners 32 blocks outside the bounds, placed on the surface of already-loaded chunks and never
 * over liquid or a hazard) are tried. Riders are dismounted and passengers ejected first, because a
 * mounted player cannot be teleported. Returns true only when no online player remains
 * horizontally inside the region afterwards.</p>
 *
 * <p>{@link #evacuate} teleports synchronously; {@link #evacuateAsync} uses
 * {@code teleportAsync}, which does not stall the tick when a destination chunk is not loaded.</p>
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
            release(player);
            if (destination == null || !player.teleport(destination)
                    || region.containsHorizontal(player.getLocation())) {
                success = false;
                warn(logger, player);
            }
        }
        return success;
    }

    /** Completes (on the main thread under Paper) with true only if everyone is out afterwards. */
    public static CompletableFuture<Boolean> evacuateAsync(ArenaRegion region, Location hub, Logger logger) {
        if (region == null) return CompletableFuture.completedFuture(true);
        List<Player> inside = new ArrayList<>();
        List<CompletableFuture<Boolean>> moves = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!region.containsHorizontal(player.getLocation())) continue;
            inside.add(player);
            Location destination = safeDestination(region, hub, player.getWorld());
            if (destination == null) {
                warn(logger, player);
                moves.add(CompletableFuture.completedFuture(false));
                continue;
            }
            release(player);
            moves.add(player.teleportAsync(destination).exceptionally(error -> false));
        }
        return CompletableFuture.allOf(moves.toArray(new CompletableFuture[0])).thenApply(ignored -> {
            boolean success = true;
            for (int i = 0; i < inside.size(); i++) {
                Player player = inside.get(i);
                if (!moves.get(i).join() || (player.isOnline() && region.containsHorizontal(player.getLocation()))) {
                    success = false;
                    warn(logger, player);
                }
            }
            return success;
        });
    }

    private static void warn(Logger logger, Player player) {
        if (logger != null) {
            logger.warning("Could not evacuate " + player.getName()
                    + " from the arena; regeneration must not start.");
        }
    }

    /** A mounted player, or one carrying passengers, cannot be teleported. */
    private static void release(Player player) {
        if (player.isInsideVehicle()) player.leaveVehicle();
        for (Entity passenger : new ArrayList<>(player.getPassengers())) player.removePassenger(passenger);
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

        int[][] offsets = {{-32, -32}, {-32, 32}, {32, -32}, {32, 32}};
        for (int[] offset : offsets) {
            int x = offset[0] < 0 ? region.min().x() + offset[0] : region.max().x() + offset[0];
            int z = offset[1] < 0 ? region.min().z() + offset[1] : region.max().z() + offset[1];
            Location candidate = surface(arenaWorld, x, z);
            if (candidate != null && safeFallback(region, candidate, arenaWorld)) return candidate;
        }
        return null;
    }

    /** Standing spot on top of the column at (x, z), or null when the surface is hazardous.
     *  Only reached when both hub and world spawn are unusable, so the rare synchronous chunk
     *  load at the corner is acceptable (evacuation already runs on the main thread). */
    private static Location surface(World world, int x, int z) {
        int top = world.getHighestBlockYAt(x, z);
        Block ground = world.getBlockAt(x, top, z);
        if (isHazard(ground)) return null;
        int y = top + 1;
        if (y + 1 >= world.getMaxHeight()) return null;
        if (!world.getBlockAt(x, y, z).isPassable() || !world.getBlockAt(x, y + 1, z).isPassable()) return null;
        return new Location(world, x + 0.5, y, z + 0.5);
    }

    private static boolean isHazard(Block ground) {
        Material type = ground.getType();
        return ground.isLiquid() || type == Material.LAVA || type == Material.FIRE || type == Material.SOUL_FIRE
                || type == Material.MAGMA_BLOCK || type == Material.CACTUS || type == Material.CAMPFIRE
                || type == Material.SOUL_CAMPFIRE || type == Material.SWEET_BERRY_BUSH
                || type == Material.POINTED_DRIPSTONE || type == Material.POWDER_SNOW
                || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR;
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
