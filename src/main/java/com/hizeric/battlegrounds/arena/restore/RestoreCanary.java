package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import org.bukkit.Chunk;
import org.bukkit.block.Block;

/**
 * Checks the first section a {@link SectionWriter} produces in a session against the public API,
 * cell by cell. Runs once per session on the main thread; if it fails, the writer is disabled and
 * the normal verification rounds repair the section with the API writer.
 */
final class RestoreCanary {

    private volatile boolean passed;
    private volatile boolean failed;

    boolean pending() {
        return !passed && !failed;
    }

    boolean failed() {
        return failed;
    }

    /** @return true when every cell of the section matches the snapshot */
    boolean verify(Chunk chunk, int worldSection, int worldMinY, int cellBase, int layerSize,
                   ArenaSnapshot.ChunkCells cells, PaletteBlockData palette) {
        int sectionLo = worldMinY + (worldSection << 4);
        for (int ly = 0; ly < 16; ly++) {
            int y = sectionLo + ly;
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int index = cellBase + ly * layerSize + lz * 16 + lx;
                    Block block = chunk.getBlock(lx, y, lz);
                    if (!palette.data[cells.get(index)].equals(block.getBlockData())) {
                        failed = true;
                        return false;
                    }
                }
            }
        }
        passed = true;
        return true;
    }
}
