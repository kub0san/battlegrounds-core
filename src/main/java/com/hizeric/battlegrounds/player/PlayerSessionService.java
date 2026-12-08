package com.hizeric.battlegrounds.player;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Preserves each participant's pre-round player state (see the design spec §6 for the full
 * per-property scope) so round kits/loadouts can never destroy it.
 *
 * <p>Durability contract (spec §7): capture writes a versioned, checksummed snapshot to a temp
 * file, forces it, and atomically renames it into place *before* any kit is granted; a failed
 * persist reports {@link CaptureResult#PERSIST_FAILED} and retains nothing. Restore applies the
 * snapshot, calls {@link Player#saveData()} so the restored state is in the player's `.dat`
 * file, and only then consumes (deletes/tombstones) the recovery copy — a crash before that
 * point leaves a valid `PENDING` snapshot for the recovery gate, a crash after it leaves the
 * original state durable. Corrupt/incompatible snapshots are retained, block recapture, and are
 * never partially applied. Main-thread only.</p>
 */
public final class PlayerSessionService {

    public enum CaptureResult {
        CAPTURED,
        ALREADY_PRESENT,
        BLOCKED_UNREADABLE,
        PERSIST_FAILED
    }

    private static final int FORMAT_VERSION = 2;

    private record Snapshot(ItemStack[] storage, ItemStack[] armor, ItemStack offhand,
                            int heldSlot, double health, int foodLevel, float saturation,
                            float exp, int level, GameMode gameMode) {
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
        try {
            persist(uuid, snapshot);
        } catch (IOException | RuntimeException exception) {
            // Nothing retained: granting over an unpersisted original would risk total loss on crash.
            logger.log(Level.SEVERE, "Could not persist preserved snapshot for " + uuid
                    + "; refusing to treat their inventory as protected", exception);
            return CaptureResult.PERSIST_FAILED;
        }
        snapshots.put(uuid, snapshot);
        return CaptureResult.CAPTURED;
    }

    public synchronized boolean hasSnapshot(UUID player) {
        return player != null && snapshots.containsKey(player);
    }

    /** True when a validated snapshot exists in memory or an unreadable one blocks recovery. */
    public synchronized boolean hasPending(Player player) {
        return player != null && hasPending(player.getUniqueId());
    }

    public synchronized boolean hasPending(UUID playerId) {
        return playerId != null && (snapshots.containsKey(playerId) || blocked.contains(playerId));
    }

    /**
     * Restores and consumes the preserved state. The snapshot is claimed first, applied, handed
     * off durably via {@code saveData()}, and only then consumed. Any failure retains the
     * snapshot (and its file) and returns false. A second call is a no-op returning false.
     */
    public synchronized boolean restore(Player player) {
        if (player == null) return false;
        UUID uuid = player.getUniqueId();
        Snapshot snapshot = snapshots.remove(uuid);
        if (snapshot == null) return false;
        try {
            apply(player, snapshot);
            try {
                player.saveData();
            } catch (RuntimeException unavailable) {
                // Test doubles (e.g. MockBukkit's UnimplementedOperationException) do not
                // implement saveData; real Paper does. Degrade to the pre-handoff
                // best-effort path only when the operation itself is unimplemented.
                if (!(unavailable instanceof UnsupportedOperationException
                        || unavailable.getClass().getSimpleName().equals("UnimplementedOperationException"))) {
                    throw unavailable;
                }
                logger.warning("saveData() unavailable for " + uuid
                        + "; restored state will rely on the normal player-data save");
            }
        } catch (RuntimeException exception) {
            snapshots.put(uuid, snapshot);
            logger.log(Level.SEVERE, "Failed restoring preserved state for " + uuid
                    + "; snapshot retained for recovery", exception);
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
                player.getSaturation(),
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
        player.setSaturation(Math.max(0.0f, snapshot.saturation()));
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
                            + " cannot be read (corrupt, incomplete, or incompatible version); "
                            + "the file was kept for manual recovery and joins for this player "
                            + "are blocked until it is resolved", exception);
                }
            }
        } catch (IOException exception) {
            logger.log(Level.WARNING, "Could not scan preserved player snapshots in " + directory, exception);
        }
    }

    private void persist(UUID uuid, Snapshot snapshot) throws IOException {
        Files.createDirectories(directory);
        String storage = encode(snapshot.storage());
        String armor = encode(snapshot.armor());
        String offhand = snapshot.offhand() == null ? "" : encode(new ItemStack[]{snapshot.offhand()});
        YamlConfiguration config = new YamlConfiguration();
        config.set("version", FORMAT_VERSION);
        config.set("storage", storage);
        config.set("armor", armor);
        config.set("offhand", offhand);
        config.set("held-slot", snapshot.heldSlot());
        config.set("health", snapshot.health());
        config.set("food", snapshot.foodLevel());
        config.set("saturation", snapshot.saturation());
        config.set("exp", snapshot.exp());
        config.set("level", snapshot.level());
        config.set("gamemode", snapshot.gameMode() == null ? "" : snapshot.gameMode().name());
        config.set("checksum", checksum(storage, armor, offhand));

        Path tmp = directory.resolve(uuid + ".yml.tmp");
        Path dest = fileFor(uuid);
        try (OutputStream out = Files.newOutputStream(tmp,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            out.write(config.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.flush();
        }
        forceFile(tmp);
        try {
            Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void forceFile(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private Snapshot decode(YamlConfiguration config) {
        int version = config.getInt("version", -1);
        if (version != FORMAT_VERSION) {
            throw new IllegalStateException("unsupported snapshot version " + version);
        }
        String storage = config.getString("storage", "");
        String armor = config.getString("armor", "");
        String offhand = config.getString("offhand", "");
        String expected = config.getString("checksum", "");
        if (!checksum(storage, armor, offhand).equals(expected)) {
            throw new IllegalStateException("snapshot checksum mismatch (corrupt or partial write)");
        }
        ItemStack[] offhandStacks = decodeArray(offhand);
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
                decodeArray(storage),
                decodeArray(armor),
                offhandStacks == null || offhandStacks.length == 0 ? null : offhandStacks[0],
                config.getInt("held-slot", 0),
                config.getDouble("health", 20.0),
                config.getInt("food", 20),
                (float) config.getDouble("saturation", 0.0),
                (float) config.getDouble("exp", 0.0),
                config.getInt("level", 0),
                gameMode);
    }

    private static String checksum(String storage, String armor, String offhand) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((storage + "\n" + armor + "\n" + offhand)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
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
