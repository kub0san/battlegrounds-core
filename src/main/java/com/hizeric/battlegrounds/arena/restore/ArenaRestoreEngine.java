package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.Policy;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.TicketLedger;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.WorkBudget;
import com.hizeric.battlegrounds.arena.restore.ArenaRestoreQueue.Dispatch;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotValidator;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.util.BlockKey;
import com.hizeric.battlegrounds.util.MapIds;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * The one arena regeneration system: every snapshot cell is reconciled back to the per-map
 * snapshot in a single budgeted work queue, with one progress counter and one terminal gate.
 *
 * <p>The snapshot is the only source of truth. For each cell the engine reads the current block
 * state through a {@link SectionStateReader} seam and writes only the cells that differ (physics
 * off, main thread). A cell whose state cannot be read fails its chunk: the reconcile never
 * silently skips a cell.</p>
 *
 * <p>Blocks only: block-entity contents are outside this system. A clean arena produces zero
 * writes, and the restore finishes only after one whole verification generation (write-free
 * re-scan) has zero mismatches, with bounded repair passes in between.</p>
 */
public final class ArenaRestoreEngine implements RestoreHandle {

    private enum Phase { IDLE, RESTORING, DONE }

    private static final int MAX_IN_FLIGHT = 8;
    private static final int MAX_CHUNK_LOAD_ATTEMPTS = 3;
    private static final int MAX_REPAIR_PASSES = 3;
    /** Reads are bounded by the time budget only; a dispatch hands the cursor a whole-chunk slice. */
    private static final int READ_SLICE_CAP = Integer.MAX_VALUE;

    interface ChunkLoader {
        CompletableFuture<Chunk> load(World world, int cx, int cz);
    }

    interface MainRunner {
        void run(Runnable task);
    }

    interface BlockWriter {
        void write(World world, Chunk chunk, long packed, String state, boolean physics);
    }

    interface PolicySource {
        Policy get();
    }

    record Deps(ChunkLoader loader, MainRunner runner, BlockWriter writer,
                PolicySource policy, TicketLedger<String> tickets, World forcedWorld) {
    }

    record SchedulerRejection(Dispatch dispatch, long generation) {
    }

    private final Plugin plugin;
    private final Logger logger;
    private final LongSupplier nanoClock;
    private final Deps deps;
    private final ArenaRestoreQueue queue = new ArenaRestoreQueue();
    private final Map<ChunkPos, Integer> loadAttempts = new HashMap<>();
    private final Map<ChunkPos, Chunk> loadedChunks = new HashMap<>();
    /** Tickets remain held until terminal verification, not merely until the load callback ends. */
    private final Map<ChunkPos, TicketLedger.Lease> chunkTickets = new HashMap<>();
    private final Set<ChunkPos> loadingChunks = new LinkedHashSet<>();
    private final Map<ChunkPos, ArenaVerification.ChunkScan> roundScans = new LinkedHashMap<>();
    private final Set<Long> unreadableCells = new LinkedHashSet<>();
    private final Set<Long> roundMismatches = new LinkedHashSet<>();
    /** Repair work survives tick boundaries; a partial budget slice never discards its remainder. */
    private final List<Long> repairQueue = new ArrayList<>();
    private int repairCursor;
    private final Set<ChunkPos> chunksWithWrites = new LinkedHashSet<>();
    private final List<SchedulerRejection> handoffRejections = new ArrayList<>();
    private int pendingLoads;
    private long writtenChunks;
    private int loadFailureCount;
    private int stateReadFailureCount;
    private int repairPassCount;
    private int ticketReleaseFailures;
    private long generation;
    private boolean verifyRoundOpen;
    private SectionStateReader stateReader = SectionStateReader.create();
    private String mapId = MapIds.DEFAULT_MAP_ID;
    private ArenaRegion region;
    private ArenaSnapshot snapshot;
    private Phase phase = Phase.IDLE;
    private boolean restoring;

    public ArenaRestoreEngine(Plugin plugin, Logger logger, Supplier<PluginSettings> settings) {
        this(plugin, logger, System::nanoTime, bukkitDeps(plugin, settings));
    }

    /** Test seam: injects every Bukkit side effect plus the live-policy source. */
    ArenaRestoreEngine(Deps deps, Logger logger, LongSupplier nanoClock) {
        this(null, logger, nanoClock, deps);
    }

    private ArenaRestoreEngine(Plugin plugin, Logger logger, LongSupplier nanoClock, Deps deps) {
        this.plugin = plugin;
        this.logger = logger;
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
        this.deps = deps;
    }

