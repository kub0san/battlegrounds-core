package com.hizeric.battlegrounds.arena.restore;

import org.bukkit.ChunkSnapshot;

/**
 * {@link ChunkDiff.CellComparer} over a Bukkit {@link ChunkSnapshot}. A chunk snapshot is a private
 * copy of the chunk's section data, so reading it from a worker thread never touches live world
 * state; the main thread only pays for taking the copy.
 */
final class PaperChunkComparer implements ChunkDiff.CellComparer {

    private final ChunkSnapshot chunk;
    private final PaletteBlockData palette;

    PaperChunkComparer(ChunkSnapshot chunk, PaletteBlockData palette) {
        this.chunk = chunk;
        this.palette = palette;
    }

    @Override
    public boolean matches(int x, int y, int z, int paletteIndex) {
        if (palette.stateless[paletteIndex]) {
            return chunk.getBlockType(x & 15, y, z & 15) == palette.materials[paletteIndex];
        }
        return palette.data[paletteIndex].equals(chunk.getBlockData(x & 15, y, z & 15));
    }

    @Override
    public boolean specialAt(int x, int y, int z) {
        return PaletteBlockData.isSpecial(chunk.getBlockType(x & 15, y, z & 15));
    }

    @Override
    public boolean sectionEmpty(int sectionIndex) {
        try {
            return chunk.isSectionEmpty(sectionIndex);
        } catch (RuntimeException e) {
            return false; // never skip on doubt: fall back to per-cell comparison
        }
    }
}
