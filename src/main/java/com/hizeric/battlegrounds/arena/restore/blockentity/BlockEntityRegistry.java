package com.hizeric.battlegrounds.arena.restore.blockentity;

import org.bukkit.block.BlockState;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Ordered set of {@link BlockEntityHandler}s plus the payload envelope
 * ({@code UTF handlerId | handler bytes}). The first registered handler that supports a state wins,
 * so a custom handler registered with {@link #registerFirst} overrides a built-in one.
 */
public final class BlockEntityRegistry {

    private final List<BlockEntityHandler> handlers = new CopyOnWriteArrayList<>();

    public static BlockEntityRegistry withDefaults() {
        BlockEntityRegistry registry = new BlockEntityRegistry();
        registry.handlers.add(new SignEntityHandler());
        registry.handlers.add(new InventoryEntityHandler());
        return registry;
    }

    public BlockEntityRegistry registerFirst(BlockEntityHandler handler) {
        handlers.add(0, handler);
        return this;
    }

    public BlockEntityRegistry register(BlockEntityHandler handler) {
        handlers.add(handler);
        return this;
    }

    private BlockEntityHandler forState(BlockState state) {
        for (BlockEntityHandler handler : handlers) {
            if (handler.supports(state)) return handler;
        }
        return null;
    }

    private BlockEntityHandler byId(String id) {
        for (BlockEntityHandler handler : handlers) {
            if (handler.id().equals(id)) return handler;
        }
        return null;
    }

    /** True when some handler would capture this state. */
    public boolean handles(BlockState state) {
        return state != null && forState(state) != null;
    }

    /** Serialized payload for the state, or {@code null} when no handler supports it. */
    public byte[] capture(BlockState state) throws IOException {
        BlockEntityHandler handler = state == null ? null : forState(state);
        if (handler == null) return null;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF(handler.id());
            handler.write(state, out);
        }
        return bytes.toByteArray();
    }

    /**
     * True when the live state already equals the payload. A payload whose handler is no longer
     * registered cannot be restored, so it counts as matching rather than failing every restore.
     */
    public boolean matches(BlockState live, byte[] payload) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            BlockEntityHandler handler = byId(in.readUTF());
            if (handler == null) return true;
            return handler.supports(live) && handler.matches(live, in);
        }
    }

    /** Applies the payload to {@code live}; true when the caller must {@code live.update(true, false)}. */
    public boolean apply(BlockState live, byte[] payload) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            BlockEntityHandler handler = byId(in.readUTF());
            if (handler == null || !handler.supports(live)) return false;
            return handler.apply(live, in);
        }
    }
}
