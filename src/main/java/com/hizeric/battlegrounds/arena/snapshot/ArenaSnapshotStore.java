package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.util.MapIds;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * Disk owner for per-map snapshots: {@code battleground/arena/<mapId>/snapshot.bin}.
 * Only an explicit admin capture writes a file; a missing snapshot warns and returns null so a
 * dirty world can never silently become the baseline.
 */
public final class ArenaSnapshotStore {

    public static final String DEFAULT_MAP_ID = MapIds.DEFAULT_MAP_ID;
    /** Refuse a snapshot larger than this before any byte is read into memory. */
    public static final long MAX_SNAPSHOT_BYTES = 64L * 1024L * 1024L;
    /** Reject a capture selection larger than this before loading any chunk. */
    public static final long MAX_CAPTURE_VOLUME = 16_000_000L;

    private static final String TMP_SUFFIX = ".tmp";

    private final Path arenaRoot;
    private final Logger logger;

    public ArenaSnapshotStore(Path arenaRoot, Logger logger) {
        this.arenaRoot = Objects.requireNonNull(arenaRoot, "arenaRoot");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public Path snapshotPath(String mapId) {
        String normalized = MapIds.normalize(mapId);
        if (!MapIds.isValid(normalized)) {
            throw new IllegalArgumentException("unsafe arena map id: " + mapId);
        }
        return arenaRoot.resolve(normalized).resolve("snapshot.bin");
    }

    public boolean exists(String mapId) {
        return Files.isRegularFile(snapshotPath(mapId));
    }

    public ArenaSnapshot load(String mapId) throws IOException {
        Path file = snapshotPath(mapId);
        if (!Files.isRegularFile(file)) {
            logger.warning("No arena snapshot for map '" + mapId + "' at " + file
                    + " - restore skipped until an admin captures it.");
            return null;
        }
        long size = Files.size(file);
        if (size > MAX_SNAPSHOT_BYTES) {
            throw new IOException("arena snapshot file is too large (" + size + " bytes, max "
                    + MAX_SNAPSHOT_BYTES + "): " + file);
        }
        return ArenaSnapshotCodec.decode(Files.readAllBytes(file));
    }

    /** Atomic, durable write: temp file, fsync, then replace the target in one move. */
    public void save(String mapId, ArenaSnapshot snapshot) throws IOException {
        Path target = snapshotPath(mapId);
        Files.createDirectories(target.getParent());
        Path temp = target.resolveSibling(target.getFileName() + TMP_SUFFIX);
        byte[] bytes = ArenaSnapshotCodec.encode(snapshot);
        if (bytes.length > MAX_SNAPSHOT_BYTES) {
            throw new IOException("arena snapshot is too large to save (" + bytes.length + " bytes, max "
                    + MAX_SNAPSHOT_BYTES + "): " + target + " - existing snapshot left untouched");
        }
        try {
            try (FileChannel channel = FileChannel.open(temp,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Captures the region into the map's snapshot and saves it. Synchronous admin action:
     * callers must run it outside a round, on the main thread.
     */
    public ArenaSnapshot capture(String mapId, ArenaRegion region) throws IOException {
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

        // shortcut: capture runs synchronously on the main thread. It is an explicit
        // admin action outside a round, capped by MAX_CAPTURE_VOLUME and logged with its
        // duration; replace with a budgeted capture engine if arenas grow past that.
        long started = System.nanoTime();
        logger.warning("Capturing arena snapshot for map '" + mapId + "' (" + volume
                + " blocks): capture is synchronous on the main thread.");

        Map<BlockData, Integer> lookup = new HashMap<>();
        List<String> states = new ArrayList<>();
        Map<ChunkPos, int[]> chunks = new TreeMap<>();

        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                Chunk loaded = world.getChunkAt(chunkX, chunkZ);
                int x0 = Math.max(minX, chunkX * ArenaSnapshot.CHUNK_SIZE);
                int x1 = Math.min(maxX, chunkX * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
                int z0 = Math.max(minZ, chunkZ * ArenaSnapshot.CHUNK_SIZE);
                int z1 = Math.min(maxZ, chunkZ * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
                ChunkSnapshot chunk = loaded.getChunkSnapshot(false, false, false);
                int[] cells = new int[ArenaSnapshot.cellCount(minX, minY, minZ, maxX, maxY, maxZ,
                        chunkX, chunkZ)];
                int offset = 0;
                for (int y = minY; y <= maxY; y++) {
                    for (int z = z0; z <= z1; z++) {
                        for (int x = x0; x <= x1; x++) {
                            BlockData data = chunk.getBlockData(x & 15, y, z & 15);
                            Integer index = lookup.get(data);
                            if (index == null) {
                                index = states.size();
                                states.add(data.getAsString());
                                lookup.put(data, index);
                            }
                            cells[offset++] = index;
                        }
                    }
                }
                chunks.put(new ChunkPos(chunkX, chunkZ), cells);
            }
        }

        ArenaSnapshot snapshot = new ArenaSnapshot(mapId, world.getUID().toString(),
                minX, minY, minZ, maxX, maxY, maxZ,
                System.currentTimeMillis(), states, chunks);
        save(mapId, snapshot);
        logger.info("Captured arena snapshot for map '" + mapId + "' in "
                + ((System.nanoTime() - started) / 1_000_000L) + " ms.");
        return snapshot;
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
