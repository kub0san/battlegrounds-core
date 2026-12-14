package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotValidator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Objects;
import java.util.UUID;

/**
 * Cached answer to "can the active map accept players?", plus the reason when it cannot.
 *
 * <p>Validation is cheap now (the snapshot constructor already guarantees structural soundness and
 * {@link ArenaSnapshotStore} caches the decoded snapshot), but it still parses every palette
 * state, so the result is cached against the map id, region identity and the snapshot file's
 * size and modification time. A re-capture, a region edit or an external file change therefore
 * invalidates the cache on its own; {@link #invalidate()} and {@link #refresh()} remain for code
 * that wants to force it. Main thread only.</p>
 *
 * <p>Separately from snapshot validity, {@link #needsRestore()} reports whether the arena world
 * may differ from its snapshot (a round ran, a restore failed, or the server stopped
 * mid-round). The round layer should restore before accepting players whenever it is true.</p>
 */
public class ArenaStatus {

    private final ArenaStore maps;
    private final ArenaSnapshotStore snapshots;
    private final ArenaIntegrity integrity;
    private Key cachedKey;
    private ArenaReadiness cached = ArenaReadiness.UNCONFIGURED;
    private String reason = "no arena configured";

    private record Key(String mapId, UUID worldId, BlockPosition min, BlockPosition max, Location spawn,
                       long snapshotSize, long snapshotModified) {
    }

    public ArenaStatus(ArenaStore maps, ArenaSnapshotStore snapshots) {
        this(maps, snapshots, null);
    }

    public ArenaStatus(ArenaStore maps, ArenaSnapshotStore snapshots, ArenaIntegrity integrity) {
        this.maps = Objects.requireNonNull(maps, "maps");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.integrity = integrity;
    }

    public ArenaReadiness readiness() {
        ArenaMap map = maps.activeMap();
        if (map == null || map.region() == null) return unconfigured();
        Key key = key(map);
        if (!key.equals(cachedKey)) return refresh();
        return cached;
    }

    /** Why the last readiness result is what it is; useful for admin output and logs. */
    public String reason() {
        readiness();
        return reason;
    }

    /** True when the active arena may differ from its snapshot and must be restored first. */
    public boolean needsRestore() {
        ArenaMap map = maps.activeMap();
        return integrity != null && map != null && integrity.needsRestore(map.id());
    }

    public ArenaIntegrity.State integrityState() {
        ArenaMap map = maps.activeMap();
        if (integrity == null || map == null) return ArenaIntegrity.State.CLEAN;
        return integrity.state(map.id());
    }

    /** Records the active map's integrity marker; no-op without an integrity store. */
    public void markIntegrity(ArenaIntegrity.State state) {
        ArenaMap map = maps.activeMap();
        if (integrity != null && map != null) integrity.mark(map.id(), state);
    }

    /** Recomputes and caches readiness now. */
    public ArenaReadiness refresh() {
        ArenaMap map = maps.activeMap();
        if (map == null || map.region() == null) return unconfigured();
        ArenaRegion region = map.region();
        World world = region.world();
        if (world == null) {
            // A not-yet-loaded world is temporary: caching INVALID would strand the arena until a reload.
            cachedKey = null;
            return result(ArenaReadiness.INVALID, "arena world is not loaded");
        }
        cachedKey = key(map);

        ArenaSnapshot snapshot;
        try {
            snapshot = snapshots.load(map.id());
        } catch (IOException | RuntimeException e) {
            return result(ArenaReadiness.INVALID, "snapshot unreadable: " + e.getMessage());
        }
        if (snapshot == null) return result(ArenaReadiness.NEEDS_SNAPSHOT, "no snapshot captured yet");

        ArenaSnapshotValidator.WorldInfo info = new ArenaSnapshotValidator.WorldInfo(
                world.getUID(), world.getName(), world.getMinHeight(), world.getMaxHeight());
        ArenaSnapshotValidator.ValidationResult validation = ArenaSnapshotValidator.validate(
                map.id(), snapshot, region.min(), region.max(), info, state -> {
                    try {
                        Bukkit.createBlockData(state);
                        return true;
                    } catch (IllegalArgumentException e) {
                        return false;
                    }
                });
        if (!validation.valid()) return result(ArenaReadiness.INVALID, validation.reason());

        // A deploy point in another world would start a round that cannot accept players.
        Location spawn = map.spawn();
        if (spawn == null) return result(ArenaReadiness.INVALID, "no deploy spawn set");
        if (spawn.getWorld() == null
                || (region.worldId() != null && !region.worldId().equals(spawn.getWorld().getUID()))) {
            return result(ArenaReadiness.INVALID, "deploy spawn is not in the arena world");
        }
        // Outside the footprint would drop deploying players outside the arena.
        if (!region.contains(spawn)) {
            return result(ArenaReadiness.INVALID, "deploy spawn is not inside the arena region");
        }
        return result(ArenaReadiness.READY, "ready");
    }

    public void invalidate() {
        cachedKey = null;
        cached = ArenaReadiness.UNCONFIGURED;
        reason = "not evaluated yet";
    }

    private ArenaReadiness unconfigured() {
        cachedKey = null;
        return result(ArenaReadiness.UNCONFIGURED, "no arena configured");
    }

    private ArenaReadiness result(ArenaReadiness readiness, String why) {
        reason = why;
        return cached = readiness;
    }

    private Key key(ArenaMap map) {
        ArenaRegion region = map.region();
        long size = -1L;
        long modified = -1L;
        try {
            java.nio.file.Path file = snapshots.snapshotPath(map.id());
            if (Files.isRegularFile(file)) {
                size = Files.size(file);
                modified = Files.getLastModifiedTime(file).toMillis();
            }
        } catch (IOException | RuntimeException ignored) {
            // an unreadable file shows up as size -1 and fails properly in refresh()
        }
        return new Key(map.id(), region.worldId(), region.min(), region.max(), map.spawn(), size, modified);
    }
}