    static Function<String, BlockData> blockDataCache(Function<String, BlockData> parse) {
        Map<String, BlockData> cached = new HashMap<>();
        return state -> cached.computeIfAbsent(state, parse);
    }

    private static Deps bukkitDeps(Plugin plugin, Supplier<PluginSettings> settings) {
        TicketLedger<String> tickets = new TicketLedger<>(
                key -> applyTicket(plugin, key, true),
                key -> applyTicket(plugin, key, false));
        Function<String, BlockData> blockData = blockDataCache(Bukkit::createBlockData);
        return new Deps(
                (world, cx, cz) -> world.getChunkAtAsync(cx, cz),
                task -> Bukkit.getScheduler().runTask(plugin, task),
                (world, chunk, packed, state, physics) -> {
                    BlockData data = blockData.apply(state);
                    chunk.getBlock(BlockKey.unpackX(packed) & 15, BlockKey.unpackY(packed),
                            BlockKey.unpackZ(packed) & 15).setBlockData(data, physics);
                },
                () -> Policy.from(settings.get()),
                tickets,
                null);
    }

    /** Key format {@code <world>/<chunkX>/<chunkZ>}, parsed from the right so world names may contain '/'. */
    private static void applyTicket(Plugin plugin, String key, boolean add) {
        int zSep = key.lastIndexOf('/');
        int xSep = zSep <= 0 ? -1 : key.lastIndexOf('/', zSep - 1);
        if (zSep <= 0 || xSep <= 0) return;
        World world = Bukkit.getWorld(key.substring(0, xSep));
        if (world == null) return;
        int cx = Integer.parseInt(key.substring(xSep + 1, zSep));
        int cz = Integer.parseInt(key.substring(zSep + 1));
        if (add) {
            world.addPluginChunkTicket(cx, cz, plugin);
        } else {
            world.removePluginChunkTicket(cx, cz, plugin);
        }
    }

    /** Test seam: inject the state reader the reconcile compares against. */
    void stateReader(SectionStateReader reader) {
        this.stateReader = reader == null ? SectionStateReader.create() : reader;
    }

    @Override
    public boolean beginRestore(ArenaRegion region, String mapId, ArenaSnapshot snapshot) {
        cancel();
        if (region == null || snapshot == null) {
            logger.warning("Arena restore skipped: region or snapshot is missing.");
            queue.fail();
            return false;
        }

        this.region = region;
        this.mapId = mapId == null || mapId.isBlank() ? MapIds.DEFAULT_MAP_ID : mapId;
        this.snapshot = snapshot;

        World target = world();
        ArenaSnapshotValidator.WorldInfo worldInfo = target == null ? null
                : new ArenaSnapshotValidator.WorldInfo(target.getUID(), target.getName(),
                        target.getMinHeight(), target.getMaxHeight());
        ArenaSnapshotValidator.ValidationResult validation = ArenaSnapshotValidator.validate(
                this.mapId, snapshot, region, worldInfo, ArenaRestoreEngine::parsesBlockState);
        if (!validation.valid()) {
            logger.warning("Arena restore aborted for map '" + this.mapId + "': " + validation.reason());
            queue.fail();
            return false;
        }

        resetForNewRestore();
        for (ChunkPos pos : snapshot.chunkPositions()) {
            queue.enqueue(pos, ArenaVerification.positionsView(snapshot, pos));
        }

        logger.info("Arena restore: reconciling " + queue.totalPositions() + " snapshot cells over "
                + snapshot.chunkPositions().size() + " chunks for map '" + this.mapId
                + "' (compare-before-write).");
        phase = Phase.RESTORING;
        restoring = true;
        return true;
    }

