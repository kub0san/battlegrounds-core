package com.hizeric.battlegrounds.arena.restore;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaChunkWorkTest {

    @Test
    void timeBudgetStopsWork() {
        long[] now = {0};
        ArenaChunkWork.WorkBudget budget = new ArenaChunkWork.WorkBudget(10, 1000, 8, () -> now[0]);
        budget.beginTick();
        assertTrue(budget.canContinue());
        now[0] = 11_000_000L;
        assertFalse(budget.canContinue());
    }

    @Test
    void blockAndChunkCapsAreIndependent() {
        ArenaChunkWork.WorkBudget budget = new ArenaChunkWork.WorkBudget(50, 2, 1, System::nanoTime);
        budget.beginTick();
        assertTrue(budget.canWriteBlock());
        budget.recordBlock();
        assertTrue(budget.canWriteBlock());
        budget.recordBlock();
        assertFalse(budget.canWriteBlock());
        assertTrue(budget.canStartChunk());
        budget.recordChunk();
        assertFalse(budget.canStartChunk());
    }

    @Test
    void ticketLedgerReleasedOnlyAfterLastLease() {
        List<String> events = new ArrayList<>();
        ArenaChunkWork.TicketLedger<String> ledger = new ArenaChunkWork.TicketLedger<>(
                k -> events.add("+" + k), k -> events.add("-" + k));
        ArenaChunkWork.TicketLedger.Lease first = ledger.acquire("chunk");
        ArenaChunkWork.TicketLedger.Lease second = ledger.acquire("chunk");

        first.close();
        first.close();

        assertEquals(List.of("+chunk"), events);
        assertTrue(ledger.holds("chunk"));
        second.close();
        assertEquals(List.of("+chunk", "-chunk"), events);
        assertEquals(0, ledger.heldCount());
    }

    @Test
    void failedReleaseStaysTrackedForRetry() {
        boolean[] fail = {true};
        ArenaChunkWork.TicketLedger<String> ledger = new ArenaChunkWork.TicketLedger<>(k -> { }, k -> {
            if (fail[0]) throw new IllegalStateException("boom");
        });
        ledger.acquire("chunk");

        assertEquals(List.of("chunk"), ledger.releaseAll());
        assertEquals(1, ledger.heldCount());

        fail[0] = false;
        assertEquals(List.of(), ledger.releaseAll());
        assertEquals(0, ledger.heldCount());
    }
}
