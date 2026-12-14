package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.ArenaIntegrity;
import com.hizeric.battlegrounds.arena.ArenaProtection;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.restore.blockentity.BlockEntityRegistry;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.BlockEntityRecord;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.arena.ArenaMapIds;

import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;

import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Disk owner for per-map snapshots: {@code battleground/arena/<mapId>/snapshot.bin}.
 * Only an explicit admin capture writes a file; a missing snapshot returns null so a dirty world
 * can never silently become the baseline.
 *
 * <ul>
 *   <li><b>Cached decode.</b> Status checks, protection and the restore engine all call
 *       {@link #load}; the decoded snapshot is kept behind a soft reference keyed by the file's
 *       size and modification time, so the file is decoded once, not once per consumer.
 *       {@link #preload} warms that cache off the main thread before a restore needs it.</li>
 *   <li><b>Backups.</b> A capture never destroys the previous baseline: the last
 *       {@value #BACKUPS} snapshots are rotated to {@code snapshot.bin.bak1..N}.</li>
 *   <li><b>Block entities.</b> Container contents, loot tables and signs are captured next to the
 *       blocks through {@link BlockEntityRegistry}.</li>
 * </ul>
 */
public final class ArenaSnapshotStore {

    /** Refuse a snapshot larger than this before any byte is read into memory. */
    public static final long MAX_SNAPSHOT_BYTES = 64L * 1024L * 1024L;
    /** Reject a capture selection larger than this before loading any chunk. */
    public static final long MAX_CAPTURE_VOLUME = 16_000_000L;
    public static final int BACKUPS = 3;

    private static final String FILE_NAME = "snapshot.bin";

    private record Cached(long size, long modified, SoftReference<ArenaSnapshot> snapshot) {
    }

    private final Path arenaRoot;
    private final Logger logger;
    private final BlockEntityRegistry blockEntities;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private ArenaIntegrity integrity;
    private ArenaProtection protection;

    public ArenaSnapshotStore(Path arenaRoot, Logger logger) {
        this(arenaRoot, logger, BlockEntityRegistry.withDefaults());
    }

    public ArenaSnapshotStore(Path arenaRoot, Logger logger, BlockEntityRegistry blockEntities) {
        this.arenaRoot = Objects.requireNonNull(arenaRoot, "arenaRoot");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.blockEntities = Objects.requireNonNull(blockEntities, "blockEntities");
        discardOrphanStagedFiles();
    }

    public void setIntegrity(ArenaIntegrity integrity) {
        this.integrity = integrity;
    }

    /** When set, captures freeze the region via protection so the world cannot change mid-scan. */
    public void setProtection(ArenaProtection protection) {
        this.protection = protection;
    }

    /**
     * Staged candidates live only in memory plus this file, and pending state does not survive a
     * restart, so any {@code snapshot.bin.staged} found at startup is an orphan: delete it rather
     * than let it linger or be promoted by accident.
     */
    private void discardOrphanStagedFiles() {
        if (!Files.isDirectory(arenaRoot)) return;
        try (var stream = Files.walk(arenaRoot, 2)) {
            for (Path staged : stream
                    .filter(p -> Files.isRegularFile(p)
                            && p.getFileName().toString().startsWith(FILE_NAME + ".staged"))
                    .toList()) {
                try {
                    if (Files.deleteIfExists(staged)) {
                        logger.info("Discarded orphan staged arena snapshot " + staged
                                + "; staged captures do not survive a restart.");
                    }
                } catch (IOException e) {
                    logger.log(Level.WARNING, "Could not discard orphan staged arena snapshot "
                            + staged + "; it will never be promoted automatically.", e);
                }
            }
        } catch (IOException | RuntimeException e) {
            logger.log(Level.WARNING, "Could not scan for orphan staged arena snapshots under "
                    + arenaRoot, e);
        }
    }

    public Path snapshotPath(String mapId) {
        String normalized = ArenaMapIds.normalize(mapId);
        if (!ArenaMapIds.isValid(normalized)) {
            throw new IllegalArgumentException("unsafe arena map id: " + mapId);
        }
        return arenaRoot.resolve(normalized).resolve(FILE_NAME);
    }

    public boolean exists(String mapId) {
        return Files.isRegularFile(snapshotPath(mapId));
    }

    /** The decoded snapshot, or null when none was captured. Main thread only. */
    public ArenaSnapshot load(String mapId) throws IOException {
        Path file = snapshotPath(mapId);
        if (!Files.isRegularFile(file)) {
            cache.remove(mapId);
            logger.fine("No arena snapshot for map '" + mapId + "' at " + file);
            return null;
        }
        long size = Files.size(file);
        long modified = Files.getLastModifiedTime(file).toMillis();
        Cached cached = cache.get(mapId);
        if (cached != null && cached.size() == size && cached.modified() == modified) {
            ArenaSnapshot hit = cached.snapshot().get();
            if (hit != null) return hit;
        }
        try {
            ArenaSnapshot decoded = decodeFile(file);
            cache.put(mapId, new Cached(size, modified, new SoftReference<>(decoded)));
            return decoded;
        } catch (IOException | RuntimeException primaryFailure) {
            // A corrupt primary must not lock the arena while a valid rotated backup exists.
            for (int i = 1; i <= BACKUPS; i++) {
                Path backup = file.resolveSibling(FILE_NAME + ".bak" + i);
                if (!Files.isRegularFile(backup)) continue;
                try {
                    ArenaSnapshot recovered = decodeFile(backup);
                    logger.warning("Arena snapshot for map '" + mapId + "' at " + file
                            + " is unreadable (" + primaryFailure.getMessage()
                            + "); recovered from backup " + backup + ".");
                    // Cache under the primary's metadata: while the primary is unchanged the
                    // recovery result is stable, so status checks do not re-decode every time.
                    cache.put(mapId, new Cached(size, modified, new SoftReference<>(recovered)));
                    return recovered;
                } catch (IOException | RuntimeException backupFailure) {
                    logger.fine("Backup " + backup + " is also unreadable: "
                            + backupFailure.getMessage());
                }
            }
            if (primaryFailure instanceof IOException io) throw io;
            throw (RuntimeException) primaryFailure;
        }
    }

    /**
     * Best-effort warm-up: reads and decodes the map's snapshot off the main thread and fills the
     * decode cache, so a later {@link #load} is a cache hit. Never throws: a missing, corrupt or
     * oversized file leaves the cache untouched and {@link #load} then behaves exactly as if no
     * preload had happened. Safe to call repeatedly; duplicate preloads may decode twice and the
     * cache accepts whichever finishes last (a stale entry is re-validated by size and mtime).
     *
     * @return the background task, completed when the cache is warm or the attempt gave up
     */
    public CompletableFuture<Void> preload(String mapId) {
        return CompletableFuture.runAsync(() -> {
            try {
                Path file = snapshotPath(mapId);
                if (!Files.isRegularFile(file)) return;
                long size = Files.size(file);
                long modified = Files.getLastModifiedTime(file).toMillis();
                Cached cached = cache.get(mapId);
                if (cached != null && cached.size() == size && cached.modified() == modified
                        && cached.snapshot().get() != null) {
                    return;
                }
                ArenaSnapshot decoded = decodeFile(file);
                cache.put(mapId, new Cached(size, modified, new SoftReference<>(decoded)));
            } catch (IOException | RuntimeException e) {
                logger.log(Level.FINE, "Arena snapshot preload failed for map '" + mapId + "'", e);
            }
        });
    }

    /** Size-checked decode of one snapshot file; refuses oversized files before reading them. */
    private static ArenaSnapshot decodeFile(Path file) throws IOException {
        long size = Files.size(file);
        if (size > MAX_SNAPSHOT_BYTES) {
            throw new IOException("arena snapshot file is too large (" + size + " bytes, max "
                    + MAX_SNAPSHOT_BYTES + "): " + file);
        }
        return ArenaSnapshotCodec.decode(Files.readAllBytes(file));
    }

    /** Atomic, durable write: backups, temp file, fsync, replace in one move, fsync the directory. */
    public void save(String mapId, ArenaSnapshot snapshot) throws IOException {
        Path target = snapshotPath(mapId);
        Files.createDirectories(target.getParent());
        byte[] bytes = ArenaSnapshotCodec.encode(snapshot);
        if (bytes.length > MAX_SNAPSHOT_BYTES) {
            throw new IOException("arena snapshot is too large to save (" + bytes.length + " bytes, max "
                    + MAX_SNAPSHOT_BYTES + "): " + target + " - existing snapshot left untouched");
        }
        Path temp = target.resolveSibling(FILE_NAME + "." + System.nanoTime() + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            rotateBackups(target);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            syncDirectory(target.getParent());
        } finally {
            Files.deleteIfExists(temp);
        }
        cache.remove(mapId);
    }

    private static void rotateBackups(Path target) throws IOException {
        if (!Files.isRegularFile(target)) return;
        for (int i = BACKUPS; i >= 2; i--) {
            Path from = target.resolveSibling(FILE_NAME + ".bak" + (i - 1));
            if (Files.isRegularFile(from)) {
                Files.move(from, target.resolveSibling(FILE_NAME + ".bak" + i),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.copy(target, target.resolveSibling(FILE_NAME + ".bak1"), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Best-effort fsync of a directory so a rename inside it survives power loss. */
    public static void syncDirectory(Path directory) {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // not every platform can fsync a directory; the file itself is already durable
        }
    }

    /**
     * Captures the region into the map's snapshot and saves it. Synchronous admin action: callers
     * must run it outside a round, on the main thread. Chunks are read through {@link ChunkSnapshot}
     * copies and empty sections are not read at all, which is the bulk of a typical arena.
     */
    public ArenaSnapshot capture(String mapId, ArenaRegion region) throws IOException {
        boolean frozen = protection != null;
        ArenaSnapshot snapshot = snapshotRegion(mapId, region);
        save(mapId, snapshot);
        if (integrity != null) {
            if (frozen) {
                integrity.markClean(mapId);
            } else {
                // Unfrozen: the scan may have baked in mid-capture world changes, so the result
                // must not be declared CLEAN over a possibly hybrid baseline.
                logger.warning("Captured arena snapshot for map '" + mapId + "' without a "
                        + "protection freeze; integrity state left unchanged — run /bg restore "
                        + "to verify the arena against this baseline before opening a round.");
            }
        }
        return snapshot;
    }

    /**
     * Reads the region from the world into memory without saving anything. When protection is
     * wired, the region is frozen for the scan (a freeze already running, e.g. a restore, is
     * left running) and unfrozen afterwards.
     */
    public ArenaSnapshot snapshotRegion(String mapId, ArenaRegion region) throws IOException {
        boolean freezeHere = protection != null && region != null
                && !protection.isRestoreInProgress();
        if (freezeHere) protection.setRestoreInProgress(true, region);
        try {
            return scanRegion(mapId, region);
        } finally {
            if (freezeHere) protection.setRestoreInProgress(false, null);
        }
    }

    private ArenaSnapshot scanRegion(String mapId, ArenaRegion region) throws IOException {
        World world = region == null ? null : region.world();
        if (world == null) {
            throw new IOException("arena world is not loaded; cannot capture map " + mapId);
        }

        int minX = region.min().x(), minY = region.min().y(), minZ = region.min().z();
        int maxX = region.max().x(), maxY = region.max().y(), maxZ = region.max().z();
        int worldMinY = world.getMinHeight();
        int worldMaxY = world.getMaxHeight() - 1;
        if (minY > maxY) {
            throw new IOException("arena capture region has inverted Y bounds [" + minY + ", " + maxY + "]");
        }
        if (minY < worldMinY || maxY > worldMaxY) {
            throw new IOException("arena capture region Y span [" + minY + ", " + maxY
                    + "] is outside the world build height [" + worldMinY + ", " + worldMaxY
                    + "]; nothing was scanned or saved");
        }

        long sx = (long) maxX - minX + 1L;
        long sy = (long) maxY - minY + 1L;
        long sz = (long) maxZ - minZ + 1L;
        long volume = saturateMul(sx, sy, sz, MAX_CAPTURE_VOLUME);
        if (volume > MAX_CAPTURE_VOLUME) {
            throw new IOException("arena capture selection is too large: " + sx + " x " + sy + " x " + sz
                    + " (max " + MAX_CAPTURE_VOLUME + " cells); nothing was scanned or saved");
        }

        long started = System.nanoTime();
        logger.warning("Capturing arena snapshot for map '" + mapId + "' (" + volume
                + " blocks): capture is synchronous on the main thread.");

        Map<BlockData, Integer> lookup = new HashMap<>();
        List<String> states = new ArrayList<>();
        int airIndex = indexOf(lookup, states, Material.AIR.createBlockData());
        Map<ChunkPos, short[]> chunks = new TreeMap<>();
        List<BlockEntityRecord> entities = new ArrayList<>();

        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                Chunk loaded = world.getChunkAt(chunkX, chunkZ);
                int x0 = Math.max(minX, chunkX * ArenaSnapshot.CHUNK_SIZE);
                int x1 = Math.min(maxX, chunkX * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
                int z0 = Math.max(minZ, chunkZ * ArenaSnapshot.CHUNK_SIZE);
                int z1 = Math.min(maxZ, chunkZ * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
                // 3-arg form: the 4-arg overload is unimplemented in MockBukkit (used by tests).
                ChunkSnapshot chunk = loaded.getChunkSnapshot(false, false, false);
                short[] cells = new short[ArenaSnapshot.cellCount(minX, minY, minZ, maxX, maxY, maxZ,
                        chunkX, chunkZ)];
                int offset = 0;
                for (int y = minY; y <= maxY; y++) {
                    boolean empty = chunk.isSectionEmpty((y - worldMinY) >> 4);
                    for (int z = z0; z <= z1; z++) {
                        for (int x = x0; x <= x1; x++) {
                            if (empty) {
                                cells[offset++] = (short) airIndex;
                                continue;
                            }
                            cells[offset++] = (short) indexOf(lookup, states,
                                    chunk.getBlockData(x & 15, y, z & 15));
                        }
                    }
                }
                chunks.put(new ChunkPos(chunkX, chunkZ), cells);
                collectBlockEntities(loaded, region, entities);
            }
        }

        ArenaSnapshot snapshot = ArenaSnapshot.adopt(mapId, world.getUID().toString(),
                minX, minY, minZ, maxX, maxY, maxZ,
                System.currentTimeMillis(), states, chunks, entities);
        logger.info("Captured arena snapshot for map '" + mapId + "' in "
                + ((System.nanoTime() - started) / 1_000_000L) + " ms ("
                + entities.size() + " block entities).");
        return snapshot;
    }

    /** Path of the staged (not yet promoted) snapshot for a map. */
    public Path stagedPath(String mapId) {
        return snapshotPath(mapId).resolveSibling(FILE_NAME + ".staged");
    }

    /** Writes a candidate snapshot next to the baseline. The baseline is not touched. */
    public void stage(String mapId, ArenaSnapshot candidate) throws IOException {
        Path target = stagedPath(mapId);
        Files.createDirectories(target.getParent());
        byte[] bytes = ArenaSnapshotCodec.encode(candidate);
        if (bytes.length > MAX_SNAPSHOT_BYTES) {
            throw new IOException("staged arena snapshot is too large (" + bytes.length + " bytes)");
        }
        Path temp = target.resolveSibling(FILE_NAME + ".staged." + System.nanoTime() + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            syncDirectory(target.getParent());
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** The staged candidate, or null when nothing is staged. */
    public ArenaSnapshot loadStaged(String mapId) throws IOException {
        Path file = stagedPath(mapId);
        if (!Files.isRegularFile(file)) return null;
        return decodeFile(file);
    }

    /** Makes the staged candidate the baseline (with backup rotation), then removes the stage. */
    public void promoteStaged(String mapId) throws IOException {
        ArenaSnapshot candidate = loadStaged(mapId);
        if (candidate == null) throw new IOException("nothing is staged for map '" + mapId + "'");
        save(mapId, candidate);
        Files.deleteIfExists(stagedPath(mapId));
    }

    public void discardStaged(String mapId) throws IOException {
        Files.deleteIfExists(stagedPath(mapId));
    }

    private void collectBlockEntities(Chunk chunk, ArenaRegion region, List<BlockEntityRecord> out) {
        Collection<BlockState> states;
        try {
            states = chunk.getTileEntities(
                    block -> region.containsBlock(block.getX(), block.getY(), block.getZ()), true);
        } catch (RuntimeException e) {
            // Some chunk implementations (e.g. test doubles) lack tile-entity queries; the block
            // capture still stands and only block-entity contents go unrestored for this chunk.
            logger.log(Level.WARNING, "Could not list block entities in chunk " + chunk.getX() + ","
                    + chunk.getZ() + "; their contents will not be restored.", e);
            return;
        }
        for (BlockState state : states) {
            try {
                byte[] payload = blockEntities.capture(state);
                if (payload != null) {
                    out.add(new BlockEntityRecord(state.getX(), state.getY(), state.getZ(), payload));
                }
            } catch (IOException | RuntimeException e) {
                logger.log(Level.WARNING, "Could not capture the block entity at " + state.getX() + ","
                        + state.getY() + "," + state.getZ() + "; it will not be restored.", e);
            }
        }
    }

    private static int indexOf(Map<BlockData, Integer> lookup, List<String> states, BlockData data) {
        Integer index = lookup.get(data);
        if (index == null) {
            index = states.size();
            if (index >= ArenaSnapshot.MAX_PALETTE) {
                throw new IllegalStateException("arena has more than " + ArenaSnapshot.MAX_PALETTE
                        + " distinct block states");
            }
            states.add(data.getAsString());
            lookup.put(data, index);
        }
        return index;
    }

    /** Saturating multiply for volume checks; returns cap+1 once the product exceeds cap. */
    private static long saturateMul(long a, long b, long c, long cap) {
        long v = Math.min(a, cap + 1L);
        if (b > cap / Math.max(1L, v)) v = cap + 1L; else v *= b;
        if (v > cap) return cap + 1L;
        if (c > cap / Math.max(1L, v)) return cap + 1L;
        return v * c;
    }
}
