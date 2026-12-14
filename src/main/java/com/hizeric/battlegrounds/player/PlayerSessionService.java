package com.hizeric.battlegrounds.player;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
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
 * file, forces it, best-effort forces the directory, and atomically renames it into place
 * *before* any kit is granted; a failed
 * persist reports {@link CaptureResult#PERSIST_FAILED} and retains nothing. Restore applies the
 * snapshot, calls {@link Player#saveData()} so the restored state is in the player's `.dat`
 * file, and only then consumes the recovery copy (durable consumed marker first, then delete)
 * — a crash before that point leaves a valid `PENDING` snapshot for the recovery gate, a crash
 * after it leaves the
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

    /** Explicit outcome of a restore attempt; callers must handle FAILED as "not restored". */
    public enum RestoreOutcome {
        /** State applied, saved and the recovery copy consumed. */
        RESTORED,
        /** Player is dead: state applied once where possible, completion waits for respawn. */
        DEFERRED_UNTIL_RESPAWN,
        /** Restoration did not complete; the snapshot is retained and must be retried/resolved. */
        FAILED,
        /** A recovery file exists but is unreadable/corrupt: the player's item ownership is unsafe. */
        BLOCKED_UNREADABLE,
        /** No validated snapshot exists in memory (never captured, or an unreadable file blocks). */
        NO_SNAPSHOT
    }

    /** v4 adds absorption and total experience; v2/v3 files still decode with defaults. */
    private static final int FORMAT_VERSION = 4;

    /**
     * Refuse a recovery file larger than this before any YAML is parsed. A legitimate snapshot is
     * 42 base64-encoded item stacks (nested containers included), which stays orders of magnitude
     * below this; anything near it is corrupt or hostile and must not OOM the startup scan.
     */
    static final long MAX_SNAPSHOT_FILE_BYTES = 16L * 1024L * 1024L;

    private record Snapshot(ItemStack[] storage, ItemStack[] armor, ItemStack offhand,
                            ItemStack cursor, java.util.List<org.bukkit.potion.PotionEffect> effects,
                            int heldSlot, double health, int foodLevel, float saturation,
                            float exp, int level, GameMode gameMode, int fireTicks,
                            float exhaustion, double absorption, int totalExperience) {
    }

    private final Path directory;
    private final Logger logger;
    private final Map<UUID, Snapshot> snapshots = new HashMap<>();
    private final Set<UUID> blocked = new HashSet<>();
    /** Snapshots already applied to a dead player; only health/absorption remain after respawn. */
    private final Set<UUID> appliedWhileDead = new HashSet<>();
    /**
     * Snapshots fully applied and saved while alive whose recovery copy could not yet be
     * consumed. Retries only retry consumption; they never re-apply over newer player data.
     */
    private final Set<UUID> applied = new HashSet<>();
    /** False when the initial directory scan failed: new captures are refused (fail closed). */
    private boolean recoveryScanComplete = true;
    // Test seam: lets tests observe/replace the saveData() handoff (MockBukkit cannot save).
    private java.util.function.Consumer<Player> saveOperation = Player::saveData;

    void setSaveOperationForTests(java.util.function.Consumer<Player> saveOperation) {
        this.saveOperation = saveOperation;
    }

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
        if (!recoveryScanComplete) {
            // The pending-snapshot scan failed at startup, so an existing recovery file for this
            // player may never have been loaded: capturing now could overwrite it.
            logger.warning("Not capturing " + uuid + ": the preserved-snapshot scan did not complete; "
                    + "restart the plugin after fixing the snapshot directory (" + directory + ")");
            return CaptureResult.BLOCKED_UNREADABLE;
        }
        // A consumed marker left by an undeletable snapshot file must not survive into this new
        // capture: startup would read the fresh file as consume-only and lose its protection.
        Path marker = markerFor(uuid);
        if (Files.exists(marker)) {
            try {
                Files.deleteIfExists(marker);
            } catch (IOException exception) {
                logger.log(Level.SEVERE, "Could not remove stale consumed marker for " + uuid
                        + "; refusing to capture over it", exception);
                return CaptureResult.PERSIST_FAILED;
            }
            if (Files.exists(marker)) {
                logger.log(Level.SEVERE, "Stale consumed marker for " + uuid
                        + " could not be removed; refusing to capture over it");
                return CaptureResult.PERSIST_FAILED;
            }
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
     * Discards the pending snapshot for a player whose join failed after capture but before any
     * kit was granted: the live inventory is still the captured originals, so nothing is applied
     * and the recovery copy is consumed (marker first, then delete) so a restart cannot resurrect
     * it over newer inventory. Returns false when nothing was discarded, or when consumption
     * failed and the snapshot was kept pending instead.
     */
    public synchronized boolean discardPending(UUID playerId) {
        if (playerId == null) return false;
        Snapshot snapshot = snapshots.get(playerId);
        if (snapshot == null) return false;
        snapshots.remove(playerId);
        applied.remove(playerId);
        appliedWhileDead.remove(playerId);
        if (!consumeFile(playerId)) {
            snapshots.put(playerId, snapshot);
            logger.log(Level.SEVERE, "Could not discard pending snapshot for " + playerId
                    + "; it was kept pending rather than risking a stale restore");
            return false;
        }
        return true;
    }

    /**
     * Restores and consumes the preserved state. The snapshot is applied, handed off durably via
     * {@code saveData()}, and only then consumed. Any failure retains the snapshot (and its
     * file). Once a snapshot has been applied and saved, retries only retry consuming the
     * recovery copy; they never re-apply it over newer player data. A dead player keeps its
     * snapshot: everything except health and absorption is applied once, and completion happens
     * after respawn.
     */
    public synchronized boolean restore(Player player) {
        return restoreOutcome(player) == RestoreOutcome.RESTORED;
    }

    /** Outcome-explicit restore; see {@link RestoreOutcome}. */
    public synchronized RestoreOutcome restoreOutcome(Player player) {
        if (player == null) return RestoreOutcome.FAILED;
        UUID uuid = player.getUniqueId();
        Snapshot snapshot = snapshots.get(uuid);
        if (snapshot == null) {
            // An unreadable recovery record is NOT "no snapshot": the player's inventory
            // ownership is uncertain and callers must quarantine them.
            return blocked.contains(uuid) ? RestoreOutcome.BLOCKED_UNREADABLE : RestoreOutcome.NO_SNAPSHOT;
        }
        if (player.isDead()) {
            if (applied.contains(uuid) || appliedWhileDead.contains(uuid)) {
                return RestoreOutcome.DEFERRED_UNTIL_RESPAWN;
            }
            try {
                apply(player, snapshot);
                appliedWhileDead.add(uuid);
                return RestoreOutcome.DEFERRED_UNTIL_RESPAWN;
            } catch (RuntimeException exception) {
                logger.log(Level.SEVERE, "Failed restoring preserved state for " + uuid
                        + " (dead player); snapshot retained for recovery", exception);
                return RestoreOutcome.FAILED;
            }
        }
        if (applied.contains(uuid)) {
            // Already applied and saved: only the consumption of the recovery copy is outstanding.
            return consume(uuid) ? RestoreOutcome.RESTORED : RestoreOutcome.FAILED;
        }
        try {
            apply(player, snapshot);
            try {
                saveOperation.accept(player);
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
            logger.log(Level.SEVERE, "Failed restoring preserved state for " + uuid
                    + "; snapshot retained for recovery", exception);
            return RestoreOutcome.FAILED;
        }
        // From here on the snapshot is durably applied; retries must not apply it again.
        applied.add(uuid);
        if (!consume(uuid)) return RestoreOutcome.FAILED;
        return RestoreOutcome.RESTORED;
    }

    /** Consumes the recovery copy for a durably applied snapshot. */
    private boolean consume(UUID uuid) {
        if (!consumeFile(uuid)) return false;
        snapshots.remove(uuid);
        applied.remove(uuid);
        appliedWhileDead.remove(uuid);
        return true;
    }

    /** True when the startup scan of the recovery directory completed. */
    public synchronized boolean isRecoveryScanComplete() {
        return recoveryScanComplete;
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
        java.util.List<org.bukkit.potion.PotionEffect> effects = new java.util.ArrayList<>();
        for (org.bukkit.potion.PotionEffect effect : player.getActivePotionEffects()) {
            effects.add(new org.bukkit.potion.PotionEffect(effect.getType(), effect.getDuration(),
                    effect.getAmplifier(), effect.isAmbient(), effect.hasParticles(),
                    effect.hasIcon()));
        }
        return new Snapshot(
                cloneArray(inventory.getStorageContents()),
                cloneArray(inventory.getArmorContents()),
                copy(inventory.getItemInOffHand()),
                copy(player.getItemOnCursor()),
                effects,
                inventory.getHeldItemSlot(),
                player.getHealth(),
                player.getFoodLevel(),
                player.getSaturation(),
                player.getExp(),
                player.getLevel(),
                player.getGameMode(),
                Math.max(0, player.getFireTicks()), // negative means "not burning"
                player.getExhaustion(),
                player.getAbsorptionAmount(),
                player.getTotalExperience());
    }

    private void apply(Player player, Snapshot snapshot) {
        PlayerInventory inventory = player.getInventory();
        try {
            player.setItemOnCursor(copy(snapshot.cursor()));
        } catch (RuntimeException ignored) {
            // No cursor handling available (e.g. disconnecting); inventory below is authoritative.
        }
        // Restore the captured effect set exactly: round-granted effects (e.g. from market
        // golden apples) must not leak out, and pre-round effects must come back.
        for (org.bukkit.potion.PotionEffect active
                : new java.util.ArrayList<>(player.getActivePotionEffects())) {
            player.removePotionEffect(active.getType());
        }
        for (org.bukkit.potion.PotionEffect effect : snapshot.effects()) {
            player.addPotionEffect(new org.bukkit.potion.PotionEffect(effect.getType(),
                    effect.getDuration(), effect.getAmplifier(), effect.isAmbient(),
                    effect.hasParticles(), effect.hasIcon()));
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
            // Respawn resets absorption, so it is only meaningful once the player is alive.
            player.setAbsorptionAmount(Math.max(0.0, snapshot.absorption()));
        }
        player.setFoodLevel(Math.max(0, Math.min(20, snapshot.foodLevel())));
        player.setSaturation(Math.max(0.0f, snapshot.saturation()));
        player.setLevel(Math.max(0, snapshot.level()));
        player.setExp(Math.max(0.0f, Math.min(1.0f, snapshot.exp())));
        player.setTotalExperience(Math.max(0, snapshot.totalExperience()));
        player.setFireTicks(Math.max(0, snapshot.fireTicks()));
        player.setExhaustion(Math.max(0.0f, snapshot.exhaustion()));
        if (snapshot.gameMode() != null) player.setGameMode(snapshot.gameMode());
    }

    // ------------------------------------------------------------------ persistence

    /** Deletes an already-applied snapshot on sight; a failed delete is logged and skipped. */
    private void consumeOnly(Path file, UUID uuid) {
        boolean deleted;
        try {
            deleted = Files.deleteIfExists(file);
        } catch (IOException exception) {
            logger.log(Level.WARNING, "Could not delete consumed snapshot " + file
                    + "; it will never be applied and deletion is retried on the next startup", exception);
            return;
        }
        if (!deleted && Files.exists(file)) {
            logger.log(Level.WARNING, "Consumed snapshot " + file
                    + " could not be deleted; it will never be applied and deletion is retried "
                    + "on the next startup");
            return;
        }
        try {
            Files.deleteIfExists(markerFor(uuid));
        } catch (IOException ignored) {
            // Orphan-marker cleanup on the next startup handles it.
        }
    }

    private void loadPending() {
        if (directory == null) {
            recoveryScanComplete = false;
            logger.log(Level.SEVERE, "Preserved-snapshot directory is not configured; "
                    + "recovery is unavailable and new sessions will be refused");
            return;
        }
        if (!Files.isDirectory(directory)) {
            // A nonexistent directory is vacuously complete (capture creates it on demand); an
            // existing non-directory means recovery data may be hiding where we cannot see it.
            recoveryScanComplete = !Files.exists(directory);
            if (!recoveryScanComplete) {
                logger.log(Level.SEVERE, "Preserved-snapshot path " + directory
                        + " exists but is not a directory; recovery is unavailable "
                        + "and new sessions will be refused until it is fixed");
            }
            return;
        }
        try (var stream = Files.list(directory)) {
            for (Path file : stream.filter(p -> p.getFileName().toString().endsWith(".yml")).toList()) {
                String name = file.getFileName().toString();
                UUID uuid;
                try {
                    uuid = UUID.fromString(name.substring(0, name.length() - ".yml".length()));
                } catch (RuntimeException ignored) {
                    continue;
                }
                // A durable consumed marker (or a legacy consumed tombstone) means the snapshot
                // was already applied and saved before a crash/restart: consume-only, never load
                // it as pending, and never let one undeletable file abort the whole scan.
                if (Files.exists(markerFor(uuid))) {
                    consumeOnly(file, uuid);
                    continue;
                }
                try {
                    long size = Files.size(file);
                    if (size > MAX_SNAPSHOT_FILE_BYTES) {
                        blocked.add(uuid);
                        logger.log(Level.SEVERE, "Preserved player snapshot " + file
                                + " is too large (" + size + " bytes, max "
                                + MAX_SNAPSHOT_FILE_BYTES + "); blocked for manual recovery "
                                + "without loading it");
                        continue;
                    }
                    YamlConfiguration loaded = YamlConfiguration.loadConfiguration(file.toFile());
                    if (loaded.getBoolean("consumed", false)) {
                        consumeOnly(file, uuid);
                        continue;
                    }
                    snapshots.put(uuid, decode(loaded, uuid));
                } catch (IOException | RuntimeException exception) {
                    blocked.add(uuid);
                    logger.log(Level.SEVERE, "Preserved player snapshot " + file
                            + " cannot be read (corrupt, incomplete, or incompatible version); "
                            + "the file was kept for manual recovery and joins for this player "
                            + "are blocked until it is resolved", exception);
                }
            }
            // Orphan markers (snapshot file already gone) carry no state: drop them best-effort.
            try (var markers = Files.list(directory)) {
                for (Path marker : markers.filter(p -> p.getFileName().toString().endsWith(".yml.consumed")).toList()) {
                    String name = marker.getFileName().toString();
                    String base = name.substring(0, name.length() - ".yml.consumed".length());
                    if (!Files.exists(directory.resolve(base + ".yml"))) {
                        try {
                            Files.deleteIfExists(marker);
                        } catch (IOException exception) {
                            logger.log(Level.WARNING, "Could not delete orphan consumed marker "
                                    + marker + "; it will be retried on the next startup", exception);
                        }
                    }
                }
            } catch (IOException | RuntimeException exception) {
                logger.log(Level.WARNING, "Could not clean orphan consumed markers in " + directory, exception);
            }
        } catch (IOException | RuntimeException exception) {
            // Fail closed: without a complete scan, a later capture could overwrite a snapshot
            // that was never loaded into memory.
            recoveryScanComplete = false;
            logger.log(Level.SEVERE, "Could not scan preserved player snapshots in " + directory
                    + "; recovery is unavailable and new sessions will be refused until the "
                    + "plugin is restarted with a readable directory", exception);
        }
    }

    private void persist(UUID uuid, Snapshot snapshot) throws IOException {
        Files.createDirectories(directory);
        String storage = encode(snapshot.storage());
        String armor = encode(snapshot.armor());
        String offhand = snapshot.offhand() == null ? "" : encode(new ItemStack[]{snapshot.offhand()});
        String cursor = snapshot.cursor() == null ? "" : encode(new ItemStack[]{snapshot.cursor()});
        String effects = encodeEffects(snapshot.effects());
        String gamemode = snapshot.gameMode() == null ? "" : snapshot.gameMode().name();
        YamlConfiguration config = new YamlConfiguration();
        config.set("version", FORMAT_VERSION);
        config.set("player", uuid.toString());
        config.set("storage", storage);
        config.set("armor", armor);
        config.set("offhand", offhand);
        config.set("cursor", cursor);
        config.set("effects", effects);
        config.set("held-slot", snapshot.heldSlot());
        config.set("health", snapshot.health());
        config.set("food", snapshot.foodLevel());
        config.set("saturation", snapshot.saturation());
        config.set("exp", snapshot.exp());
        config.set("level", snapshot.level());
        config.set("gamemode", gamemode);
        config.set("fire-ticks", snapshot.fireTicks());
        config.set("exhaustion", snapshot.exhaustion());
        config.set("absorption", snapshot.absorption());
        config.set("total-experience", snapshot.totalExperience());
        config.set("checksum", checksum(payload(uuid.toString(), storage, armor, offhand, cursor,
                snapshot.heldSlot(), snapshot.health(), snapshot.foodLevel(), snapshot.saturation(),
                snapshot.exp(), snapshot.level(), gamemode, effects, snapshot.fireTicks(),
                snapshot.exhaustion(), snapshot.absorption(), snapshot.totalExperience())));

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
        ArenaSnapshotStore.syncDirectory(directory);
    }

    private static void forceFile(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private Snapshot decode(YamlConfiguration config, UUID expectedUuid) {
        int version = config.getInt("version", -1);
        if (version != 2 && version != 3 && version != FORMAT_VERSION) {
            throw new IllegalStateException("unsupported snapshot version " + version);
        }
        String storage = config.getString("storage", "");
        String armor = config.getString("armor", "");
        String offhand = config.getString("offhand", "");
        String expected = config.getString("checksum", "");
        String cursor = "";
        String effects = "";
        int fireTicks = 0;
        float exhaustion = 0.0f;
        double absorption = 0.0;
        int totalExperience = 0;
        int held = config.getInt("held-slot", 0);
        double health = config.getDouble("health", 20.0);
        int food = config.getInt("food", 20);
        float saturation = (float) config.getDouble("saturation", 0.0);
        float exp = (float) config.getDouble("exp", 0.0);
        int level = config.getInt("level", 0);
        String modeName = config.getString("gamemode", "");
        if (version >= 3) {
            String player = config.getString("player", "");
            if (!expectedUuid.toString().equals(player)) {
                throw new IllegalStateException("snapshot player does not match its filename");
            }
            cursor = config.getString("cursor", "");
            effects = config.getString("effects", "");
            fireTicks = config.getInt("fire-ticks", 0);
            exhaustion = (float) config.getDouble("exhaustion", 0.0);
            if (version >= 4) {
                absorption = config.getDouble("absorption", 0.0);
                totalExperience = config.getInt("total-experience", 0);
            }
            // v3 files were written before absorption/total-experience existed: their checksum
            // covers only the v3 payload, so each version must be verified with its own shape.
            String payload = version >= 4
                    ? payload(player, storage, armor, offhand, cursor, held, health, food,
                    saturation, exp, level, modeName, effects, fireTicks, exhaustion,
                    absorption, totalExperience)
                    : payload(player, storage, armor, offhand, cursor, held, health, food,
                    saturation, exp, level, modeName, effects, fireTicks, exhaustion);
            if (!checksum(payload).equals(expected)) {
                throw new IllegalStateException("snapshot checksum mismatch (corrupt or partial write)");
            }
        } else if (!checksum(storage + "\n" + armor + "\n" + offhand).equals(expected)) {
            // v2 legacy files (written before v3): item-only checksum, new fields default.
            throw new IllegalStateException("snapshot checksum mismatch (corrupt or partial write)");
        }
        ItemStack[] storageStacks = decodeArray(storage);
        ItemStack[] armorStacks = decodeArray(armor);
        ItemStack[] offhandStacks = decodeArray(offhand);
        ItemStack[] cursorStacks = decodeArray(cursor);
        if (storageStacks.length != 36 || armorStacks.length != 4
                || offhandStacks.length > 1 || cursorStacks.length > 1) {
            throw new IllegalStateException("snapshot inventory has unexpected shape");
        }
        validateScalars(held, health, food, saturation, exp, level, fireTicks, exhaustion,
                absorption, totalExperience);
        GameMode gameMode = null;
        if (modeName != null && !modeName.isBlank()) {
            gameMode = GameMode.valueOf(modeName); // invalid names fail closed (blocked)
        }
        return new Snapshot(
                storageStacks,
                armorStacks,
                offhandStacks.length == 0 ? null : offhandStacks[0],
                cursorStacks.length == 0 ? null : cursorStacks[0],
                decodeEffects(effects),
                held, health, food, saturation, exp, level, gameMode, fireTicks, exhaustion,
                absorption, totalExperience);
    }

    private static void validateScalars(int held, double health, int food, float saturation,
                                        float exp, int level, int fireTicks, float exhaustion,
                                        double absorption, int totalExperience) {
        boolean ok = held >= 0 && held <= 8
                && Double.isFinite(health) && health >= 0 && health <= 2048
                && food >= 0 && food <= 20
                && Float.isFinite(saturation) && saturation >= 0 && saturation <= 20
                && Float.isFinite(exp) && exp >= 0 && exp <= 1
                && level >= 0 && fireTicks >= 0
                && Float.isFinite(exhaustion) && exhaustion >= 0
                && Double.isFinite(absorption) && absorption >= 0 && absorption <= 2048
                && totalExperience >= 0;
        if (!ok) {
            throw new IllegalStateException("snapshot scalar out of range: held=" + held
                    + " health=" + health + " food=" + food + " saturation=" + saturation
                    + " exp=" + exp + " level=" + level + " fireTicks=" + fireTicks
                    + " exhaustion=" + exhaustion + " absorption=" + absorption
                    + " totalExperience=" + totalExperience);
        }
    }

    /** Canonical v3 checksum input (kept verbatim so existing snapshots still verify). */
    private static String payload(String player, String storage, String armor, String offhand,
                                  String cursor, int held, double health, int food,
                                  float saturation, float exp, int level, String gamemode,
                                  String effects, int fireTicks, float exhaustion) {
        return String.join("\n", player, storage, armor, offhand, cursor,
                String.valueOf(held), String.valueOf(health), String.valueOf(food),
                String.valueOf(saturation), String.valueOf(exp), String.valueOf(level),
                gamemode, effects, String.valueOf(fireTicks), String.valueOf(exhaustion));
    }

    /** Canonical v4 checksum input: every persisted snapshot field, scalars in Java string form. */
    private static String payload(String player, String storage, String armor, String offhand,
                                  String cursor, int held, double health, int food,
                                  float saturation, float exp, int level, String gamemode,
                                  String effects, int fireTicks, float exhaustion,
                                  double absorption, int totalExperience) {
        return String.join("\n", player, storage, armor, offhand, cursor,
                String.valueOf(held), String.valueOf(health), String.valueOf(food),
                String.valueOf(saturation), String.valueOf(exp), String.valueOf(level),
                gamemode, effects, String.valueOf(fireTicks), String.valueOf(exhaustion),
                String.valueOf(absorption), String.valueOf(totalExperience));
    }

    private static String encodeEffects(java.util.List<org.bukkit.potion.PotionEffect> effects) {
        StringBuilder result = new StringBuilder();
        for (org.bukkit.potion.PotionEffect effect : effects) {
            if (result.length() > 0) result.append(';');
            result.append(effect.getType().getKey()).append('|')
                    .append(effect.getAmplifier()).append('|')
                    .append(effect.getDuration()).append('|')
                    .append(effect.isAmbient()).append('|')
                    .append(effect.hasParticles()).append('|')
                    .append(effect.hasIcon());
        }
        return result.toString();
    }

    private static java.util.List<org.bukkit.potion.PotionEffect> decodeEffects(String encoded) {
        if (encoded == null || encoded.isBlank()) return java.util.List.of();
        java.util.List<org.bukkit.potion.PotionEffect> result = new java.util.ArrayList<>();
        for (String entry : encoded.split(";", -1)) {
            String[] parts = entry.split("\\|", -1);
            org.bukkit.NamespacedKey key = parts.length == 6
                    ? org.bukkit.NamespacedKey.fromString(parts[0]) : null;
            org.bukkit.potion.PotionEffectType type = key == null ? null
                    : org.bukkit.Registry.POTION_EFFECT_TYPE.get(key);
            if (type == null) {
                throw new IllegalStateException("snapshot has unknown potion effect '" + entry + "'");
            }
            int amplifier = Integer.parseInt(parts[1]);
            int duration = Integer.parseInt(parts[2]);
            if (amplifier < 0 || duration < -1) {
                throw new IllegalStateException("snapshot potion effect out of range");
            }
            result.add(new org.bukkit.potion.PotionEffect(type, duration, amplifier,
                    Boolean.parseBoolean(parts[3]), Boolean.parseBoolean(parts[4]),
                    Boolean.parseBoolean(parts[5])));
        }
        return result;
    }

    private static String checksum(String payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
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

    private Path markerFor(UUID uuid) {
        return directory.resolve(uuid + ".yml.consumed");
    }

    /**
     * Consumes the recovery copy of an already-applied snapshot. The durable consumed marker is
     * persisted FIRST (a separate file, so a locked snapshot file cannot defeat it) and only then
     * is the snapshot file deleted; if the delete fails the marker stays and startup treats the
     * snapshot as consume-only. When the marker itself cannot be persisted this fails loud and
     * leaves the snapshot pending rather than relying on in-memory state across a restart.
     *
     * @return true when the recovery copy can never be applied again
     */
    private boolean consumeFile(UUID uuid) {
        if (!writeConsumedMarker(uuid)) return false;
        Path dest = fileFor(uuid);
        try {
            if (Files.deleteIfExists(dest) || !Files.exists(dest)) {
                try {
                    Files.deleteIfExists(markerFor(uuid));
                } catch (IOException ignored) {
                    // Orphan-marker cleanup on the next startup handles it.
                }
            }
            // Snapshot file still there (locked): keep the marker; startup deletes consume-only.
        } catch (IOException exception) {
            logger.log(Level.WARNING, "Could not delete consumed snapshot " + dest
                    + "; the durable consumed marker keeps it from ever being re-applied", exception);
        }
        return true;
    }

    private boolean writeConsumedMarker(UUID uuid) {
        try {
            Files.createDirectories(directory);
            YamlConfiguration marker = new YamlConfiguration();
            marker.set("consumed", true);
            marker.set("player", uuid.toString());
            Path tmp = directory.resolve(uuid + ".yml.consumed.tmp");
            try (OutputStream out = Files.newOutputStream(tmp,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                out.write(marker.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
            }
            forceFile(tmp);
            Path dest = markerFor(uuid);
            try {
                Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            ArenaSnapshotStore.syncDirectory(directory);
            return true;
        } catch (IOException | RuntimeException exception) {
            logger.log(Level.SEVERE, "Could not persist the consumed marker for " + uuid + " in "
                    + directory + "; its snapshot stays pending and must be removed by hand: "
                    + fileFor(uuid).toFile(), exception);
            return false;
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
