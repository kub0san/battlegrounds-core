package com.hizeric.battlegrounds.arena;

import org.bukkit.Location;

/** One named arena: its footprint and the point players are sent to when they deploy. */
public final class ArenaMap {

    private final String id;
    private final ArenaRegion region;
    private final Location spawn;

    public ArenaMap(String id, ArenaRegion region, Location spawn) {
        this.id = id;
        this.region = region;
        this.spawn = spawn == null ? null : spawn.clone();
    }

    public String id() {
        return id;
    }

    public ArenaRegion region() {
        return region;
    }

    /** A copy, so callers cannot move the stored deploy point. */
    public Location spawn() {
        return spawn == null ? null : spawn.clone();
    }

    public ArenaMap withRegion(ArenaRegion region) {
        return new ArenaMap(id, region, spawn);
    }

    public ArenaMap withSpawn(Location spawn) {
        return new ArenaMap(id, region, spawn);
    }
}
