package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.ArenaConfig;
import com.hizeric.battlegrounds.arena.ArenaIntegrity;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.restore.ChunkWork.Policy;
import com.hizeric.battlegrounds.arena.restore.ChunkWork.TicketLedger;
import com.hizeric.battlegrounds.arena.restore.ChunkWork.WorkBudget;
import com.hizeric.battlegrounds.arena.restore.WritePlanner.Route;
import com.hizeric.battlegrounds.arena.restore.blockentity.BlockEntityRegistry;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.BlockEntityRecord;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkCells;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotValidator;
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
import java.util.Arrays;
import java.util.BitSet;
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
 * Restores an arena to its snapshot with a main-thread cost that tracks what changed.
 *
 * <ol>
 *   <li><b>Load.</b> Arena chunks are ticketed and loaded asynchronously, bounded in flight.</li>
 *   <li><b>Scan (worker).</b> The main thread copies a loaded chunk; a worker diffs the copy against
 *       the snapshot with {@link ChunkDiff}, skipping air sections without reading cells.</li>
 *   <li><b>Plan.</b> For each changed section, {@link WritePlanner} picks the API writer, or the
 *       section writer (NMS) where whole-section replacement is safe.</li>
 *   <li><b>Write (main thread, budgeted).</b> NMS sections are written whole, once, with a canary on
 *       the first one of the session; everything else is written cell by cell through the API.</li>
 *   <li><b>Block entities (main thread).</b> Item containers and signs/skulls are compared
 *       semantically and re-applied when they differ.</li>
 *   <li><b>Rounds.</b> Changed chunks are re-scanned. Success requires a complete clean round over
 *       every chunk, so it always means an independent verification passed.</li>
 * </ol>
 *
 * <p>Engine state is touched only on the main thread. Load and scan results cross threads through
 * concurrent queues tagged with a generation, so a cancelled restore can never be corrupted by a late
 * result. Fail-closed: exhausted retries, a vanished world, or non-convergence fail the restore.</p>
 */
public final class ArenaRestoreEngine implements RestoreHandle {

    private enum Phase { IDLE, RUNNING, SUCCEEDED, FAILED, REJECTED, CANCELLED }

    private enum JobPhase { QUEUED, LOADING, LOADED, SCANNING, WRITING, BLOCK_ENTITIES, DONE, RETRY_WAIT }

    /** One NMS-written cell counts as 1/16 of an API-written cell against the per-tick block cap. */
    private static final int NMS_CELL_WEIGHT_DIVISOR = 16;

    private static final byte NO_WRITE = 0;
    private static final byte API = 1;
    private static final byte NMS = 2;

    private record TicketKey(UUID worldId, int x, int z) {
    }

    private static final class Job {
        final ChunkPos pos;
        final ChunkCells cells;
        final ChunkDiff.Layout layout;
        final List<BlockEntityRecord> blockEntities;
        final byte[] routes;
        final boolean[] nmsDone;
        BitSet oldSpecial = new BitSet();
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
        boolean nmsTouched;

        Job(ArenaSnapshot snapshot, ChunkPos pos, int sectionCount) {
            this.pos = pos;
            this.cells = snapshot.chunkCellsView(pos);
            this.layout = ChunkDiff.Layout.of(snapshot, pos);
            this.blockEntities = snapshot.blockEntitiesIn(pos);
            this.routes = new byte[sectionCount];
            this.nmsDone = new boolean[sectionCount];
        }
    }

    private record Loaded(int generation, Job job, Chunk chunk, Throwable error) {
    }

    private record Scanned(int generation, Job job, ChunkDiff.Result result, Throwable error) {
    }

    private final Plugin plugin;
    private final Logger logger;
    private final Supplier<ArenaConfig> config;
    private final BlockEntityRegistry blockEntities;
    private final ArenaIntegrity integrity;
    private final SectionWriter nms;
    private final Runnable onVerified;
    private final RestoreCanary canary = new RestoreCanary();
    private final ConcurrentLinkedQueue<Loaded> loadedEvents = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Scanned> scannedEvents = new ConcurrentLinkedQueue<>();
    private final TicketLedger<TicketKey> tickets;
    private ExecutorService executor;

    private volatile int generation;
    private Phase phase = Phase.IDLE;
    private RestoreResult lastResult;

