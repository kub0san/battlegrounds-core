package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaRestoreQueueTest {

    @Test
    void cursorOnlyAdvancesForDoneCells() {
        ArenaRestoreQueue queue = new ArenaRestoreQueue();
        ChunkPos pos = new ChunkPos(0, 0);
        queue.enqueue(pos, List.of(1L, 2L, 3L));

        assertEquals(List.of(1L, 2L, 3L), queue.next(10, Set.of()).writes());
        queue.advance(pos, 2);
        assertEquals(List.of(3L), queue.next(10, Set.of()).writes());
        queue.advance(pos, 1);

        assertNull(queue.next(10, Set.of()));
        assertEquals(ArenaRestoreQueue.Phase.VERIFY, queue.phaseOf(pos));
    }

    @Test
    void busyChunksAreNotDispatched() {
        ArenaRestoreQueue queue = new ArenaRestoreQueue();
        ChunkPos pos = new ChunkPos(0, 0);
        queue.enqueue(pos, List.of(1L));

        assertNull(queue.next(10, Set.of(pos)));
        assertTrue(queue.hasDispatchable(Set.of()));
    }

    @Test
    void progressCountsCompletedChunksOnlyAndFailureCapsBelowHundred() {
        ArenaRestoreQueue queue = new ArenaRestoreQueue();
        ChunkPos pos = new ChunkPos(0, 0);
        queue.enqueue(pos, List.of(1L, 2L));

        assertEquals(0, queue.progressPercent());
        queue.advance(pos, 2);
        queue.recordChunkDone(pos);
        assertEquals(100, queue.progressPercent());
        assertTrue(queue.allChunksComplete());

        queue.fail();
        assertEquals(99, queue.progressPercent());
    }
}
