package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.util.MapIds;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    /** Ids removed on purpose; only these are deleted from the file on save. */
    private final Set<String> removed = new HashSet<>();
    /** The key each map was read under, so a differently-cased key is migrated, not duplicated. */
    private final Map<String, String> rawKeys = new HashMap<>();

    public ArenaMapRegistry(Logger logger) {
        this.logger = logger;
    }

    public void load(ConfigurationSection root) {
        maps.clear();
        removed.clear();
        rawKeys.clear();
        activeId = MapIds.DEFAULT_MAP_ID;
        if (root == null) return;

        ConfigurationSection mapsNode = root.getConfigurationSection("maps");
        if (mapsNode == null) return;

        String active = normalizeOrNull(root.getString("active", MapIds.DEFAULT_MAP_ID));
        if (active != null) activeId = active;

        for (String rawId : mapsNode.getKeys(false)) {
            String id = normalizeOrNull(rawId);
            if (id == null) {
                logger.warning("Skipping unsafe arena map id '" + rawId + "' in arena.yml; "
                        + "the entry is left untouched in the file.");
                continue;
            }
            ArenaMap map = readMap(id, mapsNode.getConfigurationSection(rawId));
            if (map == null) {
                logger.warning("Arena map '" + rawId + "' in arena.yml is incomplete and was not loaded; "
                        + "the entry is left untouched in the file.");
                continue;
            }
            maps.put(id, map);
            rawKeys.put(id, rawId);
        }
        if (!maps.containsKey(activeId) && !maps.isEmpty()) {
            activeId = maps.keySet().iterator().next();
        }
    }

    public void save(ConfigurationSection root) {
        root.set("active", activeId);
        ConfigurationSection mapsNode = root.getConfigurationSection("maps");
        if (mapsNode == null) mapsNode = root.createSection("maps");
        // Entries that failed to load (unsafe id, incomplete) are never touched: a parse problem
        // must not turn into silent data loss on the next save.
        for (String id : removed) {
            mapsNode.set(id, null);
            String raw = rawKeys.remove(id);
            if (raw != null) mapsNode.set(raw, null);
        }
        removed.clear();
        for (ArenaMap map : maps.values()) {
            String raw = rawKeys.get(map.id());
            if (raw != null && !raw.equals(map.id())) {
                mapsNode.set(raw, null);
                rawKeys.put(map.id(), map.id());
            }
            ConfigurationSection node = mapsNode.getConfigurationSection(map.id());
            if (node == null) node = mapsNode.createSection(map.id());
            writeMap(node, map);
        }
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
            removed.add(normalized);
        } else {
            maps.put(normalized, new ArenaMap(normalized, region, spawn));
            removed.remove(normalized);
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
        try {
            if (rawWorldId != null && !rawWorldId.isBlank()) worldId = UUID.fromString(rawWorldId);
        } catch (IllegalArgumentException ignored) {
            // Fail closed (old behaviour the rewrite regressed): a malformed world-id must not
            // silently fall back to resolving by world name and pointing at a recreated world.
            logger.warning("Arena map '" + id + "' has a malformed world-id '" + rawWorldId
                    + "'; the map is not loaded.");
            return null;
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
            World spawnWorld = null;
            String rawSpawnWorldId = spawnNode.getString("world-id", "");
            try {
                if (rawSpawnWorldId != null && !rawSpawnWorldId.isBlank()) {
                    spawnWorld = Bukkit.getWorld(UUID.fromString(rawSpawnWorldId));
                }
            } catch (IllegalArgumentException ignored) {
                // an unreadable id falls back to the world name below
            }
            if (spawnWorld == null) {
                String spawnWorldName = spawnNode.getString("world", worldName);
                spawnWorld = spawnWorldName == null || spawnWorldName.isBlank()
                        ? null : Bukkit.getWorld(spawnWorldName);
            }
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
            node.set("spawn.world-id", spawn.getWorld() == null ? "" : spawn.getWorld().getUID().toString());
            node.set("spawn.x", spawn.getX());
            node.set("spawn.y", spawn.getY());
            node.set("spawn.z", spawn.getZ());
            node.set("spawn.yaw", (double) spawn.getYaw());
            node.set("spawn.pitch", (double) spawn.getPitch());
        }
    }
}
