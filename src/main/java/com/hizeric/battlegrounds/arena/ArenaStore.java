package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.logging.Level;

/**
 * Persists arena maps, the active map and deploy spawns in {@code arena.yml}.
 *
 * <p>Saving is atomic (temp file + move). Map worlds are resolved once on load; a world that exists
 * on disk but is not loaded is loaded here, never from a hot path.</p>
 */
public final class ArenaStore {

    private final JavaPlugin plugin;
    private final File folder;
    private final File file;
    private final ArenaMapRegistry maps;
    private YamlConfiguration root = new YamlConfiguration();

    public ArenaStore(JavaPlugin plugin, File folder) {
        this.plugin = plugin;
        this.folder = folder;
        this.file = new File(folder, "arena.yml");
        this.maps = new ArenaMapRegistry(plugin.getLogger());
    }

    public void load() {
        if (!folder.exists() && !folder.mkdirs()) {
            plugin.getLogger().warning("Could not create arena folder " + folder);
        }
        root = new YamlConfiguration();
        if (file.isFile()) {
            YamlConfiguration loaded = new YamlConfiguration();
            try {
                // load(File) throws on malformed YAML; loadConfiguration(File) would swallow the
                // error and hand back an empty config that the next save() writes over the file.
                loaded.load(file);
                root = loaded;
            } catch (IOException | InvalidConfigurationException | RuntimeException e) {
                quarantineCorruptFile(e);
            }
        }
        maps.load(root);
        for (String id : maps.ids()) {
            ArenaMap map = maps.map(id);
            if (map != null) resolveWorld(map.region());
        }
    }

    /** Moves an unreadable arena.yml aside so it can be repaired by hand and is never overwritten. */
    private void quarantineCorruptFile(Exception cause) {
        File aside = new File(folder, "arena.yml.corrupt-" + System.currentTimeMillis());
        try {
            Files.move(file.toPath(), aside.toPath(), StandardCopyOption.REPLACE_EXISTING);
            plugin.getLogger().log(Level.SEVERE, "battleground/arena.yml could not be read and was moved to "
                    + aside.getName() + "; starting with an empty arena configuration. "
                    + "Fix the file and restore it to recover your maps.", cause);
        } catch (IOException moveFailure) {
            plugin.getLogger().log(Level.SEVERE, "battleground/arena.yml could not be read and could not be "
                    + "moved aside; it will be overwritten on the next save. Copy it now.", cause);
        }
    }

