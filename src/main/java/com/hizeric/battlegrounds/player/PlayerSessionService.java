package com.hizeric.battlegrounds.player;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Preserves each participant's pre-round player state (inventory, armor, offhand, held slot,
 * health, food, level, exp, game mode) so round kits/loadouts can never destroy it.
 *
 * <p>Snapshots are captured once — an existing snapshot is never overwritten — and written to
 * {@code <uuid>.yml} in the configured directory before the kit is granted. Restore is
 * remove-once: the snapshot is claimed before applying and its file is deleted only after a
 * successful apply. Pending files reload at startup, so a crash/restart mid-round restores on
 * reconnect. A file that cannot be decoded (for example a snapshot from another Minecraft
 * version) is logged SEVERE, retained for manual recovery, and blocks recapture for that player
 * instead of being silently overwritten. Main-thread only.</p>
 */
public final class PlayerSessionService {

    public enum CaptureResult {
        CAPTURED,
        ALREADY_PRESENT,
        BLOCKED_UNREADABLE
    }

    private record Snapshot(ItemStack[] storage, ItemStack[] armor, ItemStack offhand,
                            int heldSlot, double health, int foodLevel, float exp, int level,
                            GameMode gameMode) {
    }

    private final Path directory;
    private final Logger logger;
    private final Map<UUID, Snapshot> snapshots = new HashMap<>();
    private final Set<UUID> blocked = new HashSet<>();

    public PlayerSessionService(Path directory, Logger logger) {
        this.directory = directory;
        this.logger = logger;
        loadPending();
    }

    /** Captures the player's current state unless one is already preserved for them. */
    public synchronized CaptureResult capture(Player player) {
        if (player == null) return CaptureResult.BLOCKED_UNREADABLE;
        UUID uuid = player.getUniqueId();
        if (snapshots.containsKey(uuid)) return CaptureResult.ALREADY_PRESENT;
        if (blocked.contains(uuid)) {
            logger.warning("Not recapturing " + uuid + ": an unreadable preserved snapshot exists; "
                    + "recover it manually (see console) before their original items are overwritten");
            return CaptureResult.BLOCKED_UNREADABLE;
        }
        Snapshot snapshot = captureOf(player);
        snapshots.put(uuid, snapshot);
        persist(uuid, snapshot);
        return CaptureResult.CAPTURED;
    }

    public synchronized boolean hasSnapshot(UUID player) {
        return player != null && snapshots.containsKey(player);
    }

    /** Restores and consumes the preserved state. A second call is a no-op returning false. */
    public synchronized boolean restore(Player player) {
        if (player == null) return false;
        UUID uuid = player.getUniqueId();
        Snapshot snapshot = snapshots.remove(uuid);
        if (snapshot == null) return false;
        try {
            apply(player, snapshot);
        } catch (RuntimeException exception) {
            snapshots.put(uuid, snapshot);
            logger.log(Level.SEVERE, "Failed restoring preserved state for " + uuid
                    + "; snapshot retained", exception);
            return false;
        }
        deleteFile(uuid);
        return true;
    }