    // Per-restore state (main thread only).
    private ArenaConfig cfg;
    private String mapId;
    private World world;
    private ArenaSnapshot snapshot;
    private PaletteBlockData palette;
    private boolean[] poi;
    private int worldMinY;
    private int sectionCount;
    private List<Job> jobs = List.of();
    private final ArrayDeque<Job> loadQueue = new ArrayDeque<>();
    private final ArrayDeque<Job> scanQueue = new ArrayDeque<>();
    private final ArrayDeque<Job> writeQueue = new ArrayDeque<>();
    private final ArrayDeque<Job> blockEntityQueue = new ArrayDeque<>();
    private final List<Job> retryList = new ArrayList<>();
    private int loading;
    private int scanning;
    private int round;
    private int scopeSize;
    private int doneInRound;
    private long tick;
    private long startNanos;
    private long mainNanos;
    private long blocksWritten;
    private long nmsSections;
    private int blockEntitiesRestored;
    private int blockEntityIssues;
    private long cellsCompared;
    private long cellsSkipped;
    private int loadRetries;
    private int scanRetries;

    public ArenaRestoreEngine(Plugin plugin, Supplier<ArenaConfig> config, BlockEntityRegistry blockEntities,
                              ArenaIntegrity integrity, SectionWriter nms) {
        this(plugin, config, blockEntities, integrity, nms, null);
    }

    /** @param onVerified run on the main thread after a restore succeeds (for example: refresh protection) */
    public ArenaRestoreEngine(Plugin plugin, Supplier<ArenaConfig> config, BlockEntityRegistry blockEntities,
                              ArenaIntegrity integrity, SectionWriter nms, Runnable onVerified) {
        this.onVerified = onVerified;
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.config = config;
        this.blockEntities = blockEntities;
        this.integrity = integrity;
        this.nms = nms;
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
        ArenaSnapshotValidator.ValidationResult validation = ArenaSnapshotValidator.validate(
                mapId, snapshot, region.min(), region.max(),
                new ArenaSnapshotValidator.WorldInfo(world.getUID(), world.getName(),
                        world.getMinHeight(), world.getMaxHeight()),
                state -> {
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

        this.cfg = config.get();
        this.world = world;
        this.snapshot = snapshot;
        this.worldMinY = world.getMinHeight();
        this.sectionCount = (world.getMaxHeight() - worldMinY + 15) >> 4;
        this.poi = WritePlanner.poiIndex(snapshot);
        List<Job> created = new ArrayList<>(snapshot.chunkPositions().size());
        for (ChunkPos pos : snapshot.chunkPositions()) created.add(new Job(snapshot, pos, sectionCount));
        this.jobs = created;
        this.startNanos = System.nanoTime();
        this.phase = Phase.RUNNING;
        if (integrity != null) integrity.mark(mapId, ArenaIntegrity.State.RESTORING);
        startRound(jobs);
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
    public boolean restoreSucceeded() {
        return phase == Phase.SUCCEEDED;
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

    /** Name of the section writer in use, for status output. */
    public String writerName() {
        return nms != null && nms.enabled() ? nms.name() : "API";
    }

    /** True once the NMS writer's first-section canary has passed in this session. */
    public boolean canaryPassed() {
        return !canary.pending() && !canary.failed();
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
        Policy policy = Policy.from(cfg);
        WorkBudget budget = new WorkBudget(policy.msPerTick(), policy.blocksPerTick(), policy.chunksPerTick(), null);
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
            // Invariant: generation changes only in stopCurrent/beginRestore, which zero loading/
            // scanning, so a stale event owns no slot in the current counters and must not decrement
            // them (that would steal a slot from a load of the new restore). Keep the two in step.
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
            // Same generation invariant as drainLoaded: stale events own no current slot.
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
                job.oldSpecial = result.specialSections();
                planSections(job);
                job.phase = JobPhase.WRITING;
                writeQueue.add(job);
            } else {
                afterBlocks(job);
            }
        }
    }

    /** Decides, per changed section, which writer touches it. Main thread, once per scan result. */
    private void planSections(Job job) {
        int[] changed = new int[sectionCount];
        for (int i = 0; i < job.writeCount; i++) {
            changed[(job.layout.y(job.writes[i]) - worldMinY) >> 4]++;
        }
        BlockPosition min = new BlockPosition(snapshot.minX(), snapshot.minY(), snapshot.minZ());
        BlockPosition max = new BlockPosition(snapshot.maxX(), snapshot.maxY(), snapshot.maxZ());
        Arrays.fill(job.routes, NO_WRITE);
        Arrays.fill(job.nmsDone, false);
        // The snapshot says what the section SHOULD hold; the live world may hold more. A tile entity
        // the players added (a chest, a sign) must not be orphaned by a whole-section swap, so any
        // section with a live block entity, or a special block at a mismatching cell, stays on the API.
        BitSet occupied = null; // computed on first need: most chunks never have a fast-path candidate
        for (int section = 0; section < sectionCount; section++) {
            if (changed[section] == 0) continue;
            WritePlanner.SectionFacts facts = WritePlanner.facts(snapshot, job.pos, section, worldMinY, min, max, poi);
            Route route = WritePlanner.route(changed[section], facts, cfg.nmsSectionThreshold());
            if (route == Route.NMS && nms != null && nms.enabled() && !job.oldSpecial.get(section)) {
                if (occupied == null) {
                    occupied = new BitSet();
                    for (BlockState live : job.chunk.getTileEntities(false)) {
                        occupied.set((live.getY() - worldMinY) >> 4);
                    }
                }
                job.routes[section] = occupied.get(section) ? API : NMS;
            } else {
                job.routes[section] = API;
            }
        }
    }

    private void startLoads(WorkBudget budget) {
        while (loading < cfg.chunksInFlight() && !loadQueue.isEmpty() && budget.canStartChunk()) {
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
        while (scanning < cfg.scansInFlight() && !scanQueue.isEmpty() && budget.canStartChunk()) {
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
                    scannedEvents.add(new Scanned(gen, job, ChunkDiff.scan(target, job.pos, minY, comparer), null));
                } catch (Throwable t) {
                    scannedEvents.add(new Scanned(gen, job, null, t));
                }
            });
        }
    }

