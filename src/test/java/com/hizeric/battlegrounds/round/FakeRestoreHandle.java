package com.hizeric.battlegrounds.round;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.restore.RestoreHandle;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;

/** Controllable fake restore for round-orchestration tests. */
public final class FakeRestoreHandle implements RestoreHandle {

    private int beginCount;
    private boolean restoring;
    private boolean failed;
    private int progress;
    private boolean succeeded;
    public boolean throwOnBegin;
    public boolean throwOnStep;
    /** When true, restoreStep never finishes and progress never moves (hung future/watchdog test). */
    public boolean hang;

    @Override
    public boolean beginRestore(ArenaRegion region, String mapId, ArenaSnapshot snapshot) {
        if (throwOnBegin) throw new IllegalStateException("boom");
        beginCount++;
        restoring = true;
        failed = false;
        succeeded = false;
        hang = false;
        progress = 0;
        return true;
    }

    @Override
    public boolean restoreStep() {
        if (throwOnStep) throw new IllegalStateException("boom");
        if (!restoring) return true;
        if (hang) return false;
        progress = 100;
        succeeded = true;
        restoring = false;
        return true;
    }

    @Override
    public boolean isRestoring() {
        return restoring;
    }

    @Override
    public boolean restoreFailed() {
        return failed;
    }

    @Override
    public boolean restoreSucceeded() {
        return succeeded;
    }

    @Override
    public int progressPercent() {
        return progress;
    }

    @Override
    public void cancel() {
        restoring = false;
        succeeded = false;
    }

    /** Terminal without ever running (IDLE): not restoring, not succeeded. */
    public void goIdle() {
        restoring = false;
        succeeded = false;
    }

    public void finish(boolean failed) {
        this.failed = failed;
        this.succeeded = !failed;
        this.restoring = false;
        if (!failed) progress = 100;
    }

    public int beginCount() {
        return beginCount;
    }
}
