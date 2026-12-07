package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.Policy;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.TicketLedger;
import com.hizeric.battlegrounds.arena.restore.ArenaRestoreEngine.BlockWriter;
import com.hizeric.battlegrounds.arena.restore.ArenaRestoreEngine.ChunkLoader;
import com.hizeric.battlegrounds.arena.restore.ArenaRestoreEngine.Deps;
import com.hizeric.battlegrounds.arena.restore.ArenaRestoreEngine.MainRunner;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.util.BlockKey;
import org.bukkit.Chunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaRestoreEngineTest {

    private ServerMock server;
    private WorldMock world;
    private final Map<Long, String> states = new HashMap<>();
    private final List<Long> writes = new ArrayList<>();
    private final List<String> ticketEvents = new ArrayList<>();

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("arena");
        states.clear();
        writes.clear();
        ticketEvents.clear();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void cleanArenaReconcilesAndWritesNothing() {
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run);
        states.put(BlockKey.pack(0, 60, 0), "minecraft:air");

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air")));
        assertTrue(runToCompletion(engine));

        assertTrue(writes.isEmpty());
        assertEquals(100, engine.progressPercent());
        assertFalse(engine.restoreFailed());
    }

    @Test
    void restoresAChangedCell() {
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run);
        states.put(BlockKey.pack(0, 60, 0), "minecraft:dirt");

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:stone")));
        assertTrue(runToCompletion(engine));

        assertEquals(List.of(BlockKey.pack(0, 60, 0)), writes);
        assertEquals("minecraft:stone", states.get(BlockKey.pack(0, 60, 0)));
    }

    @Test
    void erasesAPlayerBlockWhenTheSnapshotIsAir() {
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run);
        states.put(BlockKey.pack(0, 60, 0), "minecraft:stone");

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air")));
        assertTrue(runToCompletion(engine));

        assertEquals("minecraft:air", states.get(BlockKey.pack(0, 60, 0)));
    }

    @Test
    void unreadableCellFailsTheRestore() {
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run);
        engine.stateReader(SectionStateReader.forProbe((chunk, x, y, z) -> null));

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air")));
        assertTrue(runToCompletion(engine));

        assertTrue(engine.restoreFailed());
        assertTrue(engine.progressPercent() < 100);
    }

    @Test
    void staleCallbackAfterCancelCannotWrite() {
        QueueingMainRunner runner = new QueueingMainRunner();
        CompletableFuture<Chunk> load = new CompletableFuture<>();
        ArenaRestoreEngine engine = engine((w, cx, cz) -> load, runner);

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:stone")));
        engine.restoreStep(); // dispatch the load; the callback will be queued

        engine.cancel();
        load.complete(world.getChunkAt(0, 0));
        runner.drain();

        assertTrue(writes.isEmpty());
        assertTrue(ticketEvents.contains("-arena/0/0"));
    }

    @Test
    void chunkLoadFailuresAreRetriedThenFailTheRestore() {
        ArenaRestoreEngine engine = engine(
                (w, cx, cz) -> CompletableFuture.failedFuture(new IllegalStateException("nope")),
                Runnable::run);

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air")));
        assertTrue(runToCompletion(engine));

        assertTrue(engine.restoreFailed());
        assertEquals(3, engine.loadFailures());
    }

    @Test
    void writeFailureFailsTheRestore() {
        BlockWriter throwing = (w, chunk, packed, state, physics) -> {
            throw new IllegalStateException("write boom");
        };
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run, throwing,
                new TicketLedger<>(k -> ticketEvents.add("+" + k), k -> ticketEvents.add("-" + k)));
        states.put(BlockKey.pack(0, 60, 0), "minecraft:dirt");

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:stone")));
        assertTrue(runToCompletion(engine));

        assertTrue(engine.restoreFailed());
        assertTrue(ticketEvents.contains("-arena/0/0"));
    }

    @Test
    void verificationMismatchesAreRepairedUntilTheLimit() {
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run);
        engine.stateReader(SectionStateReader.forProbe((chunk, x, y, z) -> "minecraft:dirt"));

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:stone")));
        assertTrue(runToCompletion(engine));

        assertTrue(engine.restoreFailed());
        assertEquals(3, engine.repairPasses());
    }

    @Test
    void schedulerHandoffRejectionIsRetriedThenFails() {
        MainRunner rejecting = task -> {
            throw new IllegalStateException("scheduler down");
        };
        ArenaRestoreEngine engine = engine(completedLoader(), rejecting);

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air")));
        assertTrue(runToCompletion(engine));

        assertTrue(engine.restoreFailed());
    }

    @Test
    void ticketReleaseFailurePreventsSuccess() {
        TicketLedger<String> failingRelease = new TicketLedger<>(k -> ticketEvents.add("+" + k), k -> {
            throw new IllegalStateException("release boom");
        });
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run,
                (w, chunk, packed, state, physics) -> states.put(packed, state), failingRelease);

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air")));
        assertTrue(runToCompletion(engine));

        assertTrue(engine.restoreFailed());
        assertTrue(engine.progressPercent() < 100);
        assertEquals(1, engine.ticketReleaseFailures());
    }

    @Test
    void callbackFromAnOlderRestoreCannotAffectANewerOne() {
        QueueingMainRunner runner = new QueueingMainRunner();
        CompletableFuture<Chunk> firstLoad = new CompletableFuture<>();
        CompletableFuture<Chunk> secondLoad = new CompletableFuture<>();
        List<CompletableFuture<Chunk>> loads = List.of(firstLoad, secondLoad);
        java.util.concurrent.atomic.AtomicInteger index = new java.util.concurrent.atomic.AtomicInteger();
        ArenaRestoreEngine engine = engine((w, cx, cz) -> loads.get(index.getAndIncrement()), runner);

        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:stone")));
        engine.restoreStep(); // dispatch restore A
        assertTrue(engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air")));
        engine.restoreStep(); // dispatch restore B

        firstLoad.complete(world.getChunkAt(0, 0)); // A's callback is stale
        runner.drain();
        assertTrue(writes.isEmpty()); // A would have written stone
        assertFalse(engine.restoreFailed());

        secondLoad.complete(world.getChunkAt(0, 0));
        runner.drain();
        assertTrue(runToCompletion(engine));
        assertTrue(writes.isEmpty());
    }

    @Test
    void beginRestoreRejectsAMismatchedRegion() {
        ArenaRestoreEngine engine = engine(completedLoader(), Runnable::run);
        ArenaRegion other = new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 60, 0), new BlockPosition(5, 60, 5));

        assertFalse(engine.beginRestore(other, "default", oneCellSnapshot("minecraft:air")));
        assertTrue(engine.restoreFailed());
    }

    // ------------------------------------------------------------------ harness

    private ArenaRestoreEngine engine(ChunkLoader loader, MainRunner runner) {
        return engine(loader, runner,
                (w, chunk, packed, state, physics) -> {
                    writes.add(packed);
                    states.put(packed, state);
                },
                new TicketLedger<>(k -> ticketEvents.add("+" + k), k -> ticketEvents.add("-" + k)));
    }

    private ArenaRestoreEngine engine(ChunkLoader loader, MainRunner runner,
                                      BlockWriter writer, TicketLedger<String> tickets) {
        Deps deps = new Deps(loader, runner, writer,
                () -> new Policy(50, 10_000, 8), tickets, world);
        ArenaRestoreEngine engine = new ArenaRestoreEngine(deps, Logger.getLogger("test"), System::nanoTime);
        engine.stateReader(SectionStateReader.forProbe(
                (chunk, x, y, z) -> states.getOrDefault(BlockKey.pack(x, y, z), "minecraft:air")));
        return engine;
    }

    private ChunkLoader completedLoader() {
        return (w, cx, cz) -> CompletableFuture.completedFuture(w.getChunkAt(cx, cz));
    }

    private ArenaRegion region() {
        return new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(0, 60, 0), new BlockPosition(0, 60, 0));
    }

    private ArenaSnapshot oneCellSnapshot(String state) {
        return new ArenaSnapshot("default", world.getUID().toString(), 0, 60, 0, 0, 60, 0, 1L,
                List.of("minecraft:air", state),
                Map.of(new ChunkPos(0, 0), new int[]{1}));
    }

    private static boolean runToCompletion(ArenaRestoreEngine engine) {
        for (int i = 0; i < 10_000 && engine.isRestoring(); i++) engine.restoreStep();
        return !engine.isRestoring();
    }

    private static final class QueueingMainRunner implements MainRunner {
        private final List<Runnable> tasks = new ArrayList<>();

        @Override
        public void run(Runnable task) {
            tasks.add(task);
        }

        void drain() {
            while (!tasks.isEmpty()) tasks.remove(0).run();
        }
    }
}
