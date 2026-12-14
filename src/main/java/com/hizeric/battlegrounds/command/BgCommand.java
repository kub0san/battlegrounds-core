package com.hizeric.battlegrounds.command;

import com.hizeric.battlegrounds.arena.ArenaCaptureService;
import com.hizeric.battlegrounds.arena.ArenaMapIds;
import com.hizeric.battlegrounds.arena.ArenaProtection;
import com.hizeric.battlegrounds.arena.ArenaReadiness;
import com.hizeric.battlegrounds.arena.ArenaRegeneration;
import com.hizeric.battlegrounds.arena.ArenaRegion;
import com.hizeric.battlegrounds.arena.ArenaStatus;
import com.hizeric.battlegrounds.arena.ArenaStore;
import com.hizeric.battlegrounds.arena.BlockPosition;
import com.hizeric.battlegrounds.arena.EntitySweeper;
import com.hizeric.battlegrounds.arena.WorldEditSelection;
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
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
public final class BgCommand implements BasicCommand, Listener {

    private final JavaPlugin plugin;
    private final RoundService rounds;
    private final ArenaStore arenaStore;
    private final ArenaSnapshotStore snapshotStore;
    private final SettingsHolder settings;
    private final ArenaProtection protection;
    private final ArenaStatus arenaStatus;
    private final ArenaRegeneration arena;
    private final GuiService gui;
    private final Map<UUID, Corner> pos1 = new HashMap<>();
    private final Map<UUID, Corner> pos2 = new HashMap<>();
    private final NamespacedKey wandKey;

    private record Corner(World world, BlockPosition position) {
    }

    private record CaptureResult(ArenaSnapshot snapshot, ArenaReadiness readiness) {
    }

