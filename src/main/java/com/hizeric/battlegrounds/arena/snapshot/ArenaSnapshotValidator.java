package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkCells;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/** Fail-closed preflight for a snapshot, run before any arena world write. */
public final class ArenaSnapshotValidator {

    /** World identity and height limits, so validation stays pure and server-free. */
    public record WorldInfo(UUID id, String name, int minY, int maxYExclusive) {
    }

    public record ValidationResult(boolean valid, String reason) {
        public static ValidationResult success() {
            return new ValidationResult(true, null);
        }

        public static ValidationResult failure(String reason) {
            return new ValidationResult(false, reason);
        }
    }

    private ArenaSnapshotValidator() {
    }

    /** Returns the first reason the snapshot must not be restored from, or success. */
    public static ValidationResult validate(String requestedMapId, ArenaSnapshot snapshot,
                                            ArenaRegion region, WorldInfo world,
                                            Function<String, Boolean> paletteParses) {
        if (region == null) return ValidationResult.failure("arena region is null");
        if (snapshot == null) return ValidationResult.failure("arena snapshot is null");
        if (!Objects.equals(requestedMapId, snapshot.mapId())) {
            return ValidationResult.failure("map id mismatch: requested " + requestedMapId
                    + ", snapshot " + snapshot.mapId());
        }
        if (world == null || world.id() == null) return ValidationResult.failure("arena world is null");

        // Exact UUID identity: a recreated world with the same name is a different world.
        if (!Objects.equals(snapshot.worldId(), world.id().toString())) {
            return ValidationResult.failure("world mismatch: snapshot " + snapshot.worldId()
                    + ", world " + world.name() + "/" + world.id());
        }

        BlockPosition min = region.min();
        BlockPosition max = region.max();
        if (snapshot.minX() != min.x() || snapshot.minY() != min.y()
                || snapshot.minZ() != min.z() || snapshot.maxX() != max.x()
                || snapshot.maxY() != max.y() || snapshot.maxZ() != max.z()) {
            return ValidationResult.failure("snapshot bounds do not match the arena region");
        }

        // maxY is inclusive; the world's max height is exclusive.
        if (snapshot.minY() < world.minY() || snapshot.maxY() >= world.maxYExclusive()) {
            return ValidationResult.failure("snapshot Y span [" + snapshot.minY() + ", "
                    + snapshot.maxY() + "] is outside the world build height ["
                    + world.minY() + ", " + (world.maxYExclusive() - 1) + "]");
        }

        int minChunkX = Math.floorDiv(snapshot.minX(), ArenaSnapshot.CHUNK_SIZE);
        int maxChunkX = Math.floorDiv(snapshot.maxX(), ArenaSnapshot.CHUNK_SIZE);
        int minChunkZ = Math.floorDiv(snapshot.minZ(), ArenaSnapshot.CHUNK_SIZE);
        int maxChunkZ = Math.floorDiv(snapshot.maxZ(), ArenaSnapshot.CHUNK_SIZE);
        long expectedChunks = (long) (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1);
        if (snapshot.chunkPositions().size() != expectedChunks) {
            return ValidationResult.failure("snapshot chunk coverage is incomplete: expected "
                    + expectedChunks + " chunks, got " + snapshot.chunkPositions().size());
        }
        for (ChunkPos pos : snapshot.chunkPositions()) {
            if (pos.x() < minChunkX || pos.x() > maxChunkX || pos.z() < minChunkZ || pos.z() > maxChunkZ) {
                return ValidationResult.failure("snapshot chunk " + pos + " is outside the expected grid");
            }
        }
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                ChunkCells cells = snapshot.chunkCellsView(pos);
                int expected = snapshot.cellsInChunk(pos);
                if (cells == null || cells.size() != expected) {
                    return ValidationResult.failure("missing or incomplete snapshot chunk " + pos
                            + ": expected " + expected + " cells, got "
                            + (cells == null ? "none" : cells.size()));
                }
            }
        }

        int paletteSize = snapshot.palette().size();
        for (ChunkPos pos : snapshot.chunkPositions()) {
            ChunkCells cells = snapshot.chunkCellsView(pos);
            for (int cell = 0; cell < cells.size(); cell++) {
                int index = cells.get(cell);
                if (index < 0 || index >= paletteSize) {
                    return ValidationResult.failure("palette index " + index + " out of range at " + pos);
                }
            }
        }

        if (paletteParses != null) {
            for (String state : snapshot.palette()) {
                try {
                    if (!Boolean.TRUE.equals(paletteParses.apply(state))) {
                        return ValidationResult.failure("unparseable palette entry: " + state);
                    }
                } catch (RuntimeException e) {
                    return ValidationResult.failure("unparseable palette entry: " + state);
                }
            }
        }
        return ValidationResult.success();
    }
}