    private void applyWrites(WorkBudget budget) {
        while (!writeQueue.isEmpty() && budget.canContinue()) {
            Job job = writeQueue.peek();
            while (job.writeCursor < job.writeCount) {
                int offset = job.writes[job.writeCursor];
                int section = (job.layout.y(offset) - worldMinY) >> 4;
                if (job.routes[section] == NMS) {
                    if (!job.nmsDone[section]) {
                        if (!budget.canWriteBlock()) return;
                        int written = writeNmsSection(job, section);
                        if (written < 0) {
                            job.routes[section] = API; // refused: the API writer handles this section
                            continue;
                        }
                        job.nmsDone[section] = true;
                        job.nmsTouched = true;
                        nmsSections++;
                        // A whole-section cell is far cheaper than an API write (no physics, no packets),
                        // so it is charged a fraction of the per-tick block cap. The millisecond guard
                        // still bounds real main-thread time. Calibrate NMS_CELL_WEIGHT_DIVISOR from the
                        // Phase 0 benchmark; charging full price would cap this path at one section a tick.
                        budget.recordBlocks(Math.max(1, written / NMS_CELL_WEIGHT_DIVISOR));
                        blocksWritten += written;
                    }
                    job.writeCursor++; // every cell of this section is now correct
                    continue;
                }
                if (!budget.canWriteBlock()) return;
                Block block = job.chunk.getBlock(job.layout.x(offset) & 15, job.layout.y(offset),
                        job.layout.z(offset) & 15);
                block.setBlockData(palette.data[job.cells.get(offset)], false);
                budget.recordBlock();
                blocksWritten++;
                job.writeCursor++;
            }
            writeQueue.poll();
            job.writes = null;
            afterBlocks(job);
        }
    }

    /** Whole-section NMS write plus the session canary. Returns cells written, or -1 to refuse. */
    private int writeNmsSection(Job job, int section) {
        if (nms == null || !nms.enabled()) return -1;
        int layer = job.layout.spanX() * job.layout.spanZ();
        if (layer != 256) return -1; // the NMS contract needs a full 16x16 footprint
        int sectionLo = worldMinY + (section << 4);
        int cellBase = (sectionLo - snapshot.minY()) * layer;
        int written;
        try {
            written = nms.writeSection(job.chunk, section, cellBase, layer, job.cells, palette);
        } catch (RuntimeException | LinkageError e) {
            nms.disable("section write failed: " + e);
            logger.log(Level.WARNING, "NMS section writer failed; falling back to the API writer", e);
            return -1;
        }
        if (written < 0) return -1;
        if (canary.pending()) {
            if (!canary.verify(job.chunk, section, worldMinY, cellBase, layer, job.cells, palette)) {
                nms.disable("canary mismatch at chunk " + job.pos + " section " + section);
                logger.severe("NMS canary failed at chunk " + job.pos + " section " + section
                        + "; the NMS writer is disabled for this session and the rounds will repair the section.");
                job.blocksChanged = true;
            }
        }
        return written;
    }

