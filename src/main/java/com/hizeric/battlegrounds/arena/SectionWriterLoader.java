package com.hizeric.battlegrounds.arena;

import com.hizeric.battlegrounds.arena.restore.SectionWriter;
import org.bukkit.Bukkit;

import java.util.logging.Logger;

/**
 * Loads the NMS section writer when the server is a supported version and the NMS module is on the
 * classpath. Any failure (missing class, unsupported version, linkage error) returns null, and the
 * engine runs on the API writer. There is no configuration switch: availability is the only gate.
 */
public final class SectionWriterLoader {

    static final String NMS_CLASS = "com.hizeric.battlegrounds.arena.nms.NmsSectionWriter";

    /** Version prefixes the NMS writer was built and verified against. Extend when a version is verified. */
    static final String[] SUPPORTED_PREFIXES = {"1.21.11", "26.1", "26.2", "26.3"};

    private SectionWriterLoader() {
    }

    public static SectionWriter load(Logger logger) {
        String version = Bukkit.getMinecraftVersion();
        boolean supported = false;
        for (String prefix : SUPPORTED_PREFIXES) {
            // "26.1" matches 26.1, 26.1.2 and 26.1-rc1, but never 26.10
            if (version.equals(prefix) || version.startsWith(prefix + ".") || version.startsWith(prefix + "-")) {
                supported = true;
            }
        }
        if (!supported) {
            logger.info("Arena restore: Minecraft " + version + " has no verified NMS writer; using the API writer.");
            return null;
        }
        try {
            Class<?> type = Class.forName(NMS_CLASS);
            SectionWriter writer = (SectionWriter) type.getDeclaredConstructor().newInstance();
            logger.info("Arena restore: NMS section writer loaded for Minecraft " + version + ".");
            return writer;
        } catch (ClassNotFoundException e) {
            logger.info("Arena restore: NMS module not present; using the API writer.");
        } catch (Throwable t) {
            logger.warning("Arena restore: NMS writer failed to load (" + t + "); using the API writer.");
        }
        return null;
    }
}
