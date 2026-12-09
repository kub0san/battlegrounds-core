package com.hizeric.battlegrounds.arena;

import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.EvokerFangs;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Vehicle;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;

import java.util.Set;

/**
 * Removes round leftovers from the arena around capture/restore. Players are never touched.
 *
 * <p>The sweep is an allowlist, not a blanket delete, so it cannot wipe entities that belong to
 * other plugins:</p>
 * <ul>
 *   <li>always removed: dropped items, XP orbs, projectiles, mobs, vehicles, primed TNT, falling
 *       blocks, effect clouds and evoker fangs (except NPCs marked with the {@code NPC} metadata
 *       key that Citizens and similar plugins use);</li>
 *   <li>decorative entities ({@link #FURNITURE_TYPES}) are removed only when they are untagged
 *       <em>and</em> persistent, i.e. something a player placed during the round. Tagged
 *       furniture survives, and non-persistent displays (the usual shape of plugin holograms) are
 *       left alone.</li>
 * </ul>
 *
 * <p>Uses a bounding-box query, so only entities in chunks the arena overlaps are visited. Sweep
 * before capture, before restore and again after a verified restore (by then every arena chunk is
 * loaded, so entities from previously unloaded chunks are visible).</p>
 */
public final class EntitySweeper {

    private static final NamespacedKey FURNITURE = new NamespacedKey("battlegrounds", "arena-furniture");

    /** Decorative entity types that a capture blesses as part of the map. */
    public static final Set<EntityType> FURNITURE_TYPES = Set.of(
            EntityType.ARMOR_STAND, EntityType.ITEM_FRAME, EntityType.GLOW_ITEM_FRAME,
            EntityType.PAINTING, EntityType.ITEM_DISPLAY, EntityType.BLOCK_DISPLAY,
            EntityType.TEXT_DISPLAY, EntityType.MARKER, EntityType.INTERACTION);

    private EntitySweeper() {
    }

    public static int sweep(ArenaRegion region) {
        if (region == null) return 0;
        World world = region.world();
        if (world == null) return 0;

        int removed = 0;
        // The query returns a snapshot collection, so removing while iterating is safe.
        for (Entity entity : world.getNearbyEntities(box(region))) {
            if (!shouldSweep(entity)) continue;
            Location at = entity.getLocation();
            if (!region.containsBlock(at.getBlockX(), at.getBlockY(), at.getBlockZ())) continue;
            entity.remove();
            removed++;
        }
        return removed;
    }

    static boolean shouldSweep(Entity entity) {
        if (entity instanceof Player) return false;
        if (isFurniture(entity)) return false;
        if (entity.hasMetadata("NPC")) return false;
        if (FURNITURE_TYPES.contains(entity.getType())) return entity.isPersistent();
        return entity instanceof Item
                || entity instanceof ExperienceOrb
                || entity instanceof Projectile
                || entity instanceof Mob
                || entity instanceof Vehicle
                || entity instanceof TNTPrimed
                || entity instanceof FallingBlock
                || entity instanceof AreaEffectCloud
                || entity instanceof EvokerFangs;
    }

    /** Tags decorative entities inside the region so future sweeps preserve them. */
    public static int tagFurniture(ArenaRegion region) {
        if (region == null) return 0;
        World world = region.world();
        if (world == null) return 0;
        int tagged = 0;
        for (Entity entity : world.getNearbyEntities(box(region))) {
            if (!FURNITURE_TYPES.contains(entity.getType())) continue;
            Location at = entity.getLocation();
            if (!region.containsBlock(at.getBlockX(), at.getBlockY(), at.getBlockZ())) continue;
            markFurniture(entity);
            tagged++;
        }
        return tagged;
    }

    /** Marks an entity as part of the arena set dressing so the sweeper leaves it alone. */
    public static void markFurniture(Entity entity) {
        if (entity instanceof PersistentDataHolder holder) {
            holder.getPersistentDataContainer().set(FURNITURE, PersistentDataType.BYTE, (byte) 1);
        }
    }

    public static boolean isFurniture(Entity entity) {
        if (!(entity instanceof PersistentDataHolder holder)) return false;
        Byte flag = holder.getPersistentDataContainer().get(FURNITURE, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    private static BoundingBox box(ArenaRegion region) {
        return new BoundingBox(
                region.min().x(), region.min().y(), region.min().z(),
                region.max().x() + 1.0, region.max().y() + 1.0, region.max().z() + 1.0);
    }
}
