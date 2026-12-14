package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.config.PluginSettings;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the arena tuning from a configuration section (for example {@code arena} in config.yml).
 * Missing keys take their defaults; wrong types fall back to the default; out-of-range values are
 * clamped. Every correction is returned as a warning for the log.
 */
public final class ArenaConfigLoader {

    private ArenaConfigLoader() {
    }

    public static ArenaConfig load(ConfigurationSection section, List<String> warnings) {
        List<String> notes = warnings == null ? new ArrayList<>() : warnings;
        ArenaConfig d = ArenaConfig.defaults();
        if (section == null) return ArenaConfig.clamped(d, notes);
        ArenaConfig raw = new ArenaConfig(
                section.getInt("restore.ms-per-tick", d.msPerTick()),
                section.getInt("restore.blocks-per-tick", d.blocksPerTick()),
                section.getInt("restore.chunks-per-tick", d.chunksPerTick()),
                section.getInt("restore.chunks-in-flight", d.chunksInFlight()),
                section.getInt("restore.scans-in-flight", d.scansInFlight()),
                section.getInt("restore.worker-threads", d.workerThreads()),
                section.getInt("restore.max-rounds", d.maxRounds()),
                section.getInt("restore.max-chunk-retries", d.maxChunkRetries()),
                section.getInt("restore.nms-section-threshold", d.nmsSectionThreshold()),
                section.getBoolean("protection.enabled", d.protectionEnabled()),
                section.getBoolean("restore.full-final-verify", d.fullFinalVerify()),
                section.getBoolean("restore.strict-block-entities", d.strictBlockEntities()));
        return ArenaConfig.clamped(raw, notes);
    }

    /**
     * Builds the arena config from the live {@link PluginSettings} (the {@code arena.*} keys),
     * then lets any keys present under the {@code arena:} section override/add the newer knobs.
     * Used at startup and on {@code /bg reload} so both paths clamp identically.
     */
    public static ArenaConfig load(PluginSettings live, ConfigurationSection arena, List<String> warnings) {
        List<String> notes = warnings == null ? new ArrayList<>() : warnings;
        ArenaConfig d = ArenaConfig.defaults();
        ArenaConfig base = live == null ? d : new ArenaConfig(
                live.restoreMsPerTick(), live.restoreBlocksPerTick(), live.restoreChunksPerTick(),
                d.chunksInFlight(), d.scansInFlight(), d.workerThreads(), d.maxRounds(),
                d.maxChunkRetries(), d.nmsSectionThreshold(), live.protectionEnabled(),
                d.fullFinalVerify(), d.strictBlockEntities());
        if (arena == null) return ArenaConfig.clamped(base, notes);
        ArenaConfig raw = new ArenaConfig(
                arena.getInt("restore.ms-per-tick", base.msPerTick()),
                arena.getInt("restore.blocks-per-tick", base.blocksPerTick()),
                arena.getInt("restore.chunks-per-tick", base.chunksPerTick()),
                arena.getInt("restore.chunks-in-flight", base.chunksInFlight()),
                arena.getInt("restore.scans-in-flight", base.scansInFlight()),
                arena.getInt("restore.worker-threads", base.workerThreads()),
                arena.getInt("restore.max-rounds", base.maxRounds()),
                arena.getInt("restore.max-chunk-retries", base.maxChunkRetries()),
                arena.getInt("restore.nms-section-threshold", base.nmsSectionThreshold()),
                arena.getBoolean("protection.enabled", base.protectionEnabled()),
                arena.getBoolean("restore.full-final-verify", base.fullFinalVerify()),
                arena.getBoolean("restore.strict-block-entities", base.strictBlockEntities()));
        return ArenaConfig.clamped(raw, notes);
    }
}
