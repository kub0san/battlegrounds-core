package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import org.bukkit.Chunk;

/**
 * Optional fast path that writes a whole, fully-inside section in one go. Implemented by the NMS
 * module; the engine never requires it. Every method is main-thread only.
 *
 * <p>Contract: {@link #writeSection} is only called for a section that lies entirely inside both the
 * region and the chunk footprint, so it may replace every cell of that section. It must set exactly
 * the snapshot's states, must not run physics or neighbour updates (the snapshot already holds every
 * block-state property), and must return the number of cells it wrote, or -1 to refuse, in which case
 * the engine uses the API writer for that section.</p>
 */
public interface SectionWriter {

    /** Short name for logs and status output. */
    String name();

    /**
     * @param worldSection index counted from the world's min height
     * @param cellBase     index of the section's first cell in {@code cells} (ZXY order, Y outermost)
     * @param layerSize    cells per Y layer of this chunk (16 x 16 for a fully inside chunk)
     */
    int writeSection(Chunk chunk, int worldSection, int cellBase, int layerSize,
                     ArenaSnapshot.ChunkCells cells, PaletteBlockData palette);

    /** After every section of a chunk was written: light, heightmaps, dirty flag, client refresh. */
    void finishChunk(Chunk chunk);

    /** Stops using this writer for the rest of the session. */
    void disable(String reason);

    boolean enabled();
}