    /** Restores every currently online player who has a preserved snapshot (shutdown path). */
    public synchronized void restoreAllOnline() {
        for (UUID uuid : Set.copyOf(snapshots.keySet())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) restore(player);
        }
    }

    public synchronized int pendingCount() {
        return snapshots.size();
    }

    // ------------------------------------------------------------------ capture / apply

    private Snapshot captureOf(Player player) {
        PlayerInventory inventory = player.getInventory();
        return new Snapshot(
                cloneArray(inventory.getStorageContents()),
                cloneArray(inventory.getArmorContents()),
                copy(inventory.getItemInOffHand()),
                inventory.getHeldItemSlot(),
                player.getHealth(),
                player.getFoodLevel(),
                player.getExp(),
                player.getLevel(),
                player.getGameMode());
    }

    private void apply(Player player, Snapshot snapshot) {
        PlayerInventory inventory = player.getInventory();
        try {
            player.setItemOnCursor(null);
        } catch (RuntimeException ignored) {
            // No cursor handling available (e.g. disconnecting); inventory below is authoritative.
        }
        inventory.setStorageContents(cloneArray(snapshot.storage()));
        inventory.setArmorContents(cloneArray(snapshot.armor()));
        inventory.setItemInOffHand(copy(snapshot.offhand()));
        inventory.setHeldItemSlot(Math.max(0, Math.min(8, snapshot.heldSlot())));
        if (!player.isDead()) {
            double maxHealth = 20.0;
            try {
                var attribute = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                if (attribute != null) maxHealth = attribute.getValue();
            } catch (RuntimeException ignored) {
                // fall back to the vanilla default above
            }
            double health = snapshot.health();
            if (!(health > 0)) health = 1.0;
            player.setHealth(Math.min(maxHealth, health));
        }
        player.setFoodLevel(Math.max(0, Math.min(20, snapshot.foodLevel())));
        player.setLevel(Math.max(0, snapshot.level()));
        player.setExp(Math.max(0.0f, Math.min(1.0f, snapshot.exp())));
        if (snapshot.gameMode() != null) player.setGameMode(snapshot.gameMode());
    }

    // ------------------------------------------------------------------ persistence

    private void loadPending() {
        if (directory == null || !Files.isDirectory(directory)) return;
        try (var stream = Files.list(directory)) {
            for (Path file : stream.filter(p -> p.getFileName().toString().endsWith(".yml")).toList()) {
                String name = file.getFileName().toString();
                UUID uuid;
                try {
                    uuid = UUID.fromString(name.substring(0, name.length() - ".yml".length()));
                } catch (RuntimeException ignored) {
                    continue;
                }
                try {
                    YamlConfiguration loaded = YamlConfiguration.loadConfiguration(file.toFile());
                    if (loaded.getBoolean("consumed", false)) {
                        Files.deleteIfExists(file);
                        continue;
                    }
                    snapshots.put(uuid, decode(loaded));
                } catch (RuntimeException exception) {
                    blocked.add(uuid);
                    logger.log(Level.SEVERE, "Preserved player snapshot " + file
                            + " cannot be read (version change?); the file was kept for manual "
                            + "recovery and recapture for this player is blocked", exception);
                }
            }
        } catch (IOException exception) {
            logger.log(Level.WARNING, "Could not scan preserved player snapshots in " + directory, exception);
        }
    }

    private void persist(UUID uuid, Snapshot snapshot) {
        try {
            Files.createDirectories(directory);
            YamlConfiguration config = new YamlConfiguration();
            config.set("storage", encode(snapshot.storage()));
            config.set("armor", encode(snapshot.armor()));
            config.set("offhand", snapshot.offhand() == null ? "" : encode(new ItemStack[]{snapshot.offhand()}));
            config.set("held-slot", snapshot.heldSlot());
            config.set("health", snapshot.health());
            config.set("food", snapshot.foodLevel());
            config.set("exp", snapshot.exp());
            config.set("level", snapshot.level());
            config.set("gamemode", snapshot.gameMode() == null ? "" : snapshot.gameMode().name());
            File file = fileFor(uuid).toFile();
            config.save(file);
        } catch (IOException | RuntimeException exception) {
            // Memory copy still protects the player until restart; make the gap loud.
            logger.log(Level.SEVERE, "Could not persist preserved snapshot for " + uuid
                    + "; only the in-memory copy protects them until restart", exception);
        }
    }

    private Snapshot decode(YamlConfiguration config) {
        ItemStack[] offhand = decodeArray(config.getString("offhand", ""));
        GameMode gameMode = null;
        String modeName = config.getString("gamemode", "");
        if (modeName != null && !modeName.isBlank()) {
            try {
                gameMode = GameMode.valueOf(modeName);
            } catch (IllegalArgumentException ignored) {
                gameMode = null;
            }
        }
        return new Snapshot(
                decodeArray(config.getString("storage", "")),
                decodeArray(config.getString("armor", "")),
                offhand == null || offhand.length == 0 ? null : offhand[0],
                config.getInt("held-slot", 0),
                config.getDouble("health", 20.0),
                config.getInt("food", 20),
                (float) config.getDouble("exp", 0.0),
                config.getInt("level", 0),
                gameMode);
    }

    private String encode(ItemStack[] stacks) {
        StringBuilder result = new StringBuilder();
        for (ItemStack stack : stacks) {
            if (result.length() > 0) result.append(',');
            boolean empty = stack == null || stack.getType().isAir();
            result.append(empty ? "-" : Base64.getEncoder().encodeToString(stack.serializeAsBytes()));
        }
        return result.toString();
    }

    private ItemStack[] decodeArray(String encoded) {
        if (encoded == null || encoded.isBlank()) return new ItemStack[0];
        String[] parts = encoded.split(",", -1);
        ItemStack[] stacks = new ItemStack[parts.length];
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].equals("-")) {
                stacks[i] = ItemStack.deserializeBytes(Base64.getDecoder().decode(parts[i]));
            }
        }
        return stacks;
    }

    private Path fileFor(UUID uuid) {
        return directory.resolve(uuid + ".yml");
    }

    private void deleteFile(UUID uuid) {
        try {
            if (Files.deleteIfExists(fileFor(uuid))) return;
            // Not deleted (or never written): replace with a consumed tombstone so a later
            // startup can never resurrect this already-restored snapshot.
            YamlConfiguration tombstone = new YamlConfiguration();
            tombstone.set("consumed", true);
            tombstone.save(fileFor(uuid).toFile());
        } catch (IOException exception) {
            logger.log(Level.SEVERE, "Restored " + uuid + " but could not delete or tombstone its "
                    + "snapshot file in " + directory + "; delete " + fileFor(uuid).toFile()
                    + " manually so it cannot be applied twice", exception);
        }
    }

    private static ItemStack copy(ItemStack stack) {
        return stack == null || stack.getType().isAir() ? null : stack.clone();
    }

    private static ItemStack[] cloneArray(ItemStack[] source) {
        if (source == null) return new ItemStack[0];
        ItemStack[] result = new ItemStack[source.length];
        for (int i = 0; i < source.length; i++) result[i] = copy(source[i]);
        return result;
    }
}
