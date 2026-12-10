package com.hizeric.battlegrounds.arena.restore;

import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.BlockEntityRecord;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot.ChunkPos;

import java.util.Locale;

/**
 * Decides, per changed section, which writer may touch it. Pure: no world access.
 *
 * <p>The NMS writer replaces a whole section's cells, so it is only allowed where that cannot touch
 * anything outside the region or anything the API writer handles better: the section must lie fully
 * inside the region on all three axes, hold no block entities, and hold no point-of-interest blocks.
 * Everything else, and every small change, goes through the API writer.</p>
 */
public final class WritePlanner {

    public enum Route { NONE, API, NMS }

    /**
     * Name tokens that mark a block as a point-of-interest or block entity. This is a conservative
     * stand-in for the registry check that spike S4 will replace: a false positive only costs speed
     * (the API writer is used), never correctness. Matching is by whole underscore-separated token
     * sequence, so {@code bed} matches {@code red_bed} but not {@code bedrock}.
     */
    private static final String[] POI_MARKERS = {
            "bed", "bell", "cauldron", "lectern", "composter", "beehive", "bee_nest", "smoker",
            "blast_furnace", "furnace", "barrel", "lodestone", "grindstone", "stonecutter", "loom",
            "smithing_table", "cartography_table", "fletching_table", "brewing_stand", "respawn_anchor",
            "nether_portal", "end_portal", "end_portal_frame", "end_gateway", "spawner", "trial_spawner",
            "vault", "sculk_sensor", "sculk_catalyst", "sculk_shrieker", "chest", "hopper", "dispenser",
            "dropper", "jukebox", "shulker_box", "sign", "skull", "head", "banner", "command_block",
            "decorated_pot", "chiseled_bookshelf", "crafter", "beacon", "campfire", "conduit",
            "enchanting_table", "daylight_detector", "comparator", "structure_block", "jigsaw",
            "suspicious_sand", "suspicious_gravel", "creaking_heart", "shelf"
    };

    private WritePlanner() {
    }

    public static boolean isPoiState(String state) {
        if (state == null) return false;
        String name = state.toLowerCase(Locale.ROOT);
        int bracket = name.indexOf('[');
        if (bracket >= 0) name = name.substring(0, bracket);
        int colon = name.indexOf(':');
        if (colon >= 0) name = name.substring(colon + 1);
        for (String marker : POI_MARKERS) {
            if (hasToken(name, marker)) return true;
        }
        return false;
    }

    /** True when {@code marker} appears in {@code name} bounded by string ends or underscores. */
    private static boolean hasToken(String name, String marker) {
        int from = 0;
        while (true) {
            int at = name.indexOf(marker, from);
            if (at < 0) return false;
            int end = at + marker.length();
            boolean startOk = at == 0 || name.charAt(at - 1) == '_';
            boolean endOk = end == name.length() || name.charAt(end) == '_';
            if (startOk && endOk) return true;
            from = at + 1;
        }
    }

    /** Per palette index: true when that state is a point-of-interest or special block. */
    public static boolean[] poiIndex(ArenaSnapshot snapshot) {
        boolean[] flags = new boolean[snapshot.palette().size()];
        for (int i = 0; i < flags.length; i++) flags[i] = isPoiState(snapshot.palette().get(i));
        return flags;
    }

    /** Facts about one section of one chunk that the route decision depends on. */
    public record SectionFacts(boolean fullXZ, boolean fullY, boolean hasBlockEntities, boolean hasPoi) {
    }

    /**
     * @param worldSection section index counted from the world's min height
     */
    public static SectionFacts facts(ArenaSnapshot snapshot, ChunkPos pos, int worldSection, int worldMinY,
                                     BlockPosition regionMin, BlockPosition regionMax, boolean[] poi) {
        int chunkMinX = pos.x() * ArenaSnapshot.CHUNK_SIZE;
        int chunkMinZ = pos.z() * ArenaSnapshot.CHUNK_SIZE;
        boolean fullXZ = chunkMinX >= regionMin.x() && chunkMinX + 15 <= regionMax.x()
                && chunkMinZ >= regionMin.z() && chunkMinZ + 15 <= regionMax.z();
        int sectionLo = worldMinY + (worldSection << 4);
        int sectionHi = sectionLo + 15;
        boolean fullY = sectionLo >= snapshot.minY() && sectionHi <= snapshot.maxY();

        boolean hasBe = false;
        for (BlockEntityRecord record : snapshot.blockEntitiesIn(pos)) {
            if (record.y() >= sectionLo && record.y() <= sectionHi) {
                hasBe = true;
                break;
            }
        }
        boolean hasPoi = false;
        if (!hasBe && poi != null) {
            ArenaSnapshot.ChunkCells cells = snapshot.chunkCellsView(pos);
            int xSpan = Math.min(snapshot.maxX(), chunkMinX + 15) - Math.max(snapshot.minX(), chunkMinX) + 1;
            int zSpan = Math.min(snapshot.maxZ(), chunkMinZ + 15) - Math.max(snapshot.minZ(), chunkMinZ) + 1;
            int layerSize = xSpan * zSpan;
            int yLo = Math.max(snapshot.minY(), sectionLo);
            int yHi = Math.min(snapshot.maxY(), sectionHi);
            int from = (yLo - snapshot.minY()) * layerSize;
            int to = (yHi - snapshot.minY() + 1) * layerSize;
            for (int i = from; i < to && !hasPoi; i++) hasPoi = poi[cells.get(i)];
        }
        return new SectionFacts(fullXZ, fullY, hasBe, hasPoi);
    }

    public static Route route(int changedCells, SectionFacts facts, int nmsThreshold) {
        if (changedCells <= 0) return Route.NONE;
        if (!facts.fullXZ() || !facts.fullY() || facts.hasBlockEntities() || facts.hasPoi()) return Route.API;
        return changedCells >= nmsThreshold ? Route.NMS : Route.API;
    }
}
