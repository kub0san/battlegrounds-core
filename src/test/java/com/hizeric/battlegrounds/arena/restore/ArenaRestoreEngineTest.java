package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.ArenaConfig;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.restore.blockentity.BlockEntityHandler;
import com.hizeric.battlegrounds.arena.restore.blockentity.BlockEntityRegistry;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.ChunkMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Engine-level behavior through a real MockBukkit world: lifecycle hygiene, retry backoff,
 * cancellation during in-flight work, NMS section writes and non-convergence.
 *
 * <p>Integrity marking is deliberately not asserted here: when the marker flips to CLEAN is owned
 * by the round lifecycle, not the engine.</p>
 */
class ArenaRestoreEngineTest {

    private ServerMock server;
    private WorldMock world;
    private Plugin plugin;
    private AtomicReference<ArenaConfig> config;
    private ArenaRestoreEngine engine;
    private Object originalSpecialMaterials;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        server = MockBukkit.mock();
        world = new TestWorld();
        world.setName("arena");
        server.addWorld(world);
        plugin = MockBukkit.createMockPlugin();
        config = new AtomicReference<>(ArenaConfig.defaults());
        engine = new ArenaRestoreEngine(plugin, config::get, BlockEntityRegistry.withDefaults(), null, null);
        // MockBukkit leaves Material.isBlock() unimplemented; pre-seed the table isSpecial computes
        // so worker scans do not hit it. Restored in tearDown.
        Field special = PaletteBlockData.class.getDeclaredField("specialMaterials");
        special.setAccessible(true);
        originalSpecialMaterials = special.get(null);
        special.set(null, new boolean[Material.values().length]);
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        if (engine != null) engine.shutdown();
        Field special = PaletteBlockData.class.getDeclaredField("specialMaterials");
        special.setAccessible(true);
        special.set(null, originalSpecialMaterials);
        MockBukkit.unmock();
    }

    // ------------------------------------------------------------------ lifecycle hygiene

    @Test
    void rejectedRestoreReleasesSnapshotAndPalette() throws Exception {
        ArenaSnapshot stale = staleSnapshot();
        setField(engine, "snapshot", stale);
        setField(engine, "palette", PaletteBlockData.parse(stale));

        assertFalse(engine.beginRestore(null, "m", null));

        assertNull(getField(engine, "snapshot"));
        assertNull(getField(engine, "palette"));
        assertTrue(engine.restoreFailed());
        assertFalse(engine.restoreSucceeded());
    }

    @Test
    void beginAfterInflightWorkZeroesCounters() throws Exception {
        setField(engine, "loading", 3);
        setField(engine, "scanning", 2);

        assertFalse(engine.beginRestore(null, "m", null));

        assertEquals(0, getField(engine, "loading"));
        assertEquals(0, getField(engine, "scanning"));
    }

    // ------------------------------------------------------------------ end to end

    @Test
    void multiChunkRestoreWritesSectionsThroughTheSectionWriter() throws IOException {
        ArenaRegion region = region(world, 0, 48, 0, 31, 63, 15);
        ArenaSnapshot snapshot = capture(world, region);
        world.getBlockAt(1, 48, 1).setType(Material.STONE);
        world.getBlockAt(17, 48, 1).setType(Material.STONE);
        FakeSectionWriter writer = new FakeSectionWriter();
        engine = newEngine(writer, BlockEntityRegistry.withDefaults());
        config.set(cfg(5, 3, 1, true));

        assertTrue(engine.beginRestore(region, "m", snapshot));
        assertTrue(finish(engine), () -> "restore did not finish: " + engine.lastResult());

        assertTrue(engine.restoreSucceeded(), engine.lastResult().toString());
        assertEquals(Material.GRASS_BLOCK, world.getBlockAt(1, 48, 1).getType());
        assertEquals(Material.GRASS_BLOCK, world.getBlockAt(17, 48, 1).getType());
        assertEquals(2, writer.sectionsWritten, "one section per chunk must go through the writer");
        assertEquals(2, writer.finishedChunks);
        assertEquals(2, engine.lastResult().nmsSections());
    }

    @Test
    void failedChunkLoadIsRetriedAndThenSucceeds() throws IOException {
        AtomicInteger loads = new AtomicInteger();
        WorldMock flaky = new TestWorld() {
            @Override
            public CompletableFuture<Chunk> getChunkAtAsync(int x, int z) {
                if (loads.getAndIncrement() == 0) {
                    return CompletableFuture.failedFuture(new IllegalStateException("load boom"));
                }
                return CompletableFuture.completedFuture(getChunkAt(x, z));
            }
        };
        server.addWorld(flaky);
        ArenaRegion region = region(flaky, 0, 60, 0, 1, 60, 1);
        ArenaSnapshot snapshot = capture(flaky, region);
        engine = newEngine(null, BlockEntityRegistry.withDefaults());

        assertTrue(engine.beginRestore(region, "m", snapshot));
        assertTrue(finish(engine), () -> "restore did not finish: " + engine.lastResult());

        assertTrue(engine.restoreSucceeded(), engine.lastResult().toString());
        assertEquals(1, engine.lastResult().loadRetries());
    }

    @Test
    void retryBackoffDoublesWithEachFailure() throws Exception {
        WorldMock alwaysFails = new TestWorld() {
            @Override
            public CompletableFuture<Chunk> getChunkAtAsync(int x, int z) {
                return CompletableFuture.failedFuture(new IllegalStateException("load boom"));
            }
        };
        server.addWorld(alwaysFails);
        ArenaRegion region = region(alwaysFails, 0, 60, 0, 1, 60, 1);
        ArenaSnapshot snapshot = capture(alwaysFails, region);
        config.set(cfg(5, 10, 512, false));
        engine = newEngine(null, BlockEntityRegistry.withDefaults());

        assertTrue(engine.beginRestore(region, "m", snapshot));
        engine.restoreStep(); // starts the first load
        engine.restoreStep(); // drains the failure
        assertEquals(1, retryFailures());
        assertEquals(8L, retryAtTick() - engineTick(), "first retry waits 2 << 2 ticks");

        long tickLimit = engineTick() + 64;
        while (retryFailures() < 2 && engineTick() < tickLimit) engine.restoreStep();
        assertEquals(2, retryFailures());
        assertEquals(32L, retryAtTick() - engineTick(), "second retry waits 2 << 4 ticks");
    }

    @Test
    void retryBudgetIsBounded() throws Exception {
        WorldMock alwaysFails = new TestWorld() {
            @Override
            public CompletableFuture<Chunk> getChunkAtAsync(int x, int z) {
                return CompletableFuture.failedFuture(new IllegalStateException("load boom"));
            }
        };
        server.addWorld(alwaysFails);
        ArenaRegion region = region(alwaysFails, 0, 60, 0, 1, 60, 1);
        ArenaSnapshot snapshot = capture(alwaysFails, region);
        ArenaConfig noRetries = new ArenaConfig(8, 4000, 4, 8, 12, 1, 5, 0, 512,
                true, true, false);
        config.set(noRetries);
        engine = newEngine(null, BlockEntityRegistry.withDefaults());

        assertTrue(engine.beginRestore(region, "m", snapshot));
        assertTrue(finish(engine), "a zero retry budget must fail instead of spinning");

        assertTrue(engine.restoreFailed());
        assertEquals(1, engine.lastResult().loadRetries());
    }

    @Test
    void cancelDuringInflightLoadLeavesTheEngineReusable() throws IOException {
        CompletableFuture<Chunk> pending = new CompletableFuture<>();
        AtomicBoolean hold = new AtomicBoolean(true);
        WorldMock held = new TestWorld() {
            @Override
            public CompletableFuture<Chunk> getChunkAtAsync(int x, int z) {
                if (hold.get()) return pending;
                return CompletableFuture.completedFuture(getChunkAt(x, z));
            }
        };
        server.addWorld(held);
        ArenaRegion region = region(held, 0, 60, 0, 1, 60, 1);
        ArenaSnapshot snapshot = capture(held, region);
        engine = newEngine(null, BlockEntityRegistry.withDefaults());

        assertTrue(engine.beginRestore(region, "m", snapshot));
        engine.restoreStep(); // load is in flight
        engine.cancel();
        assertEquals(RestoreResult.Outcome.CANCELLED, engine.lastResult().outcome());
        pending.complete(held.getChunkAt(0, 0)); // late result after the generation changed
        assertTrue(engine.restoreStep());

        hold.set(false);
        assertTrue(engine.beginRestore(region, "m", snapshot));
        assertTrue(finish(engine), () -> "engine did not recover: " + engine.lastResult());
        assertTrue(engine.restoreSucceeded(), engine.lastResult().toString());
    }

    @Test
    void blockEntityIssuesFailAStrictRestoreThatCannotConverge() throws IOException {
        BlockEntityRegistry neverMatching = neverMatchingRegistry();
        ArenaSnapshot snapshot = snapshotWithBlockEntity(neverMatching);
        config.set(cfg(1, 3, 512, true));
        engine = newEngine(null, neverMatching);

        assertTrue(engine.beginRestore(region(world, 0, 60, 0, 1, 60, 1), "m", snapshot));
        assertTrue(finish(engine), () -> "restore did not finish: " + engine.lastResult());

        assertTrue(engine.restoreFailed());
        assertEquals(1, engine.lastResult().blockEntityIssues());
        assertEquals(1, engine.lastResult().rounds());
    }

    @Test
    void blockEntityIssuesAreToleratedWhenStrictnessIsOff() throws IOException {
        BlockEntityRegistry neverMatching = neverMatchingRegistry();
        ArenaSnapshot snapshot = snapshotWithBlockEntity(neverMatching);
        config.set(new ArenaConfig(8, 4000, 4, 8, 12, 1, 1, 3, 512, true, true, false));
        engine = newEngine(null, neverMatching);

        assertTrue(engine.beginRestore(region(world, 0, 60, 0, 1, 60, 1), "m", snapshot));
        assertTrue(finish(engine), () -> "restore did not finish: " + engine.lastResult());

        assertTrue(engine.restoreSucceeded(), engine.lastResult().toString());
        assertEquals(1, engine.lastResult().blockEntityIssues());
    }

    // ------------------------------------------------------------------ helpers

    private ArenaRestoreEngine newEngine(SectionWriter writer, BlockEntityRegistry blockEntities) {
        return new ArenaRestoreEngine(plugin, config::get, blockEntities, null, writer);
    }

    private static ArenaConfig cfg(int maxRounds, int maxRetries, int nmsThreshold, boolean strict) {
        return new ArenaConfig(8, 4000, 4, 8, 12, 1, maxRounds, maxRetries, nmsThreshold,
                true, true, strict);
    }

    private static ArenaRegion region(World world, int minX, int minY, int minZ,
                                      int maxX, int maxY, int maxZ) {
        return new ArenaRegion(world.getUID(), world.getName(),
                new BlockPosition(minX, minY, minZ), new BlockPosition(maxX, maxY, maxZ));
    }

    private ArenaSnapshot capture(World from, ArenaRegion region) throws IOException {
        ArenaSnapshotStore store = new ArenaSnapshotStore(
                tempDir.resolve("store-" + System.nanoTime()), Logger.getLogger("test"));
        return store.snapshotRegion("m", region);
    }

    private boolean finish(ArenaRestoreEngine target) {
        for (int i = 0; i < 20_000; i++) {
            if (target.restoreStep()) return true;
        }
        return false;
    }

    private BlockEntityRegistry neverMatchingRegistry() {
        return new BlockEntityRegistry().register(new BlockEntityHandler() {
            @Override
            public String id() {
                return "never";
            }

            @Override
            public boolean supports(BlockState state) {
                return true;
            }

            @Override
            public void write(BlockState state, DataOutputStream out) {
            }

            @Override
            public boolean matches(BlockState live, DataInputStream in) {
                return false;
            }

            @Override
            public boolean apply(BlockState live, DataInputStream in) {
                return false;
            }
        });
    }

    private ArenaSnapshot snapshotWithBlockEntity(BlockEntityRegistry registry) throws IOException {
        BlockState live = world.getBlockAt(0, 60, 0).getState();
        byte[] payload = registry.capture(live);
        ArenaSnapshot.BlockEntityRecord record = new ArenaSnapshot.BlockEntityRecord(0, 60, 0, payload);
        return ArenaSnapshot.of("m", world.getUID().toString(), 0, 60, 0, 1, 60, 1, 1L,
                List.of("minecraft:grass_block"), Map.of(new ChunkPos(0, 0), new short[4]), List.of(record));
    }

    private static class TicketWorld extends WorldMock {
        TicketWorld() {
            super(Material.GRASS_BLOCK, 128);
        }

        @Override
        public boolean addPluginChunkTicket(int x, int z, Plugin plugin) {
            return true;
        }

        @Override
        public boolean removePluginChunkTicket(int x, int z, Plugin plugin) {
            return true;
        }
    }

    /** World whose chunks implement the Paper calls the engine makes that MockBukkit leaves out. */
    private static class TestWorld extends TicketWorld {
        @Override
        public ChunkMock getChunkAt(int x, int z) {
            return new TestChunk(this, x, z);
        }

        @Override
        public ChunkMock getChunkAt(int x, int z, boolean generate) {
            return getChunkAt(x, z);
        }

        @Override
        public CompletableFuture<Chunk> getChunkAtAsync(int x, int z) {
            return CompletableFuture.completedFuture(getChunkAt(x, z));
        }
    }

    private static class TestChunk extends ChunkMock {
        TestChunk(World world, int x, int z) {
            super(world, x, z);
        }

        @Override
        public boolean isLoaded() {
            return true;
        }

        @Override
        public ChunkSnapshot getChunkSnapshot(boolean includeMaxBlockY, boolean includeBiome,
                                              boolean includeBiomeTempRain, boolean includeLightData) {
            ChunkSnapshot delegate = getChunkSnapshot(includeMaxBlockY, includeBiome, includeBiomeTempRain);
            return (ChunkSnapshot) java.lang.reflect.Proxy.newProxyInstance(
                    ChunkSnapshot.class.getClassLoader(), new Class<?>[]{ChunkSnapshot.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("getBlockType")) {
                            return delegate.getBlockData((int) args[0], (int) args[1], (int) args[2])
                                    .getMaterial();
                        }
                        return method.invoke(delegate, args);
                    });
        }

        @Override
        public BlockState[] getTileEntities(boolean useSnapshot) {
            return new BlockState[0];
        }

        @Override
        public java.util.Collection<BlockState> getTileEntities(
                java.util.function.Predicate<? super org.bukkit.block.Block> predicate, boolean useSnapshot) {
            return java.util.List.of();
        }
    }

    private static final class FakeSectionWriter implements SectionWriter {
        private int sectionsWritten;
        private int finishedChunks;
        private boolean enabled = true;

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public int writeSection(Chunk chunk, int worldSection, int cellBase, int layerSize,
                                ArenaSnapshot.ChunkCells cells, PaletteBlockData palette) {
            int sectionLo = chunk.getWorld().getMinHeight() + (worldSection << 4);
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int index = cellBase + ly * layerSize + lz * 16 + lx;
                        chunk.getBlock(lx, sectionLo + ly, lz)
                                .setBlockData(palette.data[cells.get(index)], false);
                    }
                }
            }
            sectionsWritten++;
            return 16 * 16 * 16;
        }

        @Override
        public void finishChunk(Chunk chunk) {
            finishedChunks++;
        }

        @Override
        public void disable(String reason) {
            enabled = false;
        }

        @Override
        public boolean enabled() {
            return enabled;
        }
    }

    private long engineTick() throws ReflectiveOperationException {
        return (Long) getField(engine, "tick");
    }

    private int retryFailures() throws ReflectiveOperationException {
        return ((List<?>) getField(engine, "retryList")).isEmpty() ? 0 : (Integer) retryField("failures");
    }

    private long retryAtTick() throws ReflectiveOperationException {
        return (Long) retryField("retryAtTick");
    }

    private Object retryField(String name) throws ReflectiveOperationException {
        Object job = ((List<?>) getField(engine, "retryList")).get(0);
        Field field = job.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(job);
    }

    private static ArenaSnapshot staleSnapshot() {
        short[] cells = new short[ArenaSnapshot.cellCount(0, 60, 0, 15, 61, 15, 0, 0)];
        return ArenaSnapshot.of("m", "w", 0, 60, 0, 15, 61, 15, 1L,
                List.of("minecraft:air"), Map.of(new ChunkPos(0, 0), cells), List.of());
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
