package com.hizeric.battlegrounds.arena;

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
}
