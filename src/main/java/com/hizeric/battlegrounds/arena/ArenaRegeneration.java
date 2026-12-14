package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.restore.ArenaRestoreEngine;
import com.hizeric.battlegrounds.arena.restore.RestoreHandle;
import com.hizeric.battlegrounds.arena.restore.RestoreResult;
import com.hizeric.battlegrounds.arena.restore.SectionWriter;
import com.hizeric.battlegrounds.arena.restore.blockentity.BlockEntityRegistry;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Composition root. Wires the store, integrity marker, status, protection, capture service and
 * restore engine together, so the plugin only calls {@link #start} and {@link #shutdown}.
 *
 * <p>Layout, matching the existing plugin: {@code <battleground>/arena.yml} holds the maps, and
 * {@code <battleground>/arena/<mapId>/} holds {@code snapshot.bin} and {@code integrity.state}.</p>
 *
 * <p>Configuration lives in an {@link AtomicReference} handed to the engine/protection as a
 * supplier, so {@code /bg reload} (idle only) can hot-swap it; the engine snapshots it per
 * restore, so a live restore is never perturbed.</p>
 *
 * <p>Protection is kept in step automatically: it is pointed at the active snapshot at start, after
 * every verified restore, and after a confirmed capture.</p>
 */
public final class ArenaRegeneration {

    private final JavaPlugin plugin;
    private final AtomicReference<ArenaConfig> config;
    private final ArenaStore store;
    private final ArenaSnapshotStore snapshots;
    private final ArenaIntegrity integrity;
    private final ArenaStatus status;
    private final ArenaProtection protection;
    private final ArenaCaptureService capture;
    private final ArenaRestoreEngine engine;
    private final SectionWriter writer;

    private ArenaRegeneration(JavaPlugin plugin, AtomicReference<ArenaConfig> config, ArenaStore store,
                              ArenaSnapshotStore snapshots, ArenaIntegrity integrity, ArenaStatus status,
                              ArenaProtection protection, ArenaCaptureService capture,
                              ArenaRestoreEngine engine, SectionWriter writer) {
        this.plugin = plugin;
        this.config = config;
        this.store = store;
        this.snapshots = snapshots;
        this.integrity = integrity;
        this.status = status;
        this.protection = protection;
        this.capture = capture;
        this.engine = engine;
        this.writer = writer;
    }

    /**
     * @param battlegroundFolder the plugin's {@code battleground} data folder (holds arena.yml)
     * @param arena              the {@code arena} configuration section, or null for defaults
     */
    public static ArenaRegeneration start(JavaPlugin plugin, File battlegroundFolder, ConfigurationSection arena) {
        Logger logger = plugin.getLogger();
        List<String> warnings = new ArrayList<>();
        ArenaConfig config = ArenaConfigLoader.load(arena, warnings);
        return start(plugin, battlegroundFolder, config, warnings);
    }

    /** Like {@link #start(JavaPlugin, File, ConfigurationSection)} but with an already-built config. */
    public static ArenaRegeneration start(JavaPlugin plugin, File battlegroundFolder, ArenaConfig config,
                                          List<String> warnings) {
        Logger logger = plugin.getLogger();
        for (String warning : warnings) logger.warning("arena config: " + warning);

        ArenaStore store = new ArenaStore(plugin, battlegroundFolder);
        store.load();
        Path arenaRoot = new File(battlegroundFolder, "arena").toPath();
        ArenaSnapshotStore snapshots = new ArenaSnapshotStore(arenaRoot, logger, BlockEntityRegistry.withDefaults());
        ArenaIntegrity integrity = new ArenaIntegrity(arenaRoot, logger);
        snapshots.setIntegrity(integrity);
        ArenaStatus status = new ArenaStatus(store, snapshots, integrity);

        AtomicReference<ArenaConfig> configRef = new AtomicReference<>(config);
        ArenaProtection protection = new ArenaProtection(configRef::get, store::region, plugin);
        protection.attachIntegrity(integrity, store::activeMapId);
        plugin.getServer().getPluginManager().registerEvents(protection, plugin);
        snapshots.setProtection(protection);

        SectionWriter writer = SectionWriterLoader.load(logger);
        ArenaRestoreEngine engine = new ArenaRestoreEngine(plugin, configRef::get,
                BlockEntityRegistry.withDefaults(), integrity, writer,
                () -> refreshProtection(protection, snapshots, store, logger));
        ArenaCaptureService capture = new ArenaCaptureService(snapshots, integrity, 60_000L);

        refreshProtection(protection, snapshots, store, logger);
        if (status.needsRestore()) {
            logger.warning("Arena '" + store.activeMapId() + "' is " + status.integrityState()
                    + ": it may differ from its snapshot. Restore it before starting a round.");
        }
        return new ArenaRegeneration(plugin, configRef, store, snapshots, integrity, status,
                protection, capture, engine, writer);
    }

    private static void refreshProtection(ArenaProtection protection, ArenaSnapshotStore snapshots,
                                          ArenaStore store, Logger logger) {
        ArenaSnapshot snapshot = null;
        try {
            if (store.region() != null) snapshot = snapshots.load(store.activeMapId());
        } catch (IOException | RuntimeException e) {
            logger.log(Level.WARNING, "Could not load the active arena snapshot for protection", e);
        }
        protection.reload(snapshot);
    }

    /** Re-points protection at the active map's snapshot (also clears player-placed overrides). */
    public void reloadProtection() {
        refreshProtection(protection, snapshots, store, plugin.getLogger());
    }

    public void shutdown() {
        protection.setRestoreInProgress(false, null); // unregisters the freeze listener if one is live
        engine.shutdown();
        if (writer != null) writer.disable("plugin disabled");
    }

    // ------------------------------------------------------------------ capture

    /** Stages a capture of the given map and returns the preview. Evacuate the arena first. */
    public ArenaCaptureService.Pending stageCapture(String mapId, boolean force) throws IOException {
        ArenaRegion region = store.region(mapId);
        if (region == null) throw new IllegalStateException("map '" + mapId + "' has no region");
        return capture.stage(mapId, region, force);
    }

    /** Promotes the staged capture and refreshes status and protection. */
    public void confirmCapture(String mapId) throws IOException {
        capture.confirm(mapId);
        status.invalidate();
        if (ArenaIntegrity.key(mapId).equals(store.activeMapId())) reloadProtection();
    }

    public void cancelCapture(String mapId) throws IOException {
        capture.cancel(mapId);
    }

    // ------------------------------------------------------------------ accessors

    public ArenaStore store() {
        return store;
    }

    public ArenaSnapshotStore snapshots() {
        return snapshots;
    }

    public ArenaIntegrity integrity() {
        return integrity;
    }

    public ArenaStatus status() {
        return status;
    }

    public ArenaCaptureService capture() {
        return capture;
    }

    public ArenaProtection protection() {
        return protection;
    }

    public RestoreHandle restore() {
        return engine;
    }

    public ArenaConfig config() {
        return config.get();
    }

    /** Hot-swaps the live config read by the engine/protection suppliers (idle reload only). */
    public void replaceConfig(ArenaConfig newConfig) {
        config.set(Objects.requireNonNull(newConfig, "newConfig"));
    }

    /** Admin status, one line each. Safe to call from the main thread at any time. */
    public List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        lines.add("active map: " + store.activeMapId());
        lines.add("readiness: " + status.readiness() + " (" + status.reason() + ")");
        lines.add("integrity: " + status.integrityState() + (status.needsRestore() ? " (restore required)" : ""));
        lines.add("writer: " + engine.writerName() + (engine.canaryPassed() ? ", canary passed" : ""));
        RestoreResult last = engine.lastResult();
        lines.add("last restore: " + (last == null ? "none this session" : last.toString()));
        return lines;
    }
}
