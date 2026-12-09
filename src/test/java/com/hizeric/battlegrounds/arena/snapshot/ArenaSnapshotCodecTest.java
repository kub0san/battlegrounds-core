package com.hizeric.battlegrounds.arena.snapshot;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32C;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ArenaSnapshotCodecTest {

    @Test
    void roundTripsAndIsDeterministic() throws IOException {
        ArenaSnapshot snapshot = twoChunkSnapshot();
        byte[] first = ArenaSnapshotCodec.encode(snapshot);
        assertArrayEquals(first, ArenaSnapshotCodec.encode(snapshot));

        ArenaSnapshot decoded = ArenaSnapshotCodec.decode(first);
        assertEquals(snapshot.contentFingerprint(), decoded.contentFingerprint());
        assertEquals("minecraft:stone", decoded.stateAt(0, 60, 0));
    }

    @Test
    void rejectsACorruptedChecksum() throws IOException {
        byte[] bytes = ArenaSnapshotCodec.encode(twoChunkSnapshot());
        bytes[bytes.length / 2] ^= 0x5A;
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(bytes));
    }

    @Test
    void rejectsTrailingBytes() throws IOException {
        byte[] bytes = withChecksum(out -> {
            writeValidBody(out);
            out.writeInt(123);
        });
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(bytes));
    }

    @Test
    void rejectsDuplicateChunk() throws IOException {
        byte[] bytes = withChecksum(out -> {
            writeHeader(out);
            out.writeInt(2);
            writeChunk(out, 0, 0, 2, 1, 0, 2);
            writeChunk(out, 0, 0, 2, 1, 0, 2);
        });
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(bytes));
    }

    @Test
    void rejectsRunThatOverflowsItsChunk() throws IOException {
        byte[] bytes = withChecksum(out -> {
            writeHeader(out);
            out.writeInt(1);
            writeChunk(out, 0, 0, 2, 1, 0, 999);
        });
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(bytes));
    }

    @Test
    void rejectsOutOfRangePaletteIndex() throws IOException {
        byte[] bytes = withChecksum(out -> {
            writeHeader(out);
            out.writeInt(1);
            writeChunk(out, 0, 0, 2, 1, 99, 2);
        });
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(bytes));
    }

    @Test
    void rejectsImplausibleHeaderCounts() throws IOException {
        byte[] negativeChunks = withChecksum(out -> {
            writeHeader(out);
            out.writeInt(-1);
        });
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(negativeChunks));
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(new byte[0]));
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(
                "not a snapshot".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsMissingChunkCells() throws IOException {
        // Bounds are 2x1x1 but the chunk claims only one cell.
        byte[] bytes = withChecksum(out -> {
            writeHeader(out);
            out.writeInt(1);
            writeChunk(out, 0, 0, 1, 1, 0, 1);
        });
        assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(bytes));
    }

    // ------------------------------------------------------------------ helpers

    private static ArenaSnapshot twoChunkSnapshot() {
        short[] firstChunk = new short[16];
        firstChunk[0] = 1; // stone at (0, 60, 0), air elsewhere
        return ArenaSnapshot.of("default", "world", 0, 60, 0, 16, 60, 0, 1L,
                List.of("minecraft:air", "minecraft:stone"),
                Map.of(new ArenaSnapshot.ChunkPos(0, 0), firstChunk,
                        new ArenaSnapshot.ChunkPos(1, 0), new short[]{0}), List.of());
    }

    /** Header declares a 2x1x1 region so a chunk must carry two cells. */
    private static void writeHeader(DataOutputStream out) throws IOException {
        out.writeUTF(ArenaSnapshotCodec.MAGIC);
        out.writeInt(ArenaSnapshotCodec.FORMAT_VERSION);
        out.writeUTF("default");
        out.writeUTF("world");
        out.writeInt(0);
        out.writeInt(60);
        out.writeInt(0);
        out.writeInt(1);
        out.writeInt(60);
        out.writeInt(0);
        out.writeLong(1L);
        out.writeInt(1);
        out.writeUTF("minecraft:air");
    }

    private static void writeValidBody(DataOutputStream out) throws IOException {
        writeHeader(out);
        out.writeInt(1);
        writeChunk(out, 0, 0, 2, 2, 0, 1);
        if (ArenaSnapshotCodec.FORMAT_VERSION >= 2) out.writeInt(0); // block entity count
    }

    private static void writeChunk(DataOutputStream out, int x, int z, int cells,
                                   int runCount, int paletteIndex, int runLength) throws IOException {
        out.writeInt(x);
        out.writeInt(z);
        out.writeInt(cells);
        out.writeInt(runCount);
        writeVarInt(out, paletteIndex);
        writeVarInt(out, runLength);
    }

    private static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static byte[] withChecksum(BodyWriter writer) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(body)) {
            writer.write(out);
        }
        byte[] bytes = body.toByteArray();
        CRC32C crc = new CRC32C();
        crc.update(bytes);
        return ByteBuffer.allocate(bytes.length + 4).put(bytes).putInt((int) crc.getValue()).array();
    }

    @FunctionalInterface
    private interface BodyWriter {
        void write(DataOutputStream out) throws IOException;
    }
}