    private static boolean parsesBlockState(String state) {
        try {
            Bukkit.createBlockData(state);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public boolean restoreStep() {
        if (!restoring || queue.cancelled()) return true;
        World world = world();
        if (world == null) {
            fail("arena world is not loaded");
            return true;
        }
        try {
            drainHandoffRejections();
            if (!restoring || queue.failed()) return true;
            Policy policy = deps.policy().get();
            WorkBudget budget = new WorkBudget(policy.msPerTick(), policy.blocksPerTick(),
                    policy.chunksPerTick(), nanoClock);
            budget.beginTick();
            dispatchReconcile(policy, budget);
            // A load failure inside dispatchReconcile may have failed the restore; never verify or
            // write after that. Verify only once every chunk is reconciled and no load is in flight.
            if (!restoring || queue.failed()) return true;
            if (pendingLoads == 0 && !queue.hasDispatchable(loadingChunks)) {
                if (!repairQueue.isEmpty()) runRepairWork(budget);
                else runVerifyWork(budget);
            }
            if (!restoring) return true;
            return maybeFinish();
        } catch (RuntimeException exception) {
            // Nothing may escape the tick: an escaped throw cancels the scheduler task and leaves
            // the arena RESTORING with its chunk tickets held forever.
            if (restoring) fail("restore step failed: " + exception.getMessage());
            return true;
        }
    }

    @Override
    public void cancel() {
        // Invalidate every asynchronous load callback, including callbacks arriving after shutdown.
        generation++;
        queue.cancel();
        restoring = false;
        phase = Phase.IDLE;
        releaseTicketsSafely();
        clearTransientState();
    }

    @Override
    public boolean isRestoring() {
        return restoring;
    }

    @Override
    public boolean restoreFailed() {
        return queue.failed();
    }

    @Override
    public int progressPercent() {
        if (phase == Phase.DONE && !queue.failed()) return 100;
        return queue.progressPercent();
    }

    public Phase phase() {
        return phase;
    }

    public long generation() {
        return generation;
    }

    public String mapId() {
        return mapId;
    }

    public long writtenChunks() {
        return writtenChunks;
    }

    /** Async chunk-load failures only; state-read failures are counted separately. */
    public int loadFailures() {
        return loadFailureCount;
    }

    /** Unreadable reader results, counted separately from load failures. */
    public int stateReadFailures() {
        return stateReadFailureCount;
    }

    /** Completed repair passes that fully processed their mismatch queue. */
    public int repairPasses() {
        return repairPassCount;
    }

    /** Ticket leases whose release failed; they stay tracked in the ledger for a retry. */
    public int ticketReleaseFailures() {
        return ticketReleaseFailures;
    }

    // ---------------------------------------------------------------- internals

    private void resetForNewRestore() {
        queue.reset();
        loadAttempts.clear();
        chunksWithWrites.clear();
        loadedChunks.clear();
        chunkTickets.clear();
        repairQueue.clear();
        repairCursor = 0;
        pendingLoads = 0;
        loadFailureCount = 0;
        stateReadFailureCount = 0;
        repairPassCount = 0;
        writtenChunks = 0;
        ticketReleaseFailures = 0;
        handoffRejections.clear();
        callbackBudget = null;
        callbackBudgetTick = -1L;
        verifyRoundOpen = false;
        roundScans.clear();
        unreadableCells.clear();
        roundMismatches.clear();
        loadingChunks.clear();
    }

    private World world() {
        return deps.forcedWorld() != null ? deps.forcedWorld()
                : (region == null ? null : region.world());
    }

    private WorkBudget callbackBudget;
    private long callbackBudgetTick = -1L;

    /**
     * Budget for a load callback: its own dispatch's budget while that tick is still live,
     * otherwise ONE shared allowance per wall-clock window.
     */
    private WorkBudget budgetForCallback(WorkBudget dispatchBudget, Policy policy) {
        if (dispatchBudget != null && dispatchBudget.canContinue()) return dispatchBudget;
        long windowNanos = Math.max(1, policy.msPerTick()) * 1_000_000L;
        long tick = nanoClock.getAsLong() / windowNanos;
        if (callbackBudgetTick != tick || callbackBudget == null) {
            callbackBudget = new WorkBudget(policy.msPerTick(), policy.blocksPerTick(),
                    policy.chunksPerTick(), nanoClock);
            callbackBudget.beginTick();
            callbackBudgetTick = tick;
        }
        return callbackBudget;
    }

    private void dispatchReconcile(Policy policy, WorkBudget budget) {
        World world = world();
        int guard = 1000;
        while (guard-- > 0) {
            if (pendingLoads >= MAX_IN_FLIGHT) break;
            if (!budget.canStartChunk()) break;
            Dispatch dispatch = queue.next(READ_SLICE_CAP, loadingChunks);
            if (dispatch == null) break;
            try {
                chunkTickets.computeIfAbsent(dispatch.pos(),
                        pos -> deps.tickets().acquire(ticketKey(world, pos)));
            } catch (RuntimeException exception) {
                handleChunkLoadFailure(dispatch, "chunk " + dispatch.pos()
                        + " could not be ticketed: " + exception.getMessage());
                return;
            }
            pendingLoads++;
            loadingChunks.add(dispatch.pos());
            final Dispatch current = dispatch;
            final long dispatchedGeneration = generation;
            final WorkBudget dispatchBudget = budget;
            try {
                deps.loader().load(world, current.pos().x(), current.pos().z())
                        .whenComplete((chunk, error) -> {
                            try {
                                Runnable task = () -> {
                                    try {
                                        if (dispatchedGeneration != generation || !restoring
                                                || queue.failed() || queue.cancelled()) return;
                                        if (error != null) {
                                            handleChunkLoadFailure(current, "chunk " + current.pos()
                                                    + " failed to load: " + error.getMessage());
                                        } else {
                                            processChunk(world, chunk, current, policy, dispatchBudget);
                                        }
                                    } catch (RuntimeException exception) {
                                        handleChunkLoadFailure(current, "chunk " + current.pos()
                                                + " restore failed: " + exception.getMessage());
                                    } finally {
                                        // The ticket remains held through final verification/repair.
                                        if (dispatchedGeneration == generation) {
                                            pendingLoads = Math.max(0, pendingLoads - 1);
                                            loadingChunks.remove(current.pos());
                                            if (restoring && !queue.cancelled()) maybeFinish();
                                        }
                                    }
                                };
                                deps.runner().run(task);
                            } catch (RuntimeException exception) {
                                // The scheduler rejected the handoff: the task never ran. Ignore
                                // stale generations; cancel() already released their ticket.
                                if (dispatchedGeneration != generation || !restoring
                                        || queue.failed() || queue.cancelled()) return;
                                synchronized (handoffRejections) {
                                    handoffRejections.add(
                                            new SchedulerRejection(current, dispatchedGeneration));
                                }
                            }
                        });
            } catch (RuntimeException exception) {
                // Keep the lease for the retry; it is released only at a terminal state.
                pendingLoads = Math.max(0, pendingLoads - 1);
                loadingChunks.remove(current.pos());
                handleChunkLoadFailure(current, "chunk " + current.pos()
                        + " load could not be queued: " + exception.getMessage());
                return;
            }
            budget.recordChunk();
        }
    }

    /** Processes load callbacks whose scheduler handoff was rejected, on the main thread. */
    private void drainHandoffRejections() {
        List<SchedulerRejection> pending;
        synchronized (handoffRejections) {
            pending = new ArrayList<>(handoffRejections);
            handoffRejections.clear();
        }
        for (SchedulerRejection rejection : pending) {
            if (queue.failed() || queue.cancelled()) continue;
            if (rejection.generation() != generation) continue;
            // Keep the lease while this chunk dispatch is retried.
            pendingLoads = Math.max(0, pendingLoads - 1);
            loadingChunks.remove(rejection.dispatch().pos());
            handleChunkLoadFailure(rejection.dispatch(), "chunk " + rejection.dispatch().pos()
                    + " load could not be scheduled");
        }
    }

    private void processChunk(World world, Chunk loaded, Dispatch dispatch, Policy policy,
                              WorkBudget dispatchBudget) {
        if (queue.failed() || queue.cancelled()) return;
        ChunkPos pos = dispatch.pos();
        if (loaded == null) {
            handleChunkLoadFailure(dispatch, "chunk " + pos + " was not loaded in the restore callback");
            return;
        }
        loadedChunks.put(pos, loaded);
        WorkBudget work = budgetForCallback(dispatchBudget, policy);
        ArenaSnapshot.ChunkCells cells = snapshot.chunkCellsView(pos);
        List<String> palette = snapshot.palette();
        int x0 = Math.max(snapshot.minX(), pos.x() * ArenaSnapshot.CHUNK_SIZE);
        int x1 = Math.min(snapshot.maxX(), pos.x() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
        int z0 = Math.max(snapshot.minZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE);
        int z1 = Math.min(snapshot.maxZ(), pos.z() * ArenaSnapshot.CHUNK_SIZE + ArenaSnapshot.CHUNK_SIZE - 1);
        int spanX = x1 - x0 + 1;
        int spanZ = z1 - z0 + 1;
        int minY = snapshot.minY();
        int done = 0;
        List<Long> writtenHere = new ArrayList<>();
        for (long packed : dispatch.writes()) {
            // Reads are bounded by the time budget only; blocks-per-tick governs writes.
            if (!work.canContinue()) break;
            int x = BlockKey.unpackX(packed);
            int y = BlockKey.unpackY(packed);
            int z = BlockKey.unpackZ(packed);
            int offset = ((y - minY) * spanZ + (z - z0)) * spanX + (x - x0);
            String target = offset >= 0 && offset < cells.size()
                    ? palette.get(cells.get(offset)) : null;
            String current = stateReader.stateAt(loaded, x, y, z);
            if (current == null) {
                // The section could not be read: fail the chunk, never treat it as a clean skip.
                stateReadFailureCount++;
                handleChunkLoadFailure(dispatch, "chunk " + pos + " state read failed (section unreadable)");
                return;
            }
            if (!Objects.equals(current, target)) {
                if (!work.canWriteBlock()) break;
                String state = target == null ? ArenaSnapshot.AIR : target;
                deps.writer().write(world, loaded, packed, state, false);
                work.recordBlock();
                writtenHere.add(packed);
            }
            done++;
        }
        // The cursor only advances for cells whose compare/write work is done.
        if (done > 0) queue.advance(pos, done);
        if (!writtenHere.isEmpty() && chunksWithWrites.add(pos)) writtenChunks++;
    }

    private void handleChunkLoadFailure(Dispatch dispatch, String reason) {
        if (queue.failed() || queue.cancelled()) return;
        loadFailureCount++;
        int attempts = loadAttempts.merge(dispatch.pos(), 1, Integer::sum);
        if (attempts < MAX_CHUNK_LOAD_ATTEMPTS) {
            if (logger != null) {
                logger.warning("Arena restore: retrying chunk " + dispatch.pos()
                        + " after failure (attempt " + attempts + "/" + MAX_CHUNK_LOAD_ATTEMPTS
                        + "): " + reason);
            }
            return;
        }
        fail(reason);
    }

    private void runVerifyWork(WorkBudget budget) {
        if (!verifyRoundOpen) openVerifyRound();
        for (ChunkPos pos : snapshot.chunkPositions()) {
            ArenaVerification.ChunkScan scan = roundScans.get(pos);
            if (scan == null || scan.done()) continue;
            stepScan(scan, budget);
        }
        if (verifyRoundOpen && allRoundScansDone()) closeVerifyRound();
    }

    private boolean allRoundScansDone() {
        for (ChunkPos pos : snapshot.chunkPositions()) {
            ArenaVerification.ChunkScan scan = roundScans.get(pos);
            if (scan == null || !scan.done()) return false;
        }
        return true;
    }

    private void openVerifyRound() {
        verifyRoundOpen = true;
        roundScans.clear();
        unreadableCells.clear();
        roundMismatches.clear();
        for (ChunkPos pos : snapshot.chunkPositions()) {
            roundScans.put(pos, new ArenaVerification.ChunkScan(snapshot, pos));
        }
    }

    /** Drives the resumable write-free scan until it is done or the budget is exhausted. */
    private void stepScan(ArenaVerification.ChunkScan scan, WorkBudget budget) {
        while (!scan.done()) {
            if (!budget.canContinue()) break;
            if (!scan.step(verifyProbe, budget::canContinue, 128)) break;
        }
    }

    private void closeVerifyRound() {
        verifyRoundOpen = false;
        if (!unreadableCells.isEmpty()) {
            stateReadFailureCount += unreadableCells.size();
            fail("verify scan could not read " + unreadableCells.size() + " cells");
            return;
        }

        roundMismatches.clear();
        for (ChunkPos pos : snapshot.chunkPositions()) {
            ArenaVerification.ChunkScan scan = roundScans.get(pos);
            if (scan != null && scan.done()) roundMismatches.addAll(scan.mismatches());
        }

        if (roundMismatches.isEmpty()) {
            for (ChunkPos pos : snapshot.chunkPositions()) {
                if (queue.phaseOf(pos) == ArenaRestoreQueue.Phase.VERIFY) queue.recordChunkDone(pos);
            }
            if (queue.allChunksComplete()) maybeFinish();
            return;
        }

        if (repairPassCount >= MAX_REPAIR_PASSES) {
            fail("chunk repair limit exhausted after " + repairPassCount + " completed repair passes");
            return;
        }

        // Copy once into an indexed queue. The cursor is retained between restoreStep calls,
        // so a large mismatch set cannot be silently truncated by the per-tick budget.
        repairQueue.clear();
        repairQueue.addAll(roundMismatches);
        repairCursor = 0;
        roundScans.clear();
        unreadableCells.clear();
    }

    /** Processes as much of the persistent repair queue as this tick's budget permits. */
    private void runRepairWork(WorkBudget work) {
        while (repairCursor < repairQueue.size() && work.canContinue()) {
            long packed = repairQueue.get(repairCursor);
            int x = BlockKey.unpackX(packed);
            int y = BlockKey.unpackY(packed);
            int z = BlockKey.unpackZ(packed);

            String target = snapshot.stateAt(x, y, z);
            Chunk chunk = chunkFor(x, z);
            if (target == null || chunk == null) {
                fail("repair could not resolve snapshot state or loaded chunk at "
                        + x + "," + y + "," + z);
                return;
            }

            String current = stateReader.stateAt(chunk, x, y, z);
            if (current == null) {
                stateReadFailureCount++;
                fail("repair could not read block state at " + x + "," + y + "," + z);
                return;
            }

            if (!Objects.equals(current, target)) {
                if (!work.canWriteBlock()) break;
                try {
                    deps.writer().write(world(), chunk, packed, target, false);
                } catch (RuntimeException exception) {
                    // Repair is the recovery path for a failed verification: a throw here must
                    // fail the restore (releasing tickets), never escape the tick or advance the
                    // cursor.
                    fail("repair write failed at " + x + "," + y + "," + z + ": "
                            + exception.getMessage());
                    return;
                }
                work.recordBlock();
            }
            repairCursor++;
        }

        if (repairCursor >= repairQueue.size()) {
            repairPassCount++;
            repairQueue.clear();
            repairCursor = 0;
            roundMismatches.clear();
            // A fresh, complete verification generation is required after every repair.
            verifyRoundOpen = false;
            roundScans.clear();
            unreadableCells.clear();
        }
    }

    private Chunk chunkFor(int x, int z) {
        return loadedChunks.get(new ChunkPos(x >> 4, z >> 4));
    }

    private final ArenaVerification.StateProbe verifyProbe = (x, y, z) -> {
        Chunk chunk = chunkFor(x, z);
        if (chunk == null) {
            unreadableCells.add(BlockKey.pack(x, y, z));
            return null;
        }
        String state = stateReader.stateAt(chunk, x, y, z);
        if (state == null) {
            unreadableCells.add(BlockKey.pack(x, y, z));
            return null;
        }
        return state;
    };

    private void releaseTicketsSafely() {
        releaseTickets();
    }

    /** @return chunk keys whose ticket release failed (still tracked by the ledger for a retry) */
    private List<String> releaseTickets() {
        try {
            List<String> failed = deps.tickets().releaseAll();
            if (!failed.isEmpty()) {
                ticketReleaseFailures += failed.size();
                if (logger != null) {
                    logger.warning("Arena restore: chunk ticket(s) could not be released and stay "
                            + "tracked for a retry: " + failed);
                }
            }
            return failed;
        } catch (RuntimeException exception) {
            ticketReleaseFailures++;
            if (logger != null) {
                logger.warning("Arena restore: chunk ticket release failed: " + exception.getMessage());
            }
            return List.of("unknown");
        } finally {
            chunkTickets.clear();
        }
    }

    private boolean maybeFinish() {
        if (!restoring || queue.cancelled()) return false;
        if (!queue.allChunksComplete()) return false;
        finish();
        return true;
    }

    private void finish() {
        if (!restoring && phase == Phase.DONE) return;
        restoring = false;
        phase = Phase.DONE;
        List<String> failedTickets = releaseTickets();
        if (!failedTickets.isEmpty()) {
            // The blocks are restored, but the cleanup guarantee is not met: stay locked.
            queue.fail();
            if (logger != null) {
                logger.warning("Arena restore could not release " + failedTickets.size()
                        + " chunk ticket(s); the arena stays locked: " + failedTickets);
            }
        }
        clearTransientState();
    }

    private void fail(String reason) {
        queue.fail();
        restoring = false;
        phase = Phase.DONE;
        releaseTicketsSafely();
        clearTransientState();
        if (logger != null) logger.warning("Arena restore failed: " + reason);
    }

    /** Drops per-restore working state at a terminal state; counters survive for reporting. */
    private void clearTransientState() {
        pendingLoads = 0;
        loadingChunks.clear();
        loadedChunks.clear();
        loadAttempts.clear();
        chunksWithWrites.clear();
        roundScans.clear();
        unreadableCells.clear();
        roundMismatches.clear();
        repairQueue.clear();
        repairCursor = 0;
        verifyRoundOpen = false;
        callbackBudget = null;
        callbackBudgetTick = -1L;
        synchronized (handoffRejections) {
            handoffRejections.clear();
        }
    }

    private static String ticketKey(World world, ChunkPos pos) {
        return world.getName() + "/" + pos.x() + "/" + pos.z();
    }
}
