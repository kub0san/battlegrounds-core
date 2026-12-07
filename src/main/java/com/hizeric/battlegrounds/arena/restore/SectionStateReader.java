package com.hizeric.battlegrounds.arena.restore;

import org.bukkit.Chunk;

/**
 * Block-state reader for the arena reconcile hot loop.
 *
 * <p>Returns the state string in the same form as {@code BlockData#getAsString()}, or {@code null}
 * when the cell cannot be read. The engine treats {@code null} as a failure for that chunk, never
 * as a clean skip, so an unreadable cell fails the restore closed.</p>
 */
public interface SectionStateReader {

    @FunctionalInterface
    interface StateProbe {
        String stateAt(Chunk chunk, int x, int y, int z);
    }

    String stateAt(Chunk chunk, int x, int y, int z);

    /** Test seam: a reader backed by an injected probe. */
    static SectionStateReader forProbe(StateProbe probe) {
        return probe::stateAt;
    }

    /** Production adapter over stable Paper public API. */
    static SectionStateReader create() {
        return new PaperApiSectionReader();
    }

    final class PaperApiSectionReader implements SectionStateReader {
        @Override
        public String stateAt(Chunk chunk, int x, int y, int z) {
            if (chunk == null) return null;
            try {
                // Chunk.getBlock expects chunk-local X/Z and world Y.
                return chunk.getBlock(x & 15, y, z & 15).getBlockData().getAsString();
            } catch (RuntimeException e) {
                return null;
            }
        }
    }
}