    public BgCommand(JavaPlugin plugin, RoundService rounds, ArenaStore arenaStore,
                     ArenaSnapshotStore snapshotStore, SettingsHolder settings,
                     ArenaProtection protection, ArenaStatus arenaStatus, ArenaRegeneration arena,
                     GuiService gui) {
        this.plugin = plugin;
        this.rounds = rounds;
        this.arenaStore = arenaStore;
        this.snapshotStore = snapshotStore;
        this.settings = settings;
        this.protection = protection;
        this.arenaStatus = arenaStatus;
        this.arena = arena;
        this.gui = gui;
        this.wandKey = new NamespacedKey(plugin, "selection_wand");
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
            case "arena" -> arenaCmd(sender, args);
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
            return List.of("help", "join", "leave", "market", "loadout", "round", "restore", "map", "arena",
                    "pos1", "pos2", "setregion", "setspawn", "sethub", "reload");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("round")) {
            return List.of("start", "end", "settime");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("map")) {
            List<String> ids = new ArrayList<>(arenaStore.mapIds());
            ids.add("capture");
            ids.add("set");
            return ids;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("arena")) {
            return List.of("status", "capture");
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("arena") && args[1].equalsIgnoreCase("capture")) {
            return List.of("stage", "confirm", "cancel");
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
        msg(sender, "<white>/bg map set [name] <gray>- create a map from your selection (wand given if none)");
        msg(sender, "<white>/bg map capture <gray>- save the active map snapshot");
        msg(sender, "<white>/bg arena status <gray>- integrity, writer and last restore");
        msg(sender, "<white>/bg arena capture stage|confirm|cancel <gray>- preview a capture, then promote it");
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
        if (args[1].equalsIgnoreCase("set")) {
            mapSet(sender, args);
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
        boolean switched = arenaStore.switchTo(args[1]);
        clearSelection(sender);
        if (!switched) {
            msg(sender, "<red>Unknown map or the arena file could not be saved: " + args[1]);
            return;
        }
        rounds.reload();
        msg(sender, "<green>Active map: <white>" + arenaStore.activeMapId());
    }

    private void capture(CommandSender sender) {
        if (!requireAdmin(sender)) return;
        RoundState state = rounds.round().state();
        if (state != RoundState.IDLE) {
            if (state == RoundState.LOCKED) {
                msg(sender, "<red>The arena is locked (unverified): a plain capture would replace the "
                        + "baseline with a half-restored world. Use <white>/bg arena capture stage force<red> "
                        + "then <white>confirm<red> to recover deliberately.");
            } else {
                msg(sender, "<red>Capture is only allowed while idle.");
            }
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
            CaptureResult captured = captureActiveSnapshot();
            if (captured.readiness() == ArenaReadiness.READY) {
                msg(sender, "<green>Captured map '<white>" + mapId + "<green>'.");
            } else {
                msg(sender, "<yellow>Captured, but the snapshot does not validate (" + captured.readiness()
                        + "); protection was left unchanged.");
            }
        } catch (IOException | IllegalStateException e) {
            // IllegalStateException: palette overflow (>65535 states) in the snapshot store.
            msg(sender, "<red>Capture failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ arena status / staged capture

    private void arenaCmd(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) return;
        if (arena == null) {
            msg(sender, "<red>Arena subsystem is not available.");
            return;
        }
        if (args.length < 2) {
            for (String line : arena.statusLines()) msg(sender, "<gray>" + line.replace("<", "\\<"));
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "status" -> {
                for (String line : arena.statusLines()) msg(sender, "<gray>" + line.replace("<", "\\<"));
            }
            case "capture" -> arenaCapture(sender, args);
            default -> msg(sender, "<yellow>Usage: /bg arena status|capture stage|confirm|cancel");
        }
    }

    private void arenaCapture(CommandSender sender, String[] args) {
        if (args.length < 3) {
            msg(sender, "<yellow>Usage: /bg arena capture stage|confirm|cancel [force]");
            return;
        }
        String mapId = arenaStore.activeMapId();
        RoundState state = rounds.round().state();
        try {
            switch (args[2].toLowerCase(Locale.ROOT)) {
                case "stage" -> {
                    if (state != RoundState.IDLE && state != RoundState.LOCKED) {
                        msg(sender, "<red>Staged capture is only allowed while idle or locked.");
                        return;
                    }
                    boolean force = args.length > 3 && args[3].equalsIgnoreCase("force");
                    ArenaCaptureService.Pending pending = arena.stageCapture(mapId, force);
                    msg(sender, "<white>Staged capture for '<white>" + mapId + "<white>': " + pending.comparisonNote());
                    if (pending.report() != null) {
                        var report = pending.report();
                        msg(sender, "<gray>Changed blocks: <white>" + report.changedBlocks());
                        if (report.changedBlocks() > 0) {
                            msg(sender, "<gray>Bounds of changes: <white>" + report.changedMin()
                                    + " .. " + report.changedMax());
                            for (var t : report.topTransitions()) {
                                msg(sender, "<gray>  " + t.from() + " -> " + t.to() + " x" + t.count());
                            }
                        }
                        var be = report.blockEntities();
                        msg(sender, "<gray>Block entities: <white>+" + be.added() + " -" + be.removed()
                                + " ~" + be.changed());
                    }
                    msg(sender, "<gray>Confirm with <white>/bg arena capture confirm<gray> (auto-expires).");
                    if (state == RoundState.LOCKED) {
                        msg(sender, "<yellow>Arena stays locked; run <white>/bg restore<yellow> after confirming.");
                    }
                }
                case "confirm" -> {
                    if (state != RoundState.IDLE && state != RoundState.LOCKED) {
                        msg(sender, "<red>Confirming a staged capture is only allowed while idle or locked.");
                        return;
                    }
                    arena.confirmCapture(mapId);
                    msg(sender, "<green>Staged capture promoted for '<white>" + mapId + "<green>'.");
                }
                case "cancel" -> {
                    // Cancel stays ungated: discarding a staged capture is harmless mid-round.
                    arena.cancelCapture(mapId);
                    msg(sender, "<green>Staged capture discarded for '<white>" + mapId + "<green>'.");
                }
                default -> msg(sender, "<yellow>Usage: /bg arena capture stage|confirm|cancel [force]");
            }
        } catch (IOException | IllegalStateException e) {
            msg(sender, "<red>" + e.getMessage());
        }
    }

    /** Captures the active map's snapshot; protection is repointed only for a validated, idle arena. */
    private CaptureResult captureActiveSnapshot() throws IOException {
        ArenaRegion region = arenaStore.region();
        // Capture loads every arena chunk; tag furniture afterwards so entities in chunks
        // that were unloaded at command time are visible.
        ArenaSnapshot captured = snapshotStore.capture(arenaStore.activeMapId(), region);
        snapshotStore.preload(arenaStore.activeMapId()); // the save dropped the cached decode
        EntitySweeper.tagFurniture(region);
        EntitySweeper.sweep(region);
        arenaStatus.invalidate();
        ArenaReadiness readiness = arenaStatus.refresh();
        if (readiness == ArenaReadiness.READY && rounds.round().state() == RoundState.IDLE) {
            protection.reload(captured);
        }
        return new CaptureResult(captured, readiness);
    }

    /** Creates a new map from the resolved selection, then captures it. Existing maps are never overwritten. */
    private void mapSet(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) return;
        Player player = playerSender(sender);
        if (player == null) return;
        if (rounds.round().state() != RoundState.IDLE) {
            msg(sender, "<red>Maps can only be created while idle.");
            return;
        }
        if (args.length > 3) {
            msg(sender, "<yellow>Usage: /bg map set [name]");
            return;
        }
        String name = args.length == 3 ? ArenaMapIds.normalize(args[2]) : ArenaMapIds.DEFAULT_MAP_ID;
        if (!ArenaMapIds.isValid(name)) {
            msg(sender, "<red>Invalid map name '<white>" + args[2] + "<red>' (1-32 chars: lowercase letters, digits, _ -).");
            return;
        }
        if (arenaStore.mapIds().contains(name)) {
            msg(sender, "<red>Map '<white>" + name + "<red>' already exists.");
            return;
        }
        String rerun = "/bg map set " + name;

        Corner a = null;
        Corner b = null;
        if (WorldEditSelection.enabled()) {
            WorldEditSelection.Result result = WorldEditSelection.read(player, plugin.getLogger());
            if (result.status() == WorldEditSelection.Status.OK) {
                a = new Corner(result.world(), result.pos1());
                b = new Corner(result.world(), result.pos2());
                pos1.put(player.getUniqueId(), a);
                pos2.put(player.getUniqueId(), b);
            } else if (result.status() == WorldEditSelection.Status.NONE) {
                msg(sender, "<yellow>WorldEdit detected: select a cuboid region first (<white>//wand<yellow>, "
                        + "left-click pos1, right-click pos2), then run <white>" + rerun);
                return;
            } else {
                msg(sender, "<yellow>WorldEdit selection unreadable; using the battlegrounds selection instead.");
            }
        }
        if (a == null) {
            a = pos1.get(player.getUniqueId());
            b = pos2.get(player.getUniqueId());
        }
        if (a == null || b == null || !a.world().equals(b.world())) {
            if (!WorldEditSelection.enabled()) {
                boolean hadWand = hasWand(player);
                if (!hadWand) giveWand(player);
                msg(sender, "<green>" + (hadWand ? "Use your selection wand" : "Selection wand given")
                        + "<green>: left-click sets pos1, right-click sets pos2.");
            } else {
                msg(sender, "<yellow>Set pos1 and pos2 first (<white>/bg pos1<yellow>, <white>/bg pos2<yellow>).");
            }
            msg(sender, "<gray>Then run <white>" + rerun);
            return;
        }
        ArenaRegion candidate = new ArenaRegion(a.world().getUID(), a.world().getName(),
                a.position(), b.position());
        if (anyPlayerInside(candidate)) {
            msg(sender, "<red>Someone is inside the selection; step outside the footprint and re-run <white>"
                    + rerun + "<red>.");
            return;
        }
        if (!arenaStore.setRegion(name, a.world(), a.position(), b.position())) {
            clearSelection(player);
            msg(sender, "<red>Could not save arena.yml; map '<white>" + name + "<red>' was not created.");
            return;
        }
        clearSelection(player);
        if (!arenaStore.switchTo(name)) {
            msg(sender, "<yellow>Map '<white>" + name + "<yellow>' created but could not be made active; run <white>/bg map "
                    + name + "<yellow>.");
            return;
        }
        rounds.reload();
        try {
            captureActiveSnapshot();
        } catch (IOException | IllegalStateException e) {
            msg(sender, "<yellow>Map '<white>" + name + "<yellow>' created and active, but capture failed: "
                    + e.getMessage() + " - retry with <white>/bg map capture<yellow>.");
            return;
        }
        msg(sender, "<green>Created and captured map '<white>" + name + "<green>'.");
        msg(sender, "<gray>Next: stand at the deploy point and run <white>/bg setspawn<gray>, then <white>/bg reload<gray>.");
    }

    private void corner(CommandSender sender, boolean first) {
        if (!requireAdmin(sender)) return;
        Player player = playerSender(sender);
        if (player == null) return;
        Location at = player.getLocation();
        setCorner(player, first, player.getWorld(),
                new BlockPosition(at.getBlockX(), at.getBlockY(), at.getBlockZ()));
    }

    private void setCorner(Player player, boolean first, World world, BlockPosition position) {
        (first ? pos1 : pos2).put(player.getUniqueId(), new Corner(world, position));
        msg(player, "<green>Set " + (first ? "pos1" : "pos2") + " to <white>"
                + position.x() + ", " + position.y() + ", " + position.z());
        if (pos1.containsKey(player.getUniqueId()) && pos2.containsKey(player.getUniqueId())) {
            msg(player, "<gray>Both corners set - run <white>/bg map set [name]<gray> to create the map.");
        }
    }

    // ------------------------------------------------------------------ selection wand

    @EventHandler(priority = EventPriority.HIGH)
    public void onWandInteract(PlayerInteractEvent event) {
        // event.getItem() is the stack in the hand that fired this event, so each hand is
        // handled once and a non-admin keeps the normal interaction.
        if (!isWand(event.getItem())) return;
        if (event.getClickedBlock() == null) return;
        Player player = event.getPlayer();
        if (!player.hasPermission("battlegrounds.admin")) return;
        event.setCancelled(true);
        event.setUseItemInHand(Event.Result.DENY);
        event.setUseInteractedBlock(Event.Result.DENY);
        var block = event.getClickedBlock();
        BlockPosition position = new BlockPosition(block.getX(), block.getY(), block.getZ());
        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            setCorner(player, true, block.getWorld(), position);
        } else if (event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            setCorner(player, false, block.getWorld(), position);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        pos1.remove(id);
        pos2.remove(id);
    }

    private void clearSelection(CommandSender sender) {
        if (sender instanceof Player player) {
            pos1.remove(player.getUniqueId());
            pos2.remove(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWandBreak(BlockBreakEvent event) {
        var inventory = event.getPlayer().getInventory();
        if (isWand(inventory.getItemInMainHand()) || isWand(inventory.getItemInOffHand())) {
            event.setCancelled(true);
        }
    }

    private boolean isWand(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(wandKey, PersistentDataType.BYTE);
    }

    private boolean hasWand(Player player) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (isWand(item)) return true;
        }
        return isWand(player.getInventory().getItemInOffHand());
    }

    private void giveWand(Player player) {
        ItemStack wand = new ItemStack(Material.WOODEN_AXE);
        var meta = wand.getItemMeta();
        meta.displayName(Component.text("Battlegrounds selection wand", NamedTextColor.GOLD));
        meta.lore(List.of(
                Component.text("Left-click: set pos1", NamedTextColor.GRAY),
                Component.text("Right-click: set pos2", NamedTextColor.GRAY)));
        meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BYTE, (byte) 1);
        wand.setItemMeta(meta);
        for (ItemStack leftover : player.getInventory().addItem(wand).values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), leftover);
        }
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
            // Text-edit only the hub keys (comments/doc elsewhere survive) and swap the file
            // atomically, so a failed write leaves the original config.yml intact.
            Path file = plugin.getDataFolder().toPath().resolve("config.yml");
            String original = Files.isRegularFile(file) ? Files.readString(file) : null;
            String edited = original == null ? hubSection(at) : editHubText(original, at);
            new org.bukkit.configuration.file.YamlConfiguration().loadFromString(edited);
            saveAtomically(file, edited);
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException e) {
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

    /** Temp file in the same folder + atomic move (ArenaStore pattern); original untouched on failure. */
    static void saveAtomically(Path file, String content) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path temp = Files.createTempFile(dir, file.getFileName().toString() + "-", ".tmp");
        try {
            Files.writeString(temp, content);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } finally {
            if (temp != null) Files.deleteIfExists(temp);
        }
    }

