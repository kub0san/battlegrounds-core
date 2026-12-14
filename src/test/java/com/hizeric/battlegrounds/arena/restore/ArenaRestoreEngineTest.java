package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.ArenaConfig;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lifecycle hygiene: rejected restores release state; a new restore starts with zeroed counters. */
class ArenaRestoreEngineTest {

    private ArenaRestoreEngine engine;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        Plugin plugin = MockBukkit.createMockPlugin();
        engine = new ArenaRestoreEngine(plugin, ArenaConfig::defaults, null, null, null);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void rejectedRestoreReleasesSnapshotAndPalette() throws Exception {
        ArenaSnapshot stale = staleSnapshot();
        setField("snapshot", stale);
        setField("palette", PaletteBlockData.parse(stale));

        assertFalse(engine.beginRestore(null, "m", null));

        assertNull(getField("snapshot"));
        assertNull(getField("palette"));
        assertTrue(engine.restoreFailed());
        assertFalse(engine.restoreSucceeded());
    }

    @Test
    void beginAfterInflightWorkZeroesCounters() throws Exception {
        setField("loading", 3);
        setField("scanning", 2);

        assertFalse(engine.beginRestore(null, "m", null));

        assertEquals(0, getField("loading"));
        assertEquals(0, getField("scanning"));
    }

    private static ArenaSnapshot staleSnapshot() {
        short[] cells = new short[ArenaSnapshot.cellCount(0, 60, 0, 15, 61, 15, 0, 0)];
        return ArenaSnapshot.of("m", "w", 0, 60, 0, 15, 61, 15, 1L,
                List.of("minecraft:air"), Map.of(new ChunkPos(0, 0), cells), List.of());
    }

    private void setField(String name, Object value) throws Exception {
        Field field = ArenaRestoreEngine.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(engine, value);
    }

    private Object getField(String name) throws Exception {
        Field field = ArenaRestoreEngine.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(engine);
    }
}
