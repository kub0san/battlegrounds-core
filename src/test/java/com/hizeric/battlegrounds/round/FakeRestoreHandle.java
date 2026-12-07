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
    public boolean throwOnBegin;
    public boolean throwOnStep;

    @Override
    public boolean beginRestore(ArenaRegion region, String mapId, ArenaSnapshot snapshot) {
        if (throwOnBegin) throw new IllegalStateException("boom");
        beginCount++;
        restoring = true;
        failed = false;
        progress = 0;
        return true;
    }

    @Override
    public boolean restoreStep() {
        if (throwOnStep) throw new IllegalStateException("boom");
        if (!restoring) return true;
        progress = 100;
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
    public int progressPercent() {
        return progress;
    }

    @Override
    public void cancel() {
        restoring = false;
    }

    public void finish(boolean failed) {
        this.failed = failed;
        this.restoring = false;
        if (!failed) progress = 100;
    }

    public int beginCount() {
        return beginCount;
    }
}
