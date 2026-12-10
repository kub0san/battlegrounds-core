package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.BlockEntityRecord;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32C;

/**
 * Pure binary codec for {@link ArenaSnapshot}. No Bukkit, no files. Encoding is deterministic: the
 * palette is already canonical, chunks go in (x, z) order, chunk bodies are run-length encoded,
 * then a CRC32C of the body is appended.
 *
 * <pre>
 * body = BGCARENA1 | version | mapId | worldId | min/max (6 ints) | capturedAt
 *        palette count + UTF state strings
 *        chunk count + per chunk: x, z, cellCount, runCount, (varint index, varint length)*
 *        [v2+] block entity count + per entity: x, y, z, byteLength, bytes (v3 payloads are segmented)
 * file = body | int crc32c(body)
 * </pre>
 *
 * <p>Version 1 files (no block entity section) are still read. Every count is bounded before any
 * allocation, and any malformed input surfaces as an {@link IOException}, never as a runtime
 * exception.</p>
 */
public final class ArenaSnapshotCodec {

    public static final String MAGIC = "BGCARENA1";
    // v3: block-entity payloads are segmented (one segment per handler). v1/v2 still decode;
    // v2 payloads (single-handler envelope) are read by the registry's legacy path.
    public static final int FORMAT_VERSION = 3;

    private static final int MAX_CHUNKS = 1_000_000;
    private static final int MAX_BLOCK_ENTITIES = 200_000;
    private static final int MAX_BLOCK_ENTITY_BYTES = 1 << 20;
    /** Ceiling on decoded cells before any per-chunk array is allocated. */
    static final long MAX_DECODED_CELLS = 16_000_000L;
    private static final int CHECKSUM_BYTES = 4;

    private ArenaSnapshotCodec() {
    }

