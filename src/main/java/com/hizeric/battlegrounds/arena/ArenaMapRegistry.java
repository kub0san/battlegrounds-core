package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.util.MapIds;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * In-memory set of arena maps plus the active id, with the {@code arena.yml} shape:
 * {@code active: <id>} and {@code maps.<id>.{world,world-id,min,max,spawn}}.
 */
public final class ArenaMapRegistry {

    private final Logger logger;
    private final Map<String, ArenaMap> maps = new LinkedHashMap<>();
    private String activeId = MapIds.DEFAULT_MAP_ID;

    public ArenaMapRegistry(Logger logger) {
        this.logger = logger;
    }

    public void load(ConfigurationSection root) {
        maps.clear();
        activeId = MapIds.DEFAULT_MAP_ID;
        if (root == null) return;

        ConfigurationSection mapsNode = root.getConfigurationSection("maps");
        if (mapsNode == null) return;

        String active = normalizeOrNull(root.getString("active", MapIds.DEFAULT_MAP_ID));
        if (active != null) activeId = active;

        for (String rawId : mapsNode.getKeys(false)) {
            String id = normalizeOrNull(rawId);
            if (id == null) {
                logger.warning("Skipping unsafe arena map id '" + rawId + "' in arena.yml");
                continue;
            }
            ArenaMap map = readMap(id, mapsNode.getConfigurationSection(rawId));
            if (map != null) maps.put(id, map);
        }
        if (!maps.containsKey(activeId) && !maps.isEmpty()) {
            activeId = maps.keySet().iterator().next();
        }
    }

    public void save(ConfigurationSection root) {
        root.set("active", activeId);
        ConfigurationSection mapsNode = root.getConfigurationSection("maps");
        if (mapsNode != null) {
            for (String key : new ArrayList<>(mapsNode.getKeys(false))) {
                if (!maps.containsKey(key)) mapsNode.set(key, null);
            }
        }
        mapsNode = root.createSection("maps");
        for (ArenaMap map : maps.values()) writeMap(mapsNode.createSection(map.id()), map);
    }

    public String activeId() {
        return activeId;
    }

    public void setActive(String id) {
        String normalized = normalizeOrNull(id);
        if (normalized != null && maps.containsKey(normalized)) activeId = normalized;
    }

    public ArenaMap activeMap() {
        return maps.get(activeId);
    }

    public ArenaRegion activeRegion() {
        ArenaMap map = activeMap();
        return map == null ? null : map.region();
    }

    public ArenaMap map(String id) {
        String normalized = normalizeOrNull(id);
        return normalized == null ? null : maps.get(normalized);
    }

    public ArenaRegion region(String id) {
        ArenaMap map = map(id);
        return map == null ? null : map.region();
    }

    public boolean hasMap(String id) {
        String normalized = normalizeOrNull(id);
        return normalized != null && maps.containsKey(normalized);
    }

    public List<String> ids() {
        return List.copyOf(maps.keySet());
    }

    public void put(String id, ArenaRegion region, Location spawn) {
        String normalized = normalize(id);
        if (region == null) {
            maps.remove(normalized);
        } else {
            maps.put(normalized, new ArenaMap(normalized, region, spawn));
        }
        if (!maps.containsKey(activeId) && !maps.isEmpty()) activeId = maps.keySet().iterator().next();
    }

    private String normalize(String id) {
        String normalized = normalizeOrNull(id);
        if (normalized == null) return MapIds.DEFAULT_MAP_ID;
        if (!MapIds.isValid(normalized)) throw new IllegalArgumentException("Invalid arena map id: " + id);
        return normalized;
    }

    private static String normalizeOrNull(String id) {
        String normalized = MapIds.normalize(id);
        if (normalized == null || normalized.isEmpty()) return null;
        return MapIds.isValid(normalized) ? normalized : null;
    }

    private ArenaMap readMap(String id, ConfigurationSection node) {
        if (node == null) return null;
        String worldName = node.getString("world", "");
        ConfigurationSection minNode = node.getConfigurationSection("min");
        ConfigurationSection maxNode = node.getConfigurationSection("max");
        if (worldName == null || worldName.isBlank() || minNode == null || maxNode == null) return null;

        UUID worldId = null;
        String rawWorldId = node.getString("world-id", "");
        if (rawWorldId != null && !rawWorldId.isBlank()) {
            try {
                worldId = UUID.fromString(rawWorldId);
            } catch (IllegalArgumentException malformed) {
                // A present-but-malformed identity must fail closed: silently falling back to
                // the world name could adopt a different world's UUID than the map was built for.
                // Only a missing/blank id gets the legacy name-based resolution below.
                logger.severe("Arena map '" + id + "' has a malformed world-id '" + rawWorldId
                        + "'; the map is disabled until arena.yml is repaired.");
                return null;
            }
        }
        World world = null;
        if (worldId != null) {
            world = Bukkit.getWorld(worldId);
            if (world != null) {
                worldName = world.getName();
            } else {
                logger.warning("Arena map '" + id + "' references world id " + worldId
                        + " which is not loaded; keeping the persisted identity instead of "
                        + "repairing it from the world name '" + worldName + "'.");
            }
        } else {
            world = Bukkit.getWorld(worldName);
            if (world != null) worldId = world.getUID();
        }

        ArenaRegion region = new ArenaRegion(worldId, worldName,
                new BlockPosition(minNode.getInt("x"), minNode.getInt("y"), minNode.getInt("z")),
                new BlockPosition(maxNode.getInt("x"), maxNode.getInt("y"), maxNode.getInt("z")));

        Location spawn = null;
        ConfigurationSection spawnNode = node.getConfigurationSection("spawn");
        if (spawnNode != null) {
            String spawnWorldName = spawnNode.getString("world", worldName);
            World spawnWorld = spawnWorldName == null || spawnWorldName.isBlank()
                    ? null : Bukkit.getWorld(spawnWorldName);
            if (spawnWorld != null) {
                spawn = new Location(spawnWorld,
                        spawnNode.getDouble("x"), spawnNode.getDouble("y"), spawnNode.getDouble("z"),
                        (float) spawnNode.getDouble("yaw"), (float) spawnNode.getDouble("pitch"));
            }
        }
        return new ArenaMap(id, region, spawn);
    }

    private static void writeMap(ConfigurationSection node, ArenaMap map) {
        ArenaRegion region = map.region();
        node.set("world", region.worldName());
        node.set("world-id", region.worldId() == null ? "" : region.worldId().toString());
        node.set("min.x", region.min().x());
        node.set("min.y", region.min().y());
        node.set("min.z", region.min().z());
        node.set("max.x", region.max().x());
        node.set("max.y", region.max().y());
        node.set("max.z", region.max().z());

        Location spawn = map.spawn();
        if (spawn == null) {
            node.set("spawn", null);
        } else {
            node.set("spawn.world", spawn.getWorld() == null ? region.worldName() : spawn.getWorld().getName());
            node.set("spawn.x", spawn.getX());
            node.set("spawn.y", spawn.getY());
            node.set("spawn.z", spawn.getZ());
            node.set("spawn.yaw", (double) spawn.getYaw());
            node.set("spawn.pitch", (double) spawn.getPitch());
        }
    }
}
