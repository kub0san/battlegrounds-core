package com.hizeric.battlegrounds.arena.restore.blockentity;

import org.bukkit.block.BlockState;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Captures, compares and re-applies the state of one family of block entities (containers, signs,
 * ...). Handlers are stateless and main-thread only: every method takes a {@link BlockState}
 * snapshot, which is the only safe way to read tile data through the public API.
 *
 * <p>Comparison is semantic ({@link #matches}), never a byte comparison of re-serialized data, so
 * a harmless difference in NBT key order can never make a restore fail to converge.</p>
 */
public interface BlockEntityHandler {

    /** Stable identifier written into every payload; never change it once snapshots exist. */
    String id();

    boolean supports(BlockState state);

    /** Writes everything needed to rebuild this entity. */
    void write(BlockState state, DataOutputStream out) throws IOException;

    /** True when {@code live} already equals the serialized state in {@code in}. */
    boolean matches(BlockState live, DataInputStream in) throws IOException;

    /**
     * Applies the serialized state to {@code live}.
     *
     * @return true when the state was modified and must be {@code update}d by the caller
     */
    boolean apply(BlockState live, DataInputStream in) throws IOException;
}
