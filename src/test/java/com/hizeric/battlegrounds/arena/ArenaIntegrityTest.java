package com.hizeric.battlegrounds.arena;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The integrity marker is the only thing that reopens an arena, so it must fail closed. */
class ArenaIntegrityTest {

    @TempDir
    Path tempDir;

    private ArenaIntegrity integrity() {
        return new ArenaIntegrity(tempDir, Logger.getLogger("test"));
    }

    @Test
    void missingMarkerMeansClean() {
        assertEquals(ArenaIntegrity.State.CLEAN, integrity().state("default"));
    }

    @Test
    void markSurvivesANewInstance() {
        integrity().markDirty("default");

        ArenaIntegrity reloaded = integrity();
        assertEquals(ArenaIntegrity.State.DIRTY, reloaded.state("default"));
        assertTrue(reloaded.needsRestore("default"));
    }

    @Test
    void markCleanReopensAndPersists() {
        ArenaIntegrity integrity = integrity();
        integrity.markDirty("default");
        integrity.markClean("default");

        assertFalse(integrity.needsRestore("default"));
        assertEquals(ArenaIntegrity.State.CLEAN, integrity().state("default"));
    }

    @Test
    void markDirtyNeverDowngradesRestoringOrFailed() {
        ArenaIntegrity integrity = integrity();
        integrity.mark("default", ArenaIntegrity.State.RESTORING);
        integrity.markDirty("default");
        assertEquals(ArenaIntegrity.State.RESTORING, integrity.state("default"));

        integrity.mark("default", ArenaIntegrity.State.FAILED);
        integrity.markDirty("default");
        assertEquals(ArenaIntegrity.State.FAILED, integrity.state("default"));
    }

    @Test
    void unreadableMarkerIsDirty() throws IOException {
        Path marker = tempDir.resolve("default").resolve("integrity.state");
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "not-a-state", StandardCharsets.UTF_8);

        ArenaIntegrity integrity = integrity();
        assertEquals(ArenaIntegrity.State.DIRTY, integrity.state("default"));
        assertTrue(integrity.needsRestore("default"));
    }

    @Test
    void unsafeMapIdIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> integrity().state("../escape"));
        assertThrows(IllegalArgumentException.class, () -> ArenaIntegrity.key("a".repeat(33)));
    }
}
