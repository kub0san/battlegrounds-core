package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.arena.snapshot.SnapshotDiff;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Two-step capture: {@link #stage} reads the arena into a candidate and shows what would change;
 * {@link #confirm} makes it the baseline, {@link #cancel} or the timeout throws it away. The live
 * baseline is never replaced without an explicit confirm.
 *
 * <p>Confirming never changes the arena's integrity state. If the arena changed after staging, it is
 * already marked dirty and still needs a restore; if it did not, it was CLEAN and stays CLEAN.</p>
 *
 * <p>Refuses to stage while the arena is not CLEAN, or while players are inside the footprint, unless
 * the caller forces it: either condition would make the candidate something other than the designed
 * arena.</p>
 */
public final class ArenaCaptureService {

    public record Pending(String mapId, ArenaSnapshot candidate, SnapshotDiff.Report report,
                          String comparisonNote, long expiresAtMillis, ArenaRegion region) {
    }

    private final ArenaSnapshotStore store;
    private final ArenaIntegrity integrity;
    private final long timeoutMillis;
    private final Map<String, Pending> pending = new HashMap<>();

    public ArenaCaptureService(ArenaSnapshotStore store, ArenaIntegrity integrity, long timeoutMillis) {
        this.store = store;
        this.integrity = integrity;
        this.timeoutMillis = timeoutMillis;
    }

    public Pending stage(String mapId, ArenaRegion region, boolean force) throws IOException {
        expire();
        String id = ArenaIntegrity.key(mapId);
        ArenaIntegrity.State state = integrity.state(id);
        if (!force && state != ArenaIntegrity.State.CLEAN) {
            throw new IllegalStateException("the arena is " + state + ", not CLEAN; restore it first, or force the capture");
        }
        int inside = playersInside(region);
        if (!force && inside > 0) {
            throw new IllegalStateException(inside + " player(s) are inside the arena; evacuate them first, or force the capture");
        }
        ArenaSnapshot candidate = store.snapshotRegion(id, region);
        ArenaSnapshot baseline;
        String unreadable = null;
        try {
            baseline = store.load(id);
        } catch (IOException e) {
            baseline = null;
            unreadable = e.getMessage();
        }
        SnapshotDiff.Report report = null;
        String note;
        if (unreadable != null) {
            note = "the current baseline is unreadable (" + unreadable + "); this capture would replace it";
        } else if (baseline == null) {
            note = "no baseline yet: this capture will be the first";
        } else if (!sameBounds(baseline, candidate)) {
            note = "the region bounds changed, so block-by-block comparison is not possible";
        } else {
            report = SnapshotDiff.compare(baseline, candidate, 8);
            note = report.identical() ? "identical to the current baseline" : "compared with the current baseline";
        }
        store.stage(id, candidate);
        Pending entry = new Pending(id, candidate, report, note,
                System.currentTimeMillis() + timeoutMillis, region);
        pending.put(id, entry);
        return entry;
    }

    /** Promotes the staged candidate to the baseline. The integrity state is left exactly as it is. */
    public void confirm(String mapId) throws IOException {
        expire();
        String id = ArenaIntegrity.key(mapId);
        Pending entry = pending.get(id);
        if (entry == null) throw new IllegalStateException("nothing is staged for map '" + id + "' (or it expired)");
        // Keep the pending entry until the promote succeeds: a failed promote must stay confirmable.
        store.promoteStaged(id);
        pending.remove(id);
        // Mirror the direct capture path: bless the captured furniture, then clear round leftovers.
        // Doing it after the promote means a cancelled or failed capture has no arena side effects.
        EntitySweeper.tagFurniture(entry.region());
        EntitySweeper.sweep(entry.region());
    }

    public void cancel(String mapId) throws IOException {
        String id = ArenaIntegrity.key(mapId);
        pending.remove(id);
        store.discardStaged(id);
    }

    public Pending pending(String mapId) {
        expire();
        return pending.get(ArenaIntegrity.key(mapId));
    }

    /** Drops staged candidates whose confirmation window has passed. */
    public void expire() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Pending>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Pending> entry = it.next();
            if (entry.getValue().expiresAtMillis() > now) continue;
            it.remove();
            try {
                store.discardStaged(entry.getKey());
            } catch (IOException ignored) {
                // a leftover stage is harmless: it is replaced by the next stage and never auto-promoted
            }
        }
    }

    private static boolean sameBounds(ArenaSnapshot a, ArenaSnapshot b) {
        return a.minX() == b.minX() && a.minY() == b.minY() && a.minZ() == b.minZ()
                && a.maxX() == b.maxX() && a.maxY() == b.maxY() && a.maxZ() == b.maxZ();
    }

    private static int playersInside(ArenaRegion region) {
        int count = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (region.containsHorizontal(player.getLocation())) count++;
        }
        return count;
    }
}