    private static Map<String, String> hubValues(Location at) {
        Map<String, String> values = new LinkedHashMap<>();
        String world = at.getWorld() == null ? "" : at.getWorld().getName();
        values.put("world", world.matches("[A-Za-z0-9._-]+") ? world
                : "\"" + world.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
        values.put("x", Double.toString(at.getX()));
        values.put("y", Double.toString(at.getY()));
        values.put("z", Double.toString(at.getZ()));
        values.put("yaw", Double.toString(at.getYaw()));
        values.put("pitch", Double.toString(at.getPitch()));
        return values;
    }

    private static String hubSection(Location at) {
        StringBuilder sb = new StringBuilder("hub:\n");
        hubValues(at).forEach((k, v) -> sb.append("  ").append(k).append(": ").append(v).append("\n"));
        return sb.toString();
    }

    /** Rewrites only the hub block's values in the config text, preserving comments and other keys. */
    static String editHubText(String original, Location at) {
        Map<String, String> values = hubValues(at);
        List<String> lines = new ArrayList<>();
        for (String line : original.split("\n", -1)) {
            lines.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
        }
        int hubIdx = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).matches("hub:\\s*(#.*)?")) { hubIdx = i; break; }
        }
        if (hubIdx < 0) {
            String sep = original.isEmpty() || original.endsWith("\n") ? "" : "\n";
            return original + sep + hubSection(at);
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        int end = lines.size();
        for (int i = hubIdx + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!line.isBlank() && !line.startsWith("#") && !Character.isWhitespace(line.charAt(0))) { end = i; break; }
            var m = java.util.regex.Pattern.compile("^(\\s+)(world|x|y|z|yaw|pitch):\\s*(.*)$").matcher(line);
            if (m.matches()) {
                String rest = m.group(3);
                int hash = rest.indexOf(" #");
                String comment = hash >= 0 ? rest.substring(hash) : "";
                lines.set(i, m.group(1) + m.group(2) + ": " + values.get(m.group(2)) + comment);
                seen.add(m.group(2));
            }
        }
        List<String> missing = new ArrayList<>();
        values.forEach((k, v) -> { if (!seen.contains(k)) missing.add("  " + k + ": " + v); });
        lines.addAll(end, missing);
        return String.join("\n", lines);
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
