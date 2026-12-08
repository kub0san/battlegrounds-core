package com.hizeric.battlegrounds.arena;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Reads a player's WorldEdit cuboid selection reflectively, via WorldEdit's own
 * classloader. This class deliberately has no WorldEdit imports and no
 * compile-time link to WorldEdit: with the plugin absent it is never queried
 * beyond {@link #enabled()}, and every failure degrades to
 * {@link Status#UNAVAILABLE} so callers fall back to the battlegrounds wand.
 *
 * <p>Verified against WorldEdit 7.x API docs (2026-12-08): adapt the Bukkit
 * player, take the session from the session manager, read
 * {@code getSelectionWorld()} then {@code getSelection(world)} (throws
 * {@code IncompleteRegionException} when undefined), and take
 * {@code getPos1()}/{@code getPos2()} from the cuboid region.</p>
 */
public final class WorldEditSelection {

    public enum Status {OK, NONE, UNAVAILABLE}

    public record Result(Status status, World world, BlockPosition pos1, BlockPosition pos2) {
        static Result of(Status status) {
            return new Result(status, null, null, null);
        }
    }

    private WorldEditSelection() {
    }

    public static boolean enabled() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("WorldEdit");
        return plugin != null && plugin.isEnabled();
    }

    /** NONE = no (cuboid) selection or selection undefined; UNAVAILABLE = reflection failed. */
    public static Result read(Player player, Logger logger) {
        Objects.requireNonNull(player, "player");
        try {
            Plugin wePlugin = Bukkit.getPluginManager().getPlugin("WorldEdit");
            if (wePlugin == null || !wePlugin.isEnabled()) return Result.of(Status.NONE);
            ClassLoader loader = wePlugin.getClass().getClassLoader();

            Class<?> adapter = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter", true, loader);
            Object wePlayer = adapter.getMethod("adapt", Player.class).invoke(null, player);

            Class<?> worldEdit = Class.forName("com.sk89q.worldedit.WorldEdit", true, loader);
            Object instance = worldEdit.getMethod("getInstance").invoke(null);
            Object manager = worldEdit.getMethod("getSessionManager").invoke(instance);
            Class<?> sessionOwner = Class.forName("com.sk89q.worldedit.session.SessionOwner", true, loader);
            Object session = manager.getClass().getMethod("get", sessionOwner).invoke(manager, wePlayer);
            if (session == null) return Result.of(Status.NONE);

            Object selectionWorld = session.getClass().getMethod("getSelectionWorld").invoke(session);
            if (selectionWorld == null) return Result.of(Status.NONE);

            Class<?> weWorld = Class.forName("com.sk89q.worldedit.world.World", true, loader);
            Object region;
            try {
                region = session.getClass().getMethod("getSelection", weWorld)
                        .invoke(session, selectionWorld);
            } catch (InvocationTargetException e) {
                if (e.getCause() != null
                        && "IncompleteRegionException".equals(e.getCause().getClass().getSimpleName())) {
                    return Result.of(Status.NONE);
                }
                throw e;
            }
            if (region == null) return Result.of(Status.NONE);

            Class<?> cuboid = Class.forName("com.sk89q.worldedit.regions.CuboidRegion", true, loader);
            if (!cuboid.isInstance(region)) return Result.of(Status.NONE);

            BlockPosition pos1 = vector(cuboid.getMethod("getPos1").invoke(region));
            BlockPosition pos2 = vector(cuboid.getMethod("getPos2").invoke(region));
            Object adaptedWorld = adapter.getMethod("adapt", weWorld).invoke(null, selectionWorld);
            if (pos1 == null || pos2 == null || !(adaptedWorld instanceof World world)) {
                return Result.of(Status.UNAVAILABLE);
            }
            return new Result(Status.OK, world, pos1, pos2);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (logger != null) {
                logger.warning("Could not read the WorldEdit selection for " + player.getName()
                        + " (" + e + "); falling back to the battlegrounds selection.");
            }
            return Result.of(Status.UNAVAILABLE);
        }
    }

    private static BlockPosition vector(Object blockVector) throws ReflectiveOperationException {
        if (blockVector == null) return null;
        Integer x = coord(blockVector, "getX", "getBlockX");
        Integer y = coord(blockVector, "getY", "getBlockY");
        Integer z = coord(blockVector, "getZ", "getBlockZ");
        return x == null || y == null || z == null ? null : new BlockPosition(x, y, z);
    }

    private static Integer coord(Object target, String primary, String fallback)
            throws ReflectiveOperationException {
        for (String name : new String[]{primary, fallback}) {
            try {
                Method method = target.getClass().getMethod(name);
                Object value = method.invoke(target);
                return value instanceof Number number ? number.intValue() : null;
            } catch (NoSuchMethodException ignored) {
                // try the alternate accessor name
            }
        }
        return null;
    }
}
