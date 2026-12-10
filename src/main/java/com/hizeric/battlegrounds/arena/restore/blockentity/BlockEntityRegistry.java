package com.hizeric.battlegrounds.arena.restore.blockentity;

import org.bukkit.block.BlockState;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Ordered set of {@link BlockEntityHandler}s plus the payload envelope
 * {@code int segments | (UTF handlerId | int length | handler bytes)*}.
 *
 * <p>Every handler that supports a state contributes its own segment, so facets compose: a chest
 * is covered by the inventory handler <em>and</em> the loot-table handler, a decorated pot by the
 * inventory, loot and sherd handlers. A segment whose handler is no longer registered is skipped
 * (it counts as matching), so removing a handler never makes restores fail.</p>
 */
public final class BlockEntityRegistry {

    private final List<BlockEntityHandler> handlers = new CopyOnWriteArrayList<>();

    public static BlockEntityRegistry withDefaults() {
        return new BlockEntityRegistry()
                .register(new InventoryEntityHandler())
                .register(new LootableEntityHandler())
                .register(new SignEntityHandler())
                .register(new SkullEntityHandler())
                .register(new DecoratedPotEntityHandler())
                .register(new BrushableEntityHandler());
    }

    public BlockEntityRegistry register(BlockEntityHandler handler) {
        handlers.add(handler);
        return this;
    }

    private List<BlockEntityHandler> supporting(BlockState state) {
        List<BlockEntityHandler> found = new ArrayList<>(2);
        for (BlockEntityHandler handler : handlers) {
            if (handler.supports(state)) found.add(handler);
        }
        return found;
    }

    private BlockEntityHandler byId(String id) {
        for (BlockEntityHandler handler : handlers) {
            if (handler.id().equals(id)) return handler;
        }
        return null;
    }

    /** True when at least one handler would capture this state. */
    public boolean handles(BlockState state) {
        if (state == null) return false;
        for (BlockEntityHandler handler : handlers) {
            if (handler.supports(state)) return true;
        }
        return false;
    }

    /** Serialized payload for the state, or {@code null} when no handler supports it. */
    public byte[] capture(BlockState state) throws IOException {
        List<BlockEntityHandler> active = state == null ? List.of() : supporting(state);
        if (active.isEmpty()) return null;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(active.size());
            for (BlockEntityHandler handler : active) {
                ByteArrayOutputStream segment = new ByteArrayOutputStream(128);
                try (DataOutputStream segmentOut = new DataOutputStream(segment)) {
                    handler.write(state, segmentOut);
                }
                out.writeUTF(handler.id());
                out.writeInt(segment.size());
                segment.writeTo(out);
            }
        }
        return bytes.toByteArray();
    }

    /** True when the live state already equals every segment of the payload. */
    public boolean matches(BlockState live, byte[] payload) throws IOException {
        if (isLegacy(payload)) return legacyMatches(live, payload);
        boolean equal = true;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                String id = in.readUTF();
                byte[] segment = readSegment(in);
                BlockEntityHandler handler = byId(id);
                if (handler == null) continue;
                try (DataInputStream segmentIn = new DataInputStream(new ByteArrayInputStream(segment))) {
                    equal &= handler.supports(live) && handler.matches(live, segmentIn);
                }
            }
        }
        return equal;
    }

    /** Applies every segment to {@code live}; true when the caller must {@code live.update(true, false)}. */
    public boolean apply(BlockState live, byte[] payload) throws IOException {
        if (isLegacy(payload)) return legacyApply(live, payload);
        boolean changed = false;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                String id = in.readUTF();
                byte[] segment = readSegment(in);
                BlockEntityHandler handler = byId(id);
                if (handler == null || !handler.supports(live)) continue;
                try (DataInputStream segmentIn = new DataInputStream(new ByteArrayInputStream(segment))) {
                    changed |= handler.apply(live, segmentIn);
                }
            }
        }
        return changed;
    }

    /**
     * Detects the pre-segmented (snapshot format v2) envelope {@code UTF handlerId | handler bytes}.
     * A segmented payload starts with a small segment count whose first bytes cannot be a valid
     * UTF length for a handler id longer than the payload... in practice: handler ids are short
     * ASCII tokens, so a v2 payload's first two bytes read as a UTF length in a plausible range
     * and the following bytes are printable ASCII.
     */
    private static boolean isLegacy(byte[] payload) {
        if (payload == null || payload.length < 3) return false;
        int count = ((payload[0] & 0xFF) << 24) | ((payload[1] & 0xFF) << 16)
                | ((payload[2] & 0xFF) << 8) | (payload[3] & 0xFF);
        if (count >= 1 && count <= 16) return false; // segmented
        int utfLen = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
        if (utfLen < 1 || utfLen > 32 || 2 + utfLen > payload.length) return false;
        for (int i = 2; i < 2 + utfLen; i++) {
            byte b = payload[i];
            if (b < 0x20 || b > 0x7E) return false;
        }
        return true;
    }

    private boolean legacyMatches(BlockState live, byte[] payload) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            String id = in.readUTF();
            // Pre-split inventory payloads fold loot fields into the inventory segment.
            if ("inventory".equals(id)) {
                return live instanceof io.papermc.paper.block.TileStateInventoryHolder
                        && InventoryEntityHandler.matchesLegacy(live, in);
            }
            BlockEntityHandler handler = byId(id);
            if (handler == null) return true;
            return handler.supports(live) && handler.matches(live, in);
        }
    }

    private boolean legacyApply(BlockState live, byte[] payload) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            String id = in.readUTF();
            if ("inventory".equals(id)) {
                if (!(live instanceof io.papermc.paper.block.TileStateInventoryHolder)) return false;
                return InventoryEntityHandler.applyLegacy(live, in);
            }
            BlockEntityHandler handler = byId(id);
            if (handler == null || !handler.supports(live)) return false;
            return handler.apply(live, in);
        }
    }

    private static byte[] readSegment(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available()) throw new IOException("bad block entity segment length " + length);
        byte[] segment = new byte[length];
        in.readFully(segment);
        return segment;
    }
}