    public static byte[] encode(ArenaSnapshot snapshot) {
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream(1 << 16);
            try (DataOutputStream out = new DataOutputStream(body)) {
                out.writeUTF(MAGIC);
                out.writeInt(FORMAT_VERSION);
                out.writeUTF(snapshot.mapId());
                out.writeUTF(snapshot.worldId());
                out.writeInt(snapshot.minX());
                out.writeInt(snapshot.minY());
                out.writeInt(snapshot.minZ());
                out.writeInt(snapshot.maxX());
                out.writeInt(snapshot.maxY());
                out.writeInt(snapshot.maxZ());
                out.writeLong(snapshot.capturedAt());

                List<String> palette = snapshot.palette();
                out.writeInt(palette.size());
                for (String state : palette) out.writeUTF(state);

                List<ChunkPos> positions = snapshot.chunkPositions();
                out.writeInt(positions.size());
                for (ChunkPos pos : positions) {
                    short[] cells = snapshot.rawCells(pos);
                    out.writeInt(pos.x());
                    out.writeInt(pos.z());
                    out.writeInt(cells.length);
                    writeRuns(out, cells);
                }

                List<BlockEntityRecord> entities = snapshot.blockEntities();
                out.writeInt(entities.size());
                for (BlockEntityRecord entity : entities) {
                    out.writeInt(entity.x());
                    out.writeInt(entity.y());
                    out.writeInt(entity.z());
                    out.writeInt(entity.data().length);
                    out.write(entity.data());
                }
            }
            byte[] bytes = body.toByteArray();
            CRC32C crc = new CRC32C();
            crc.update(bytes);
            ByteBuffer file = ByteBuffer.allocate(bytes.length + CHECKSUM_BYTES);
            file.put(bytes).putInt((int) crc.getValue());
            return file.array();
        } catch (IOException e) {
            throw new IllegalStateException("Could not encode the arena snapshot", e);
        }
    }

    public static ArenaSnapshot decode(byte[] bytes) throws IOException {
        try {
            return decodeChecked(bytes);
        } catch (RuntimeException e) {
            // Hostile or corrupt input must never escape as an unchecked exception.
            throw new IOException("arena snapshot is malformed: " + e.getMessage(), e);
        }
    }

    private static ArenaSnapshot decodeChecked(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length <= CHECKSUM_BYTES) throw new IOException("arena snapshot file is empty");
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, bytes.length - CHECKSUM_BYTES);
        int stored = ByteBuffer.wrap(bytes, bytes.length - CHECKSUM_BYTES, CHECKSUM_BYTES).getInt();
        if ((int) crc.getValue() != stored) throw new IOException("arena snapshot checksum mismatch");

        try (DataInputStream in = new DataInputStream(
                new ByteArrayInputStream(bytes, 0, bytes.length - CHECKSUM_BYTES))) {
            String magic = in.readUTF();
            if (!MAGIC.equals(magic)) throw new IOException("arena snapshot file has an unknown header");
            int version = in.readInt();
            if (version < 1 || version > FORMAT_VERSION) {
                throw new IOException("unsupported arena snapshot version: " + version);
            }

            String mapId = in.readUTF();
            String worldId = in.readUTF();
            int minX = in.readInt(), minY = in.readInt(), minZ = in.readInt();
            int maxX = in.readInt(), maxY = in.readInt(), maxZ = in.readInt();
            ArenaSnapshot.validateBounds(minX, minY, minZ, maxX, maxY, maxZ);
            long capturedAt = in.readLong();

            int paletteSize = in.readInt();
            if (paletteSize < 0 || paletteSize > ArenaSnapshot.MAX_PALETTE) {
                throw new IOException("arena snapshot palette size is implausible: " + paletteSize);
            }
            List<String> palette = new ArrayList<>(paletteSize);
            for (int i = 0; i < paletteSize; i++) palette.add(in.readUTF());

            int chunkCount = in.readInt();
            if (chunkCount < 0 || chunkCount > MAX_CHUNKS) {
                throw new IOException("arena snapshot chunk count is implausible: " + chunkCount);
            }
            Map<ChunkPos, short[]> chunks = new TreeMap<>();
            long totalCells = 0L;
            for (int i = 0; i < chunkCount; i++) {
                int chunkX = in.readInt();
                int chunkZ = in.readInt();
                ChunkPos pos = new ChunkPos(chunkX, chunkZ);
                int cells = in.readInt();
                int expected = ArenaSnapshot.cellCount(minX, minY, minZ, maxX, maxY, maxZ, chunkX, chunkZ);
                if (cells <= 0 || cells != expected) {
                    throw new IOException("chunk " + pos + " has " + cells + " cells, expected " + expected);
                }
                totalCells += cells;
                if (totalCells > MAX_DECODED_CELLS) {
                    throw new IOException("arena snapshot decoded cell count exceeds the cap: " + totalCells);
                }
                short[] indices = readRuns(in, cells, paletteSize);
                if (chunks.put(pos, indices) != null) {
                    throw new IOException("duplicate arena snapshot chunk: " + pos);
                }
            }

            List<BlockEntityRecord> entities = new ArrayList<>();
            if (version >= 2) {
                int count = in.readInt();
                if (count < 0 || count > MAX_BLOCK_ENTITIES) {
                    throw new IOException("arena snapshot block entity count is implausible: " + count);
                }
                for (int i = 0; i < count; i++) {
                    int x = in.readInt(), y = in.readInt(), z = in.readInt();
                    int length = in.readInt();
                    if (length < 0 || length > MAX_BLOCK_ENTITY_BYTES || length > in.available()) {
                        throw new IOException("arena snapshot block entity has an implausible size: " + length);
                    }
                    byte[] data = new byte[length];
                    in.readFully(data);
                    entities.add(new BlockEntityRecord(x, y, z, data));
                }
            }
            if (in.available() != 0) throw new IOException("arena snapshot has trailing bytes");
            return ArenaSnapshot.adopt(mapId, worldId, minX, minY, minZ, maxX, maxY, maxZ,
                    capturedAt, palette, chunks, entities);
        }
    }

    private static void writeRuns(DataOutputStream out, short[] cells) throws IOException {
        ByteArrayOutputStream runBytes = new ByteArrayOutputStream(Math.max(16, cells.length >> 4));
        DataOutputStream runs = new DataOutputStream(runBytes);
        int runCount = 0;
        int i = 0;
        while (i < cells.length) {
            short cell = cells[i];
            int j = i + 1;
            while (j < cells.length && cells[j] == cell) j++;
            writeVarInt(runs, cell & 0xFFFF);
            writeVarInt(runs, j - i);
            runCount++;
            i = j;
        }
        out.writeInt(runCount);
        runBytes.writeTo(out);
    }

    private static short[] readRuns(DataInputStream in, int cells, int paletteSize) throws IOException {
        int runCount = in.readInt();
        if (runCount < 0 || runCount > cells) {
            throw new IOException("chunk has an implausible run count: " + runCount);
        }
        short[] indices = new short[cells];
        int filled = 0;
        for (int run = 0; run < runCount; run++) {
            int index = readVarInt(in);
            int length = readVarInt(in);
            if (index < 0 || index >= paletteSize) {
                throw new IOException("chunk has an out-of-range palette index");
            }
            if (length <= 0 || length > cells - filled) {
                throw new IOException("chunk has a run that overflows the chunk");
            }
            Arrays.fill(indices, filled, filled + length, (short) index);
            filled += length;
        }
        if (filled != cells) {
            throw new IOException("chunk runs cover " + filled + " of " + cells + " cells");
        }
        return indices;
    }

    private static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = in.readUnsignedByte();
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return result;
            shift += 7;
            if (shift > 28) throw new IOException("varint is too long");
        }
    }
}
