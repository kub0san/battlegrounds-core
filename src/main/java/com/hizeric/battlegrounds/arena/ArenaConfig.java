package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.config.PluginSettings;

import java.util.List;

/**
 * Every tunable of the arena engine as plain values. Loaded from config.yml by the API layer and
 * clamped here, so an out-of-range value degrades to a safe bound instead of breaking a restore.
 * There is deliberately no switch for the NMS writer: it is the default and is guarded at runtime.
 *
 * <p>{@code nmsSectionThreshold} only routes changed sections to the NMS writer. The NMS module is
 * not on the classpath in this build, so {@code SectionWriterLoader} returns null and the threshold
 * is inert: every section goes through the API writer.</p>
 */
public record ArenaConfig(
        int msPerTick,
        int blocksPerTick,
        int chunksPerTick,
        int chunksInFlight,
        int scansInFlight,
        int workerThreads,
        int maxRounds,
        int maxChunkRetries,
        int nmsSectionThreshold,
        boolean protectionEnabled,
        boolean fullFinalVerify,
        boolean strictBlockEntities) {

    public static ArenaConfig defaults() {
        return new ArenaConfig(8, 4000, 4, 8, 12, Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1)),
                5, 3, 512, true, true, false);
    }

    /** Clamps every numeric value into its allowed range, recording a warning for each change. */
    public static ArenaConfig clamped(ArenaConfig raw, List<String> warnings) {
        ArenaConfig d = defaults();
        ArenaConfig in = raw == null ? d : raw;
        return new ArenaConfig(
                range("restore.ms-per-tick", in.msPerTick(), 1, 50, warnings),
                range("restore.blocks-per-tick", in.blocksPerTick(),
                        PluginSettings.MIN_RESTORE_BLOCKS_PER_TICK, PluginSettings.MAX_RESTORE_BLOCKS_PER_TICK, warnings),
                range("restore.chunks-per-tick", in.chunksPerTick(), 1, 64, warnings),
                range("restore.chunks-in-flight", in.chunksInFlight(), 1, 64, warnings),
                range("restore.scans-in-flight", in.scansInFlight(), 1, 128, warnings),
                range("restore.worker-threads", in.workerThreads(), 1, 8, warnings),
                range("restore.max-rounds", in.maxRounds(), 1, 20, warnings),
                range("restore.max-chunk-retries", in.maxChunkRetries(), 0, 10, warnings),
                range("restore.nms-section-threshold", in.nmsSectionThreshold(), 1, 4096, warnings),
                in.protectionEnabled(),
                in.fullFinalVerify(),
                in.strictBlockEntities());
    }

    private static int range(String key, int value, int min, int max, List<String> warnings) {
        if (value < min || value > max) {
            int clamped = Math.max(min, Math.min(max, value));
            if (warnings != null) {
                warnings.add(key + "=" + value + " is outside [" + min + ", " + max + "]; using " + clamped);
            }
            return clamped;
        }
        return value;
    }
}
