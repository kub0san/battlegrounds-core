package com.hizeric.battlegrounds.arena;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.Objects;
import java.util.UUID;

/**
 * Definition of an arena footprint. Geometry only: normalized, immutable bounds plus the world
 * identity. It never loads or creates a world from a hot path; {@link #world()} is a plain lookup.
 */
public final class ArenaRegion {

    private final UUID worldId;
    private final String worldName;
    private final BlockPosition min;
    private final BlockPosition max;

    public ArenaRegion(UUID worldId, String worldName, BlockPosition min, BlockPosition max) {
        Objects.requireNonNull(min, "min");
        Objects.requireNonNull(max, "max");
        this.worldId = worldId;
        this.worldName = worldName;
        this.min = new BlockPosition(
                Math.min(min.x(), max.x()), Math.min(min.y(), max.y()), Math.min(min.z(), max.z()));
        this.max = new BlockPosition(
                Math.max(min.x(), max.x()), Math.max(min.y(), max.y()), Math.max(min.z(), max.z()));
    }

    public UUID worldId() {
        return worldId;
    }

    public String worldName() {
        return worldName;
    }

    public BlockPosition min() {
        return min;
    }

    public BlockPosition max() {
        return max;
    }

    public World world() {
        World world = worldId == null ? null : Bukkit.getWorld(worldId);
        if (world != null) return world;
        return worldName == null || worldName.isBlank() ? null : Bukkit.getWorld(worldName);
    }

    /** Compares the persisted UUID and then the name; never triggers a world load. */
    public boolean inWorld(World other) {
        if (other == null) return false;
        if (worldId != null && worldId.equals(other.getUID())) return true;
        return worldName != null && worldName.equals(other.getName());
    }

    public boolean containsBlock(int x, int y, int z) {
        return x >= min.x() && x <= max.x()
                && y >= min.y() && y <= max.y()
                && z >= min.z() && z <= max.z();
    }

    public boolean containsBlock(World world, int x, int y, int z) {
        return containsBlock(x, y, z) && inWorld(world);
    }

    /** Ignores Y, so being above or below the map still counts as inside. */
    public boolean containsHorizontal(Location location) {
        if (location == null) return false;
        int x = location.getBlockX();
        int z = location.getBlockZ();
        if (x < min.x() || x > max.x() || z < min.z() || z > max.z()) return false;
        return inWorld(location.getWorld());
    }

    public boolean contains(Location location) {
        if (location == null) return false;
        int y = location.getBlockY();
        return y >= min.y() && y <= max.y() && containsHorizontal(location);
    }

    public int sizeX() {
        return max.x() - min.x() + 1;
    }

    public int sizeY() {
        return max.y() - min.y() + 1;
    }

    public int sizeZ() {
        return max.z() - min.z() + 1;
    }
}
