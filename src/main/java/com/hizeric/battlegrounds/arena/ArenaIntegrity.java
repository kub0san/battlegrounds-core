package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.util.MapIds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Persisted answer to "does the arena world still equal its snapshot?", one marker per map in
 * {@code battleground/arena/<mapId>/integrity.state}.
 *
 * <p>The marker is what makes a server crash survivable: it flips to {@link State#DIRTY} the first
 * time anything inside the arena changes and only returns to {@link State#CLEAN} after a verified
 * restore, so a boot after a crash mid-round or mid-restore sees the truth instead of trusting a
 * valid-looking snapshot. A missing file means CLEAN (never used); an unreadable one means DIRTY
 * (fail safe). Writes only happen on a state change, so calling {@link #markDirty} from hot event
 * handlers costs one map lookup.</p>
 */
public final class ArenaIntegrity {

    public enum State { CLEAN, DIRTY, RESTORING, FAILED }

    private static final String FILE = "integrity.state";

    private final Path arenaRoot;
    private final Logger logger;
    private final Map<String, State> cache = new ConcurrentHashMap<>();

    public ArenaIntegrity(Path arenaRoot, Logger logger) {
        this.arenaRoot = arenaRoot;
        this.logger = logger;
    }

    public State state(String mapId) {
        String id = key(mapId);
        return cache.computeIfAbsent(id, this::read);
    }

    /** True when the arena may differ from its snapshot and must be restored before players deploy. */
    public boolean needsRestore(String mapId) {
        return state(mapId) != State.CLEAN;
    }

    /** CLEAN to DIRTY only; never downgrades RESTORING or FAILED. Cheap when already dirty. */
    public void markDirty(String mapId) {
        String id = key(mapId);
        if (cache.computeIfAbsent(id, this::read) == State.CLEAN) mark(id, State.DIRTY);
    }

    public void markClean(String mapId) {
        mark(mapId, State.CLEAN);
    }

    public void mark(String mapId, State state) {
        String id = key(mapId);
        State previous = cache.put(id, state);
        if (previous == state) return;
        try {
            write(id, state);
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not persist arena integrity '" + state + "' for map '" + id
                    + "'; a crash now would not be detected.", e);
        }
    }

    private static String key(String mapId) {
        String normalized = MapIds.normalize(mapId);
        if (!MapIds.isValid(normalized)) throw new IllegalArgumentException("unsafe arena map id: " + mapId);
        return normalized;
    }

    private Path file(String id) {
        return arenaRoot.resolve(id).resolve(FILE);
    }

    private State read(String id) {
        Path file = file(id);
        if (!Files.isRegularFile(file)) return State.CLEAN;
        try {
            return State.valueOf(Files.readString(file, StandardCharsets.UTF_8).trim());
        } catch (IOException | IllegalArgumentException e) {
            logger.warning("Arena integrity marker for map '" + id + "' is unreadable; treating the arena as dirty.");
            return State.DIRTY;
        }
    }

    private void write(String id, State state) throws IOException {
        Path target = file(id);
        Files.createDirectories(target.getParent());
        Path temp = target.resolveSibling(FILE + ".tmp");
        Files.writeString(temp, state.name(), StandardCharsets.UTF_8);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