    /** True when {@code name} is a plain world folder name inside the server's world container. */
    private static boolean isSafeWorldFolder(File container, String name) {
        if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.indexOf(':') >= 0) {
            return false;
        }
        try {
            File candidate = new File(container, name).getCanonicalFile();
            return candidate.getPath().startsWith(container.getCanonicalPath() + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    /** Resolves (and if needed loads) the map world once at enable/reload. */
    private void resolveWorld(ArenaRegion region) {
        if (region.world() != null) return;
        String worldName = region.worldName();
        if (worldName == null || worldName.isBlank()) return;
        File container = Bukkit.getWorldContainer();
        if (!isSafeWorldFolder(container, worldName)) {
            plugin.getLogger().warning("Refusing to load arena world '" + worldName
                    + "': it is not a plain folder inside the world container.");
            return;
        }
        File worldFolder = new File(container, worldName);
        // level.dat marks a real world; without it createWorld would generate a brand new one here.
        if (!new File(worldFolder, "level.dat").isFile()) {
            plugin.getLogger().warning("Arena world '" + worldName + "' does not exist on disk"
                    + " (no level.dat); it was not created.");
            return;
        }
        try {
            World loaded = Bukkit.createWorld(new WorldCreator(worldName));
            if (loaded == null) return;
            if (region.worldId() != null && !region.worldId().equals(loaded.getUID())) {
                plugin.getLogger().warning("Arena world '" + worldName + "' has id " + loaded.getUID()
                        + " but the arena is configured for " + region.worldId()
                        + "; the map stays unusable until the configuration is fixed. Identity is not rebased.");
                return;
            }
            plugin.getLogger().info("Loaded arena world '" + worldName + "'.");
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Could not load arena world '" + worldName + "'.", e);
        }
    }

    public boolean save() {
        maps.save(root);
        Path temp = null;
        try {
            Files.createDirectories(folder.toPath());
            temp = Files.createTempFile(folder.toPath(), "arena.yml-", ".tmp");
            root.save(temp.toFile());
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            if (file.isFile()) {
                try {
                    Files.copy(file.toPath(), new File(folder, "arena.yml.bak").toPath(),
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    plugin.getLogger().log(Level.WARNING, "Could not back up arena.yml before saving.", e);
                }
            }
            try {
                Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
            ArenaSnapshotStore.syncDirectory(folder.toPath());
            return true;
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not save battleground/arena.yml!", e);
            return false;
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // nothing left to do
                }
            }
        }
    }

    public ArenaMapRegistry maps() {
        return maps;
    }

    public String activeMapId() {
        return maps.activeId();
    }

    public ArenaMap activeMap() {
        return maps.activeMap();
    }

    public ArenaRegion region() {
        return maps.activeRegion();
    }

    public ArenaRegion region(String mapId) {
        return maps.region(mapId);
    }

    public Location spawn() {
        ArenaMap map = maps.activeMap();
        return map == null ? null : map.spawn();
    }

    public List<String> mapIds() {
        return maps.ids();
    }

    /** Switches the active map and persists it; returns false when the map is unknown or the save fails. */
    public boolean switchTo(String mapId) {
        if (!maps.hasMap(mapId)) return false;
        String previous = maps.activeId();
        maps.setActive(mapId);
        if (save()) return true;
        maps.setActive(previous);
        return false;
    }

    public boolean setRegion(String mapId, World world, BlockPosition min, BlockPosition max) {
        ArenaMap existing = maps.map(mapId);
        if (existing != null && (!existing.region().min().equals(new BlockPosition(
                Math.min(min.x(), max.x()), Math.min(min.y(), max.y()), Math.min(min.z(), max.z())))
                || !existing.region().max().equals(new BlockPosition(
                Math.max(min.x(), max.x()), Math.max(min.y(), max.y()), Math.max(min.z(), max.z()))))) {
            plugin.getLogger().warning("Arena map '" + mapId + "' bounds changed; any existing snapshot "
                    + "no longer matches and the map is not playable until it is captured again.");
        }
        Location spawn = existing == null ? null : existing.spawn();
        if (spawn != null && existing != null) {
            boolean sameWorld = existing.region().worldId() != null
                    ? existing.region().worldId().equals(world.getUID())
                    : world.getName().equals(existing.region().worldName());
            if (!sameWorld) {
                plugin.getLogger().warning("Arena map '" + mapId + "' moved to world '"
                        + world.getName() + "'; clearing the old deploy spawn.");
                spawn = null;
            }
        }
        return persistOrRevert(mapId, new ArenaRegion(world.getUID(), world.getName(), min, max), spawn);
    }

    public boolean setSpawn(String mapId, Location spawn) {
        ArenaMap map = maps.map(mapId);
        if (map == null) {
            plugin.getLogger().warning("Cannot set spawn: no arena map '" + mapId + "'");
            return false;
        }
        return persistOrRevert(mapId, map.region(), spawn);
    }

    /**
     * Applies the change in memory, persists it, and reverts to the previous state when the save
     * fails, so memory and disk never disagree.
     */
    private boolean persistOrRevert(String mapId, ArenaRegion region, Location spawn) {
        ArenaMap previous = maps.map(mapId);
        String activeBefore = maps.activeId();
        maps.put(mapId, region, spawn);
        if (save()) return true;
        if (previous == null) {
            maps.put(mapId, null, null);
        } else {
            maps.put(mapId, previous.region(), previous.spawn());
        }
        maps.setActive(activeBefore);
        plugin.getLogger().warning("Could not persist arena map '" + mapId
                + "'; the previous configuration is still in effect");
        return false;
    }
}
