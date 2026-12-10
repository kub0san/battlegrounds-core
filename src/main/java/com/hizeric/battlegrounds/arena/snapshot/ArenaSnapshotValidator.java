package com.hizeric.battlegrounds.arena.snapshot;

import com.hizeric.battlegrounds.arena.BlockPosition;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Fail-closed preflight for a snapshot, run before any arena world write. Pure: the caller passes
 * the region bounds and world identity as plain values.
 *
 * <p>Structural guarantees (full chunk coverage, in-range palette indices, cell counts) are enforced
 * by the {@link ArenaSnapshot} constructor, so this only checks what depends on the live world and
 * the configured region: identity, bounds, height limits, and that every palette state parses.</p>
 */
public final class ArenaSnapshotValidator {

    /** World identity and height limits. {@code maxYExclusive} is the world's max build height. */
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

    /**
     * @param regionMin     configured region minimum (inclusive)
     * @param regionMax     configured region maximum (inclusive)
     * @param worldId       live world UUID, compared exactly
     * @param paletteParses returns true when a palette state parses on this server
     */
    public static ValidationResult validate(String requestedMapId, ArenaSnapshot snapshot,
                                            BlockPosition regionMin, BlockPosition regionMax,
                                            WorldInfo world, Predicate<String> paletteParses) {
        if (snapshot == null) return ValidationResult.failure("arena snapshot is null");
        if (regionMin == null || regionMax == null) return ValidationResult.failure("arena region is null");
        if (!Objects.equals(requestedMapId, snapshot.mapId())) {
            return ValidationResult.failure("map id mismatch: requested " + requestedMapId
                    + ", snapshot " + snapshot.mapId());
        }
        if (world == null || world.id() == null) return ValidationResult.failure("arena world is null");
        if (!Objects.equals(snapshot.worldId(), world.id().toString())) {
            return ValidationResult.failure("world mismatch: snapshot " + snapshot.worldId()
                    + ", world " + world.name() + "/" + world.id());
        }
        if (snapshot.minX() != regionMin.x() || snapshot.minY() != regionMin.y()
                || snapshot.minZ() != regionMin.z() || snapshot.maxX() != regionMax.x()
                || snapshot.maxY() != regionMax.y() || snapshot.maxZ() != regionMax.z()) {
            return ValidationResult.failure("snapshot bounds do not match the arena region");
        }
        if (snapshot.minY() < world.minY() || snapshot.maxY() >= world.maxYExclusive()) {
            return ValidationResult.failure("snapshot Y span [" + snapshot.minY() + ", "
                    + snapshot.maxY() + "] is outside the world build height ["
                    + world.minY() + ", " + (world.maxYExclusive() - 1) + "]");
        }
        if (paletteParses != null) {
            for (String state : snapshot.palette()) {
                boolean ok;
                try {
                    ok = paletteParses.test(state);
                } catch (RuntimeException e) {
                    ok = false;
                }
                if (!ok) return ValidationResult.failure("unparseable palette entry: " + state);
            }
        }
        return ValidationResult.success();
    }
}
