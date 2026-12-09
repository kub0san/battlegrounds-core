package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.ArenaIntegrity;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.Policy;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.TicketLedger;
import com.hizeric.battlegrounds.arena.restore.ArenaChunkWork.WorkBudget;
import com.hizeric.battlegrounds.arena.restore.blockentity.BlockEntityRegistry;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.BlockEntityRecord;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkCells;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotValidator;
import com.hizeric.battlegrounds.config.PluginSettings;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Restores an arena to its snapshot with a main-thread cost proportional to what changed, not to
 * the arena's volume.
 *
 * <h2>How it works</h2>
 * <ol>
 *   <li><b>Load.</b> Every arena chunk is ticketed and loaded asynchronously (bounded in flight).</li>
 *   <li><b>Scan (off-thread).</b> The main thread takes a {@code ChunkSnapshot} copy of a loaded
 *       chunk and hands it to a worker, which runs {@link ChunkDiff#scan} against the snapshot.
 *       Whole air sections are skipped without reading a cell, and stateless blocks are compared
 *       by material only.</li>
 *   <li><b>Write (budgeted).</b> The main thread applies only the mismatching cells, bounded per
 *       tick by milliseconds, block count and chunk count ({@link ArenaChunkWork}).</li>
 *   <li><b>Block entities.</b> After a chunk's blocks are right, container contents, signs and
 *       other registered block entities are compared semantically and re-applied if they differ.</li>
 *   <li><b>Rounds.</b> Chunks that needed any change are re-scanned in the next round. The restore
 *       succeeds only when a round over <em>all</em> chunks finds nothing to change (when
 *       {@link Options#fullFinalVerify} is on, which is the default), so success always means a
 *       complete, independent verification pass came back clean.</li>
 * </ol>
 *
 * <p>All engine state is touched only from the main thread. Chunk-load callbacks and scan results
 * cross threads exclusively through two concurrent queues, tagged with a generation so a cancelled
 * or superseded restore can never be corrupted by a late result.</p>
 *
 * <p>Fail-closed: a chunk that cannot be loaded or scanned after bounded retries, a world that
 * disappears, or blocks that do not converge within {@link Options#maxRounds} fail the restore.
 * Block entity problems are logged and reported in the {@link RestoreResult} but do not fail the
 * restore unless {@link Options#strictBlockEntities} is set.</p>
 */
public final class ArenaRestoreEngine implements RestoreHandle {

    /** Tuning that is not part of the live plugin settings. */
    public record Options(int maxChunksInFlight, int maxScansInFlight, int maxRounds,
                          int maxChunkRetries, boolean fullFinalVerify, boolean strictBlockEntities,
                          int workerThreads) {
        public static Options defaults() {
            int cores = Runtime.getRuntime().availableProcessors();
            return new Options(8, 12, 5, 3, true, false, Math.max(1, Math.min(3, cores - 1)));
        }
    }

    private enum Phase { IDLE, RUNNING, SUCCEEDED, FAILED, REJECTED, CANCELLED }

    private enum JobPhase { QUEUED, LOADING, LOADED, SCANNING, WRITING, BLOCK_ENTITIES, DONE, RETRY_WAIT }

    private record TicketKey(UUID worldId, int x, int z) {
    }

    private static final class Job {
        final ChunkPos pos;
        final ChunkCells cells;
        final ChunkDiff.Layout layout;
        final List<BlockEntityRecord> blockEntities;
        JobPhase phase = JobPhase.QUEUED;
        JobPhase retryTo;
        long retryAtTick;
        Chunk chunk;
        boolean leased;
        int failures;
        int[] writes;
        int writeCount;
        int writeCursor;
        int blockEntityCursor;
        boolean blocksChanged;
        boolean blockEntitiesChanged;

        Job(ArenaSnapshot snapshot, ChunkPos pos) {
            this.pos = pos;
            this.cells = snapshot.chunkCellsView(pos);
            this.layout = ChunkDiff.Layout.of(snapshot, pos);
            this.blockEntities = snapshot.blockEntitiesIn(pos);
        }
    }

    private record Loaded(int generation, Job job, Chunk chunk, Throwable error) {
    }

    private record Scanned(int generation, Job job, ChunkDiff.Result result, Throwable error) {
    }

    private final Plugin plugin;
    private final Logger logger;
    private final Supplier<PluginSettings> settings;
    private final BlockEntityRegistry blockEntities;
    private final ArenaIntegrity integrity;
    private final Options options;

    private final ConcurrentLinkedQueue<Loaded> loadedEvents = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Scanned> scannedEvents = new ConcurrentLinkedQueue<>();
    private final TicketLedger<TicketKey> tickets;
    private ExecutorService executor;

    private volatile int generation;
    private Phase phase = Phase.IDLE;
    private RestoreResult lastResult;

    // Per-restore state (main thread only).
    private String mapId;
    private World world;
    private ArenaSnapshot snapshot;
    private PaletteBlockData palette;
    private int worldMinY;
    private List<Job> jobs = List.of();
    private final ArrayDeque<Job> loadQueue = new ArrayDeque<>();
    private final ArrayDeque<Job> scanQueue = new ArrayDeque<>();
    private final ArrayDeque<Job> writeQueue = new ArrayDeque<>();
    private final ArrayDeque<Job> blockEntityQueue = new ArrayDeque<>();
    private final List<Job> retryList = new ArrayList<>();
    private int loading;
    private int scanning;
    private int round;
    private boolean roundFull;
    private int scopeSize;
    private int doneInRound;
    private long tick;
    private long startNanos;
    private long mainNanos;
    private long blocksWritten;
    private int blockEntitiesRestored;
    private int blockEntityIssues;
    private long cellsCompared;
    private long cellsSkipped;
    private int loadRetries;
    private int scanRetries;

    public ArenaRestoreEngine(Plugin plugin, Supplier<PluginSettings> settings) {
        this(plugin, settings, BlockEntityRegistry.withDefaults(), null, Options.defaults());
    }

    public ArenaRestoreEngine(Plugin plugin, Supplier<PluginSettings> settings,
                              BlockEntityRegistry blockEntities, ArenaIntegrity integrity, Options options) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.settings = settings;
        this.blockEntities = blockEntities;
        this.integrity = integrity;
        this.options = options;
        this.tickets = new TicketLedger<>(this::addTicket, this::removeTicket);
    }

    // ------------------------------------------------------------------ RestoreHandle

    @Override
    public boolean beginRestore(ArenaRegion region, String mapId, ArenaSnapshot snapshot) {
        stopCurrent(Phase.CANCELLED, null);
        generation++;
        resetCounters();
        this.mapId = mapId;

        World world = region == null ? null : region.world();
        if (world == null) return reject("arena world is not loaded");
        ArenaSnapshotValidator.WorldInfo info = new ArenaSnapshotValidator.WorldInfo(
                world.getUID(), world.getName(), world.getMinHeight(), world.getMaxHeight());
        ArenaSnapshotValidator.ValidationResult validation = ArenaSnapshotValidator.validate(
                mapId, snapshot, region, info, state -> {
                    try {
                        Bukkit.createBlockData(state);
                        return true;
                    } catch (IllegalArgumentException e) {
                        return false;
                    }
                });
        if (!validation.valid()) return reject(validation.reason());

        try {
            this.palette = PaletteBlockData.parse(snapshot);
        } catch (RuntimeException e) {
            return reject("palette could not be parsed: " + e.getMessage());
        }

        this.mapId = mapId;
        this.world = world;
        this.snapshot = snapshot;
        this.worldMinY = world.getMinHeight();
        List<Job> created = new ArrayList<>(snapshot.chunkPositions().size());
        for (ChunkPos pos : snapshot.chunkPositions()) created.add(new Job(snapshot, pos));
        this.jobs = created;
        this.startNanos = System.nanoTime();
        this.phase = Phase.RUNNING;
        if (integrity != null) integrity.mark(mapId, ArenaIntegrity.State.RESTORING);
        startRound(jobs, true);
        return true;
    }

    @Override
    public boolean restoreStep() {
        if (phase != Phase.RUNNING) return true;
        long began = System.nanoTime();
        try {
            step();
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Arena restore hit an unexpected error", e);
            finish(Phase.FAILED, "unexpected error: " + e);
        } finally {
            mainNanos += System.nanoTime() - began;
        }
        return phase != Phase.RUNNING;
    }

    @Override
    public boolean isRestoring() {
        return phase == Phase.RUNNING;
    }

    @Override
    public boolean restoreFailed() {
        return phase == Phase.FAILED || phase == Phase.REJECTED;
    }

    @Override
    public int progressPercent() {
        switch (phase) {
            case SUCCEEDED:
                return 100;
            case IDLE:
            case CANCELLED:
            case REJECTED:
                return 0;
            default:
                break;
        }
        int scope = Math.max(1, scopeSize);
        int percent = round <= 1
                ? (int) (90L * doneInRound / scope)
                : 90 + (int) (9L * doneInRound / scope);
        return Math.min(99, percent);
    }

    @Override
    public void cancel() {
        if (phase == Phase.RUNNING) stopCurrent(Phase.CANCELLED, "cancelled");
    }

    @Override
    public RestoreResult lastResult() {
        return lastResult;
    }

    /** Stops the worker pool. Call from the plugin's {@code onDisable}. */
    public void shutdown() {
        cancel();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    // ------------------------------------------------------------------ driver

    private void step() {
        tick++;
        if (Bukkit.getWorld(world.getUID()) != world) {
            finish(Phase.FAILED, "arena world was unloaded during the restore");
            return;
        }
        Policy policy = Policy.from(settings.get());
        WorkBudget budget = new WorkBudget(policy.msPerTick(), policy.blocksPerTick(),
                policy.chunksPerTick(), null);
        budget.beginTick();

        drainRetries();
        drainLoaded();
        drainScanned();
        if (phase != Phase.RUNNING) return;
        startLoads(budget);
        startScans(budget);
        applyWrites(budget);
        reconcileBlockEntities(budget);
        evaluateRound();
    }

    private void drainRetries() {
        if (retryList.isEmpty()) return;
        for (int i = retryList.size() - 1; i >= 0; i--) {
            Job job = retryList.get(i);
            if (tick < job.retryAtTick) continue;
            retryList.remove(i);
            job.phase = job.retryTo;
            (job.retryTo == JobPhase.QUEUED ? loadQueue : scanQueue).add(job);
        }
    }

    private void drainLoaded() {
        Loaded event;
        while ((event = loadedEvents.poll()) != null) {
            if (event.generation() != generation) continue;
            loading--;
            Job job = event.job();
            if (event.error() != null || event.chunk() == null) {
                retry(job, JobPhase.QUEUED, "chunk load", event.error());
                if (phase != Phase.RUNNING) return;
            } else {
                job.chunk = event.chunk();
                job.phase = JobPhase.LOADED;
                scanQueue.add(job);
            }
        }
    }

    private void drainScanned() {
        Scanned event;
        while ((event = scannedEvents.poll()) != null) {
            if (event.generation() != generation) continue;
            scanning--;
            Job job = event.job();
            if (event.error() != null) {
                retry(job, JobPhase.LOADED, "chunk scan", event.error());
                if (phase != Phase.RUNNING) return;
                continue;
            }
            ChunkDiff.Result result = event.result();
            cellsCompared += result.cellsCompared();
            cellsSkipped += result.cellsSkipped();
            if (result.count() > 0) {
                job.writes = result.offsets();
                job.writeCount = result.count();
                job.writeCursor = 0;
                job.blocksChanged = true;
                job.phase = JobPhase.WRITING;
                writeQueue.add(job);
            } else {
                afterBlocks(job);
            }
        }
    }

    private void startLoads(WorkBudget budget) {
        while (loading < options.maxChunksInFlight() && !loadQueue.isEmpty() && budget.canStartChunk()) {
            Job job = loadQueue.poll();
            try {
                if (!job.leased) {
                    tickets.acquire(new TicketKey(world.getUID(), job.pos.x(), job.pos.z()));
                    job.leased = true;
                }
            } catch (RuntimeException e) {
                finish(Phase.FAILED, "could not ticket chunk " + job.pos + ": " + e.getMessage());
                return;
            }
            final int gen = generation;
            job.phase = JobPhase.LOADING;
            loading++;
            budget.recordChunk();
            world.getChunkAtAsync(job.pos.x(), job.pos.z()).whenComplete(
                    (chunk, error) -> loadedEvents.add(new Loaded(gen, job, chunk, error)));
        }
    }

    private void startScans(WorkBudget budget) {
        while (scanning < options.maxScansInFlight() && !scanQueue.isEmpty() && budget.canStartChunk()) {
            Job job = scanQueue.poll();
            ChunkSnapshot copy;
            try {
                if (job.chunk == null || !job.chunk.isLoaded()) {
                    job.chunk = null;
                    retry(job, JobPhase.QUEUED, "chunk scan (chunk was unloaded)", null);
                    if (phase != Phase.RUNNING) return;
                    continue;
                }
                copy = job.chunk.getChunkSnapshot(false, false, false, false);
            } catch (RuntimeException e) {
                retry(job, JobPhase.LOADED, "chunk snapshot", e);
                if (phase != Phase.RUNNING) return;
                continue;
            }
            final int gen = generation;
            final ArenaSnapshot target = snapshot;
            final ChunkDiff.CellComparer comparer = new PaperChunkComparer(copy, palette);
            final int minY = worldMinY;
            job.phase = JobPhase.SCANNING;
            scanning++;
            budget.recordChunk();
            executor().execute(() -> {
                try {
                    scannedEvents.add(new Scanned(gen, job,
                            ChunkDiff.scan(target, job.pos, minY, comparer), null));
                } catch (Throwable t) {
                    scannedEvents.add(new Scanned(gen, job, null, t));
                }
            });
        }
    }

    private void applyWrites(WorkBudget budget) {
        while (!writeQueue.isEmpty() && budget.canContinue()) {
            Job job = writeQueue.peek();
            while (job.writeCursor < job.writeCount && budget.canWriteBlock()) {
                int offset = job.writes[job.writeCursor++];
                int y = job.layout.y(offset);
                job.chunk.getBlock(job.layout.x(offset) & 15, y, job.layout.z(offset) & 15)
                        .setBlockData(palette.data[job.cells.get(offset)], false);
                budget.recordBlock();
                blocksWritten++;
            }
            if (job.writeCursor < job.writeCount) return; // budget spent; resume next tick
            writeQueue.poll();
            job.writes = null;
            afterBlocks(job);
        }
    }

    private void afterBlocks(Job job) {
        if (job.blockEntities.isEmpty()) {
            complete(job);
        } else {
            job.phase = JobPhase.BLOCK_ENTITIES;
            job.blockEntityCursor = 0;
            blockEntityQueue.add(job);
        }
    }

    private void reconcileBlockEntities(WorkBudget budget) {
        while (!blockEntityQueue.isEmpty() && budget.canContinue()) {
            Job job = blockEntityQueue.peek();
            List<BlockEntityRecord> records = job.blockEntities;
            while (job.blockEntityCursor < records.size() && budget.canContinue()) {
                BlockEntityRecord record = records.get(job.blockEntityCursor++);
                try {
                    Block block = job.chunk.getBlock(record.x() & 15, record.y(), record.z() & 15);
                    BlockState live = block.getState();
                    if (!blockEntities.matches(live, record.data())) {
                        job.blockEntitiesChanged = true;
                        if (blockEntities.apply(live, record.data()) && live.update(true, false)) {
                            blockEntitiesRestored++;
                        } else {
                            blockEntityIssues++;
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    job.blockEntitiesChanged = true;
                    blockEntityIssues++;
                    logger.log(Level.WARNING, "Could not restore the block entity at " + record.x() + ","
                            + record.y() + "," + record.z() + " in map '" + mapId + "'", e);
                }
            }
            if (job.blockEntityCursor < records.size()) return;
            blockEntityQueue.poll();
            complete(job);
        }
    }

    private void complete(Job job) {
        job.phase = JobPhase.DONE;
        job.failures = 0; // retry budget is per round, not cumulative across rounds
        doneInRound++;
    }

    // ------------------------------------------------------------------ rounds

    private void startRound(List<Job> scope, boolean full) {
        round++;
        roundFull = full;
        scopeSize = scope.size();
        doneInRound = 0;
        for (Job job : scope) {
            job.blocksChanged = false;
            job.blockEntitiesChanged = false;
            if (job.chunk != null) {
                job.phase = JobPhase.LOADED;
                scanQueue.add(job);
            } else {
                job.phase = JobPhase.QUEUED;
                loadQueue.add(job);
            }
        }
    }

    private void evaluateRound() {
        if (phase != Phase.RUNNING || doneInRound < scopeSize) return;

        List<Job> redo = new ArrayList<>();
        boolean blocksDirty = false;
        for (Job job : jobs) {
            if (job.phase != JobPhase.DONE) continue;
            if (job.blocksChanged) blocksDirty = true;
            if (job.blocksChanged || job.blockEntitiesChanged) redo.add(job);
        }

        if (redo.isEmpty()) {
            if (roundFull || !options.fullFinalVerify()) {
                finish(Phase.SUCCEEDED, null);
            } else {
                startRound(jobs, true); // independent, write-free confirmation over every chunk
            }
            return;
        }
        if (round >= options.maxRounds()) {
            if (!blocksDirty && !options.strictBlockEntities()) {
                logger.warning("Arena '" + mapId + "' restored, but " + redo.size()
                        + " chunk(s) still report block entity differences; see earlier warnings.");
                finish(Phase.SUCCEEDED, null);
            } else {
                finish(Phase.FAILED, "restore did not converge after " + round + " rounds ("
                        + redo.size() + " chunk(s) still changing)");
            }
            return;
        }
        startRound(redo, false);
    }

    private void retry(Job job, JobPhase retryTo, String what, Throwable error) {
        job.failures++;
        if (retryTo == JobPhase.QUEUED) loadRetries++;
        else scanRetries++;
        if (job.failures > options.maxChunkRetries()) {
            finish(Phase.FAILED, what + " failed " + job.failures + " times for chunk " + job.pos
                    + (error == null ? "" : ": " + error));
            return;
        }
        if (error != null) {
            logger.log(Level.WARNING, "Arena restore: " + what + " failed for chunk " + job.pos
                    + " (attempt " + job.failures + "); retrying", error);
        }
        job.retryTo = retryTo;
        job.retryAtTick = tick + (2L << (2 * job.failures)); // 8, 32, 128 ticks of backoff
        job.phase = JobPhase.RETRY_WAIT;
        retryList.add(job);
    }

    // ------------------------------------------------------------------ lifecycle

    private boolean reject(String reason) {
        lastResult = result(RestoreResult.Outcome.REJECTED, reason);
        phase = Phase.REJECTED;
        // A rejected restore never verified the world, so a stale CLEAN marker must not survive it.
        if (integrity != null && mapId != null) integrity.mark(mapId, ArenaIntegrity.State.FAILED);
        logger.severe("Arena restore for map '" + mapId + "' rejected: " + reason);
        return false;
    }

    private void finish(Phase terminal, String reason) {
        stopCurrent(terminal, reason);
    }

    /** Ends the current restore (if any): releases tickets, drops queues, records the result. */
    private void stopCurrent(Phase terminal, String reason) {
        boolean wasRunning = phase == Phase.RUNNING;
        generation++;
        loadQueue.clear();
        scanQueue.clear();
        writeQueue.clear();
        blockEntityQueue.clear();
        retryList.clear();
        loadedEvents.clear();
        scannedEvents.clear();
        loading = 0;
        scanning = 0;
        List<TicketKey> stuck = tickets.releaseAll();
        if (!stuck.isEmpty()) {
            logger.warning("Arena restore could not release " + stuck.size()
                    + " chunk ticket(s); they stay held until the next restore retries them.");
        }
        if (!wasRunning) return;

        phase = terminal;
        RestoreResult.Outcome outcome = switch (terminal) {
            case SUCCEEDED -> RestoreResult.Outcome.SUCCESS;
            case FAILED -> RestoreResult.Outcome.FAILED;
            default -> RestoreResult.Outcome.CANCELLED;
        };
        lastResult = result(outcome, reason);
        if (integrity != null && mapId != null) {
            integrity.mark(mapId, switch (terminal) {
                case SUCCEEDED -> ArenaIntegrity.State.CLEAN;
                case FAILED -> ArenaIntegrity.State.FAILED;
                default -> ArenaIntegrity.State.DIRTY;
            });
        }
        if (terminal == Phase.FAILED) logger.severe("Arena restore for map '" + mapId + "' " + lastResult);
        else logger.info("Arena restore for map '" + mapId + "' " + lastResult);
        jobs = List.of();
        snapshot = null;
        palette = null;
    }

    private RestoreResult result(RestoreResult.Outcome outcome, String reason) {
        long wall = startNanos == 0 ? 0 : System.nanoTime() - startNanos;
        return new RestoreResult(outcome, reason, jobs.size(), round, blocksWritten,
                blockEntitiesRestored, blockEntityIssues, cellsCompared, cellsSkipped,
                loadRetries, scanRetries, mainNanos, wall);
    }

    private void resetCounters() {
        phase = Phase.IDLE;
        round = 0;
        scopeSize = 0;
        doneInRound = 0;
        tick = 0;
        startNanos = 0;
        mainNanos = 0;
        blocksWritten = 0;
        blockEntitiesRestored = 0;
        blockEntityIssues = 0;
        cellsCompared = 0;
        cellsSkipped = 0;
        loadRetries = 0;
        scanRetries = 0;
        jobs = List.of();
    }

    private ExecutorService executor() {
        if (executor == null) {
            int threads = Math.max(1, options.workerThreads());
            ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 30L, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(), runnable -> {
                        Thread thread = new Thread(runnable, "arena-restore-worker");
                        thread.setDaemon(true);
                        return thread;
                    });
            pool.allowCoreThreadTimeOut(true);
            executor = pool;
        }
        return executor;
    }

    // ------------------------------------------------------------------ tickets

    private void addTicket(TicketKey key) {
        World target = Bukkit.getWorld(key.worldId());
        if (target == null) throw new IllegalStateException("world " + key.worldId() + " is not loaded");
        target.addPluginChunkTicket(key.x(), key.z(), plugin);
    }

    private void removeTicket(TicketKey key) {
        World target = Bukkit.getWorld(key.worldId());
        if (target != null) target.removePluginChunkTicket(key.x(), key.z(), plugin);
    }
}
