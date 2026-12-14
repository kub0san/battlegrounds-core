package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;

/**
 * The control surface a round uses to drive one arena reconcile. Implemented by
 * {@link ArenaRestoreEngine}; kept narrow so round orchestration can be tested with a fake.
 */
public interface RestoreHandle {

    boolean beginRestore(ArenaRegion region, String mapId, ArenaSnapshot snapshot);

    /** Processes one tick of work. @return true when the restore reached a terminal state. */
    boolean restoreStep();

    boolean isRestoring();

    /** True when the last restore failed or could not be verified. */
    boolean restoreFailed();

    /** True only when the last restore finished with an explicit verified success. */
    default boolean restoreSucceeded() {
        RestoreResult result = lastResult();
        return result != null && result.success();
    }

    /** 0..100 progress; only a verified restore ever reports 100. */
    int progressPercent();

    void cancel();

    /** Details of the most recent finished restore, or null when none finished yet. */
    default RestoreResult lastResult() {
        return null;
    }
}