    private void afterBlocks(Job job) {
        if (job.nmsTouched) {
            try {
                nms.finishChunk(job.chunk);
            } catch (RuntimeException | LinkageError e) {
                nms.disable("finishChunk failed: " + e);
                logger.log(Level.WARNING, "NMS finishChunk failed; the NMS writer is disabled", e);
                job.blocksChanged = true;
            }
            job.nmsTouched = false;
        }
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
                    BlockState live = job.chunk.getBlock(record.x() & 15, record.y(), record.z() & 15).getState();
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

    private void startRound(List<Job> scope) {
        round++;
        scopeSize = scope.size();
        doneInRound = 0;
        for (Job job : scope) {
            job.blocksChanged = false;
            job.blockEntitiesChanged = false;
            job.nmsTouched = false;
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
            if (scopeSize == jobs.size() || !cfg.fullFinalVerify()) {
                finish(Phase.SUCCEEDED, null);
            } else {
                startRound(jobs); // independent, write-free confirmation over every chunk
            }
            return;
        }
        if (round >= cfg.maxRounds()) {
            if (!blocksDirty && !cfg.strictBlockEntities()) {
                logger.warning("Arena '" + mapId + "' restored, but " + redo.size()
                        + " chunk(s) still report block entity differences; see earlier warnings.");
                finish(Phase.SUCCEEDED, null);
            } else {
                finish(Phase.FAILED, "restore did not converge after " + round + " rounds ("
                        + redo.size() + " chunk(s) still changing)");
            }
            return;
        }
        startRound(redo);
    }

    private void retry(Job job, JobPhase retryTo, String what, Throwable error) {
        job.failures++;
        if (retryTo == JobPhase.QUEUED) loadRetries++;
        else scanRetries++;
        if (job.failures > cfg.maxChunkRetries()) {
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
        if (!wasRunning) {
            // Release a snapshot/palette left by a rejected (never-running) restore too.
            jobs = List.of();
            snapshot = null;
            palette = null;
            return;
        }

        phase = terminal;
        RestoreResult.Outcome outcome = switch (terminal) {
            case SUCCEEDED -> RestoreResult.Outcome.SUCCESS;
            case FAILED -> RestoreResult.Outcome.FAILED;
            default -> RestoreResult.Outcome.CANCELLED;
        };
        lastResult = result(outcome, reason);
        // A verified restore is not yet a reopened arena: RoundService marks CLEAN only after its
        // post-restore readiness check, so a later failure cannot leave CLEAN behind a LOCKED round.
        if (integrity != null && mapId != null && terminal != Phase.SUCCEEDED) {
            integrity.mark(mapId, terminal == Phase.FAILED
                    ? ArenaIntegrity.State.FAILED : ArenaIntegrity.State.DIRTY);
        }
        if (terminal == Phase.FAILED) logger.severe("Arena restore for map '" + mapId + "' " + lastResult);
        else logger.info("Arena restore for map '" + mapId + "' " + lastResult);
        if (terminal == Phase.SUCCEEDED && onVerified != null) {
            try {
                onVerified.run();
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Arena restore completion hook failed", e);
            }
        }
        jobs = List.of();
        snapshot = null;
        palette = null;
    }

    private RestoreResult result(RestoreResult.Outcome outcome, String reason) {
        long wall = startNanos == 0 ? 0 : System.nanoTime() - startNanos;
        return new RestoreResult(outcome, reason, jobs.size(), round, blocksWritten,
                blockEntitiesRestored, blockEntityIssues, cellsCompared, cellsSkipped,
                loadRetries, scanRetries, mainNanos, wall, (int) nmsSections);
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
        nmsSections = 0;
        blockEntitiesRestored = 0;
        blockEntityIssues = 0;
        cellsCompared = 0;
        cellsSkipped = 0;
        loadRetries = 0;
        scanRetries = 0;
        jobs = List.of();
        snapshot = null;
        palette = null;
        // Zeroed here as well as in stopCurrent so the generation invariant above holds locally.
        loading = 0;
        scanning = 0;
    }

    private ExecutorService executor() {
        if (executor == null) {
            int threads = Math.max(1, cfg.workerThreads());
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
