package com.hizeric.battlegrounds.command;

import com.hizeric.battlegrounds.arena.ArenaProtection;
import com.hizeric.battlegrounds.arena.ArenaReadiness;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.ArenaStore;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.EntitySweeper;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshot;
import com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStore;
import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import com.hizeric.battlegrounds.gui.GuiService;
import com.hizeric.battlegrounds.round.EndReason;
import com.hizeric.battlegrounds.round.RoundService;
import com.hizeric.battlegrounds.round.RoundState;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The single {@code /bg} command (alias {@code /battleground}) on Paper's Brigadier lifecycle.
 * Permissions are checked at the action, not only at entry.
 */
public final class BgCommand implements BasicCommand {

    private final JavaPlugin plugin;
    private final RoundService rounds;
    private final ArenaStore arenaStore;
    private final ArenaSnapshotStore snapshotStore;
    private final SettingsHolder settings;
    private final ArenaProtection protection;
    private final ArenaStatus arenaStatus;
    private final GuiService gui;
    private final Map<UUID, Corner> pos1 = new HashMap<>();
    private final Map<UUID, Corner> pos2 = new HashMap<>();

    private record Corner(World world, BlockPosition position) {
    }

    public BgCommand(JavaPlugin plugin, RoundService rounds, ArenaStore arenaStore,
                     ArenaSnapshotStore snapshotStore, SettingsHolder settings,
                     ArenaProtection protection, ArenaStatus arenaStatus, GuiService gui) {
        this.plugin = plugin;
        this.rounds = rounds;
        this.arenaStore = arenaStore;
        this.snapshotStore = snapshotStore;
        this.settings = settings;
        this.protection = protection;
        this.arenaStatus = arenaStatus;
        this.gui = gui;
    }

    @Override
    public boolean canUse(CommandSender sender) {
        return sender.hasPermission("battlegrounds.use");
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        execute(source.getSender(), args);
    }

    /** Entry point shared by the Brigadier adapter and tests. */
    public void execute(CommandSender sender, String[] args) {
        if (args.length == 0) {
            help(sender);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help" -> help(sender);
            case "join" -> join(sender);
            case "leave" -> leave(sender);
            case "market" -> market(sender);
            case "loadout" -> loadout(sender);
            case "round" -> round(sender, args);
            case "restore" -> restore(sender);
            case "map" -> map(sender, args);
            case "pos1" -> corner(sender, true);
            case "pos2" -> corner(sender, false);
            case "setregion" -> setRegion(sender);
            case "setspawn" -> setSpawn(sender);
            case "sethub" -> setHub(sender);
            case "reload" -> reload(sender);
            default -> help(sender);
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            return List.of("help", "join", "leave", "market", "loadout", "round", "restore", "map",
                    "pos1", "pos2", "setregion", "setspawn", "sethub", "reload");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("round")) {
            return List.of("start", "end", "settime");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("map")) {
            List<String> ids = new ArrayList<>(arenaStore.mapIds());
            ids.add("capture");
            return ids;
        }
        return List.of();
    }

    // ------------------------------------------------------------------ actions

    private void help(CommandSender sender) {
        msg(sender, "<gray>Battlegrounds commands:");
        msg(sender, "<white>/bg join <gray>- enter the round");
        msg(sender, "<white>/bg leave <gray>- return to the hub");
        msg(sender, "<white>/bg market <gray>- spend round credits");
        msg(sender, "<white>/bg loadout <gray>- arrange round equipment");
        if (!sender.hasPermission("battlegrounds.admin")) return;
        msg(sender, "<white>/bg round start|end|settime <seconds>");
        msg(sender, "<white>/bg restore <gray>- retry a locked arena");
        msg(sender, "<white>/bg map [id] <gray>- list or switch maps");
        msg(sender, "<white>/bg map capture <gray>- save the active map snapshot");
        msg(sender, "<white>/bg pos1 | pos2 | setregion");
        msg(sender, "<white>/bg setspawn | sethub | reload");
    }

    private void join(CommandSender sender) {
        if (!requireUse(sender)) return;
        Player player = playerSender(sender);
        if (player != null) rounds.join(player);
    }

    private void leave(CommandSender sender) {
        if (!requireUse(sender)) return;
        Player player = playerSender(sender);
        if (player != null) rounds.leave(player);
    }

    private void market(CommandSender sender) {
        if (!requireUse(sender)) return;
        Player player = playerSender(sender);
        if (player != null && gui != null) gui.openMarket(player);
    }

