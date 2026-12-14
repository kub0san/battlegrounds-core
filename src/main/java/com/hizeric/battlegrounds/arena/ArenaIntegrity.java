package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Persisted answer to "does the arena world still equal its snapshot?", one marker per map in
 * {@code <arenaRoot>/<mapId>/integrity.state}.
 *
 * <p>Flips to {@link State#DIRTY} on the first change inside the arena and returns to
 * {@link State#CLEAN} only after a verified restore or a confirmed capture, so a crash mid-round is
 * detectable at boot. A missing file means CLEAN; an unreadable one means DIRTY (fail safe).</p>
 */
public final class ArenaIntegrity {

    public enum State { CLEAN, DIRTY, RESTORING, FAILED }

    private static final String FILE = "integrity.state";
    private static final Pattern VALID_ID = Pattern.compile("[a-z0-9_-]{1,32}");

    private final Path arenaRoot;
    private final Logger logger;
    private final Map<String, State> cache = new ConcurrentHashMap<>();
    private final Function<String, State> reader = this::read;

    public ArenaIntegrity(Path arenaRoot, Logger logger) {
        this.arenaRoot = arenaRoot;
        this.logger = logger;
    }

    /** Map ids are lowercase, 1-32 chars of [a-z0-9_-]. Anything else is refused. */
    public static String key(String mapId) {
        String id = mapId == null ? "" : mapId.trim().toLowerCase(Locale.ROOT);
        if (!VALID_ID.matcher(id).matches()) throw new IllegalArgumentException("unsafe arena map id: " + mapId);
        return id;
    }

    public State state(String mapId) {
        return cache.computeIfAbsent(key(mapId), reader);
    }

    public boolean needsRestore(String mapId) {
        return state(mapId) != State.CLEAN;
    }

    /** CLEAN to DIRTY only; never downgrades RESTORING or FAILED. Cheap when already dirty. */
    public void markDirty(String mapId) {
        // Hot path: called from block-event handlers. An already-normalized id that is cached and not
        // CLEAN needs nothing, and costs one map lookup.
        State cached = mapId == null ? null : cache.get(mapId);
        if (cached != null && cached != State.CLEAN) return;
        String id = key(mapId);
        if (cache.computeIfAbsent(id, reader) == State.CLEAN) mark(id, State.DIRTY);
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
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        ArenaSnapshotStore.syncDirectory(target.getParent());
    }
}
