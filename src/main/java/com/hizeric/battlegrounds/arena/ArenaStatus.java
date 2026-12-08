package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotValidator;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.io.IOException;
import java.util.Objects;

/**
 * Cached answer to "can the active map accept players?".
 *
 * <p>Validation walks the whole snapshot, so it is not run on every join: the result is cached
 * against the map id and region identity. Any code that changes the region or writes a snapshot
 * must call {@link #invalidate()} (or {@link #refresh()}) afterwards. Main thread only.</p>
 */
public class ArenaStatus {

    private final ArenaStore maps;
    private final ArenaSnapshotStore snapshots;
    private Key cachedKey;
    private ArenaReadiness cached = ArenaReadiness.UNCONFIGURED;

    private record Key(String mapId, java.util.UUID worldId, BlockPosition min, BlockPosition max,
                       String spawnWorld, double spawnX, double spawnY, double spawnZ,
                       float spawnYaw, float spawnPitch) {
    }

    public ArenaStatus(ArenaStore maps, ArenaSnapshotStore snapshots) {
        this.maps = Objects.requireNonNull(maps, "maps");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
    }

    public ArenaReadiness readiness() {
        ArenaMap map = maps.activeMap();
        if (map == null || map.region() == null) return ArenaReadiness.UNCONFIGURED;
        Key key = key(map);
        if (!key.equals(cachedKey)) return refresh();
        return cached;
    }

    /** Recomputes and caches readiness now. */
    public ArenaReadiness refresh() {
        ArenaMap map = maps.activeMap();
        if (map == null || map.region() == null) {
            cachedKey = null;
            return cached = ArenaReadiness.UNCONFIGURED;
        }
        ArenaRegion region = map.region();
        cachedKey = key(map);
        World world = region.world();
        if (world == null) return cached = ArenaReadiness.INVALID;

        ArenaSnapshot snapshot;
        try {
            snapshot = snapshots.load(map.id());
        } catch (IOException e) {
            return cached = ArenaReadiness.INVALID;
        }
        if (snapshot == null) return cached = ArenaReadiness.NEEDS_SNAPSHOT;

        ArenaSnapshotValidator.WorldInfo info = new ArenaSnapshotValidator.WorldInfo(
                world.getUID(), world.getName(), world.getMinHeight(), world.getMaxHeight());
        ArenaSnapshotValidator.ValidationResult result = ArenaSnapshotValidator.validate(
                map.id(), snapshot, region, info, state -> {
                    try {
                        Bukkit.createBlockData(state);
                        return true;
                    } catch (IllegalArgumentException e) {
                        return false;
                    }
                });
        if (!result.valid()) return cached = ArenaReadiness.INVALID;

        // A deploy point in another world, or outside the footprint, would start a round that
        // cannot accept players (or drops them out of the arena).
        org.bukkit.Location spawn = map.spawn();
        if (spawn == null || spawn.getWorld() == null
                || (region.worldId() != null && !region.worldId().equals(spawn.getWorld().getUID()))
                || !region.contains(spawn)) {
            return cached = ArenaReadiness.INVALID;
        }
        return cached = ArenaReadiness.READY;
    }

    public void invalidate() {
        cachedKey = null;
        cached = ArenaReadiness.UNCONFIGURED;
    }

    private static Key key(ArenaMap map) {
        ArenaRegion region = map.region();
        org.bukkit.Location spawn = map.spawn();
        return new Key(map.id(), region.worldId(), region.min(), region.max(),
                spawn == null || spawn.getWorld() == null ? null : spawn.getWorld().getName(),
                spawn == null ? 0 : spawn.getX(), spawn == null ? 0 : spawn.getY(),
                spawn == null ? 0 : spawn.getZ(), spawn == null ? 0 : spawn.getYaw(),
                spawn == null ? 0 : spawn.getPitch());
    }
}