    private void loadout(CommandSender sender) {
        if (!requireUse(sender)) return;
        Player player = playerSender(sender);
        if (player != null && gui != null) gui.openLoadout(player);
    }

    private void round(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) return;
        if (args.length < 2) {
            msg(sender, "<yellow>/bg round start|end|settime <seconds>");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "start" -> {
                if (!rounds.startRound()) {
                    msg(sender, "<red>The round cannot start (arena not ready or already running).");
                }
            }
            case "end" -> rounds.endRound(EndReason.ADMIN);
            case "settime" -> {
                int seconds = args.length > 2 ? parseInt(args[2]) : -1;
                if (seconds < 0 || !rounds.setRemaining(seconds)) {
                    msg(sender, "<red>Usage: /bg round settime <seconds> (live round only)");
                }
            }
            default -> msg(sender, "<yellow>/bg round start|end|settime <seconds>");
        }
    }

    private void restore(CommandSender sender) {
        if (!requireAdmin(sender)) return;
        if (!rounds.retryRestore()) {
            msg(sender, "<red>Nothing to restore: only a locked arena can be retried.");
        } else {
            msg(sender, "<green>Restore retried.");
        }
    }

    private void map(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "<gray>Maps: <white>" + String.join(", ", arenaStore.mapIds())
                    + " <gray>(active: <white>" + arenaStore.activeMapId()
                    + "<gray>, readiness: <white>" + arenaStatus.readiness() + "<gray>)");
            return;
        }
        if (args[1].equalsIgnoreCase("capture")) {
            capture(sender);
            return;
        }
        if (!requireAdmin(sender)) return;
        if (rounds.round().state() != RoundState.IDLE) {
            msg(sender, "<red>Maps can only be switched while idle.");
            return;
        }
        if (!arenaStore.switchTo(args[1])) {
            msg(sender, "<red>Unknown map or the arena file could not be saved: " + args[1]);
            return;
        }
        rounds.reload();
        msg(sender, "<green>Active map: <white>" + arenaStore.activeMapId());
    }

    private void capture(CommandSender sender) {
        if (!requireAdmin(sender)) return;
        RoundState state = rounds.round().state();
        if (state != RoundState.IDLE && state != RoundState.LOCKED) {
            msg(sender, "<red>Capture is only allowed while idle or locked.");
            return;
        }
        ArenaRegion region = arenaStore.region();
        if (region == null || region.world() == null) {
            msg(sender, "<red>No arena region, or its world is not loaded.");
            return;
        }
        if (anyPlayerInside(region)) {
            msg(sender, "<red>A player is inside the arena; move everyone out first.");
            return;
        }

        String mapId = arenaStore.activeMapId();
        try {
            // Capture loads every arena chunk; tag furniture afterwards so entities in chunks
            // that were unloaded at command time are visible.
            ArenaSnapshot captured = snapshotStore.capture(mapId, region);
            EntitySweeper.tagFurniture(region);
            EntitySweeper.sweep(region);
            arenaStatus.invalidate();
            ArenaReadiness readiness = arenaStatus.refresh();
            if (readiness == ArenaReadiness.READY) {
                // Publish the baseline first; activate protection only for a validated snapshot,
                // and only outside a locked arena (a locked arena re-activates after its restore).
                if (rounds.round().state() == RoundState.IDLE) protection.reload(captured);
                msg(sender, "<green>Captured map '<white>" + mapId + "<green>'.");
            } else {
                msg(sender, "<yellow>Captured, but the snapshot does not validate (" + readiness
                        + "); protection was left unchanged.");
            }
            if (rounds.round().state() == RoundState.LOCKED) {
                msg(sender, "<yellow>Run /bg restore to reconcile the arena.");
            }
        } catch (IOException e) {
            msg(sender, "<red>Capture failed: " + e.getMessage());
        }
    }

    private void corner(CommandSender sender, boolean first) {
        if (!requireAdmin(sender)) return;
        Player player = playerSender(sender);
        if (player == null) return;
        Location at = player.getLocation();
        Corner corner = new Corner(player.getWorld(),
                new BlockPosition(at.getBlockX(), at.getBlockY(), at.getBlockZ()));
        (first ? pos1 : pos2).put(player.getUniqueId(), corner);
        msg(sender, "<green>Set " + (first ? "pos1" : "pos2") + " to <white>"
                + corner.position().x() + ", " + corner.position().y() + ", " + corner.position().z());
    }

    private void setRegion(CommandSender sender) {
        if (!requireAdmin(sender)) return;
        Player player = playerSender(sender);
        if (player == null || blockedWhileLive(sender)) return;

        Corner a = pos1.get(player.getUniqueId());
        Corner b = pos2.get(player.getUniqueId());
        if (a == null || b == null || !a.world().equals(b.world())) {
            msg(sender, "<red>Set pos1 and pos2 in the same world first.");
            return;
        }
        if (!arenaStore.setRegion(arenaStore.activeMapId(), a.world(), a.position(), b.position())) {
            msg(sender, "<red>Could not save arena.yml.");
            return;
        }
        arenaStatus.invalidate();
        msg(sender, "<green>Region saved. Capture the map again.");
    }

    private void setSpawn(CommandSender sender) {
        if (!requireAdmin(sender)) return;
        Player player = playerSender(sender);
        if (player == null || blockedWhileLive(sender)) return;
        ArenaRegion region = arenaStore.region();
        Location at = player.getLocation();
        if (region == null || !region.contains(at)) {
            msg(sender, "<red>The deploy spawn must be inside the arena region (same world and bounds).");
            return;
        }
        if (!arenaStore.setSpawn(arenaStore.activeMapId(), at)) {
            msg(sender, "<red>Could not save arena.yml.");
            return;
        }
        arenaStatus.invalidate();
        msg(sender, "<green>Deploy spawn saved.");
    }

    private void setHub(CommandSender sender) {
        if (!requireAdmin(sender)) return;
        Player player = playerSender(sender);
        if (player == null || blockedWhileLive(sender)) return;
        Location at = player.getLocation();
        ArenaRegion region = arenaStore.region();
        if (region != null && region.contains(at)) {
            msg(sender, "<red>The hub must be outside the arena footprint.");
            return;
        }
        var config = plugin.getConfig();
        String prevWorld = config.getString("hub.world", "");
        double prevX = config.getDouble("hub.x", 0.5);
        double prevY = config.getDouble("hub.y", 64.0);
        double prevZ = config.getDouble("hub.z", 0.5);
        double prevYaw = config.getDouble("hub.yaw", 0.0);
        double prevPitch = config.getDouble("hub.pitch", 0.0);
        config.set("hub.world", at.getWorld() == null ? "" : at.getWorld().getName());
        config.set("hub.x", at.getX());
        config.set("hub.y", at.getY());
        config.set("hub.z", at.getZ());
        config.set("hub.yaw", (double) at.getYaw());
        config.set("hub.pitch", (double) at.getPitch());
        try {
            config.save(new java.io.File(plugin.getDataFolder(), "config.yml"));
        } catch (IOException e) {
            // Persist-or-revert: memory must never claim a hub that did not reach disk.
            config.set("hub.world", prevWorld);
            config.set("hub.x", prevX);
            config.set("hub.y", prevY);
            config.set("hub.z", prevZ);
            config.set("hub.yaw", prevYaw);
            config.set("hub.pitch", prevPitch);
            msg(sender, "<red>Could not save config.yml; hub unchanged.");
            return;
        }
        settings.set(PluginSettings.from(config, plugin.getLogger()));
        msg(sender, "<green>Hub point saved.");
    }

    private void reload(CommandSender sender) {
        if (!requireAdmin(sender)) return;
        if (!rounds.reload()) {
            msg(sender, "<red>Reload is only allowed while the arena is idle.");
            return;
        }
        msg(sender, "<green>Reloaded.");
    }

    // ------------------------------------------------------------------ helpers

    private boolean blockedWhileLive(CommandSender sender) {
        RoundState state = rounds.round().state();
        if (state == RoundState.RUNNING || state == RoundState.RESTORING) {
            msg(sender, "<red>Not while a round is running or restoring.");
            return true;
        }
        return false;
    }

    private boolean requireUse(CommandSender sender) {
        if (sender.hasPermission("battlegrounds.use")) return true;
        msg(sender, "<red>You lack permission.");
        return false;
    }

    private boolean requireAdmin(CommandSender sender) {
        if (sender.hasPermission("battlegrounds.admin")) return true;
        msg(sender, "<red>You lack permission.");
        return false;
    }

    private Player playerSender(CommandSender sender) {
        if (sender instanceof Player player) return player;
        msg(sender, "<red>This action needs a player.");
        return null;
    }

    private static boolean anyPlayerInside(ArenaRegion region) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (region.containsHorizontal(player.getLocation())) return true;
        }
        return false;
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static void msg(CommandSender sender, String miniMessage) {
        sender.sendMessage(MiniMessage.miniMessage().deserialize(miniMessage));
    }
}
