package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.restore.WritePlanner;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;
import com.hizeric.battlegrounds.arena.snapshot.SnapshotDiff;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.kit.KitDefinition;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-core checks for the arena2 additions folded into the single-module build. */
class ArenaMergeTest {

    @Test
    void poiMatchingIsTokenBased() {
        assertFalse(WritePlanner.isPoiState("minecraft:bedrock"));
        assertTrue(WritePlanner.isPoiState("minecraft:red_bed"));
        assertTrue(WritePlanner.isPoiState("minecraft:chest[facing=north]"));
        assertFalse(WritePlanner.isPoiState("minecraft:stone"));
        assertTrue(WritePlanner.isPoiState("minecraft:oak_sign[rotation=0]"));
    }

    @Test
    void snapshotDiffCountsTransitionsAndIdentical() {
        ArenaSnapshot before = ArenaSnapshot.of("m", "w", 0, 60, 0, 0, 60, 1, 0L,
                List.of("minecraft:air", "minecraft:stone"),
                Map.of(new ChunkPos(0, 0), new short[]{0, 1}), List.of());
        ArenaSnapshot after = ArenaSnapshot.of("m", "w", 0, 60, 0, 0, 60, 1, 0L,
                List.of("minecraft:air", "minecraft:dirt"),
                Map.of(new ChunkPos(0, 0), new short[]{0, 1}), List.of());
        SnapshotDiff.Report report = SnapshotDiff.compare(before, after, 4);
        assertEquals(1, report.changedBlocks());
        assertEquals("minecraft:stone", report.topTransitions().get(0).from());
        assertEquals("minecraft:dirt", report.topTransitions().get(0).to());
        assertEquals(1, report.topTransitions().get(0).count());
        assertFalse(report.identical());

        SnapshotDiff.Report same = SnapshotDiff.compare(before, before, 4);
        assertTrue(same.identical());
        assertEquals(0, same.changedBlocks());
    }

    @Test
    void arenaConfigClampingBoundsValues() {
        ArenaConfig raw = new ArenaConfig(-5, 0, 999, 0, 0, 99, 0, -1, 0, true, true, false);
        List<String> warnings = new java.util.ArrayList<>();
        ArenaConfig clamped = ArenaConfig.clamped(raw, warnings);
        assertEquals(1, clamped.msPerTick());
        assertEquals(16, clamped.blocksPerTick());
        assertEquals(64, clamped.chunksPerTick());
        assertEquals(1, clamped.chunksInFlight());
        assertEquals(8, clamped.workerThreads());
        assertEquals(1, clamped.maxRounds());
        assertEquals(0, clamped.maxChunkRetries());
        assertEquals(1, clamped.nmsSectionThreshold());
        assertFalse(warnings.isEmpty());
    }

    @Test
    void loaderOverlaysArenaSectionOnLiveSettings() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("arena.restore.max-rounds", 9);
        config.set("arena.restore.blocks-per-tick", 8192);
        // Built directly (not defaults()) so the test needs no MockBukkit server for ItemStacks.
        PluginSettings live = new PluginSettings(1200, 15, true, true, 5, 256, 4, null,
                0, 10, new KitDefinition(null, null, null), List.of(), true, Set.of());
        List<String> warnings = new java.util.ArrayList<>();

        ArenaConfig built = ArenaConfigLoader.load(live, config.getConfigurationSection("arena"), warnings);

        assertEquals(9, built.maxRounds());
        assertEquals(8192, built.blocksPerTick());
        // Keys absent from the section fall back to the live settings, not ArenaConfig defaults.
        assertEquals(live.restoreMsPerTick(), built.msPerTick());
        assertEquals(live.restoreChunksPerTick(), built.chunksPerTick());
        assertEquals(live.protectionEnabled(), built.protectionEnabled());
    }

    @Test
    void plannerRoutesSmallChangesToApi() {
        ArenaSnapshot snapshot = ArenaSnapshot.of("m", "w", 0, 60, 0, 15, 60, 15, 0L,
                List.of("minecraft:air", "minecraft:stone"),
                Map.of(new ChunkPos(0, 0), new short[16 * 16]), List.of());
        boolean[] poi = WritePlanner.poiIndex(snapshot);
        Map<ChunkPos, short[]> ignored = new TreeMap<>();
        WritePlanner.SectionFacts facts = WritePlanner.facts(snapshot, new ChunkPos(0, 0), 8, -64,
                new BlockPosition(0, 60, 0), new BlockPosition(15, 60, 15), poi);
        assertEquals(WritePlanner.Route.API, WritePlanner.route(4, facts, 512));
    }
}
