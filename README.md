# battlegrounds-core

A modular Minecraft battleground platform for Paper: rounds, arena management, snapshot-based map
regeneration, and a free-for-all mode with a round economy.

**battlegrounds-core** is built around one idea: a battleground is a set of arenas played in
rounds, where the map is put back exactly the way it started after every round.

## Features

- **Round lifecycle:** join, deploy, countdown, warning, round end, restore, reopen. A failed or
  interrupted restore locks the arena until an admin retries it.
- **Snapshot-based arena regeneration:** capture an arena once, then reconcile it back to the
  snapshot at every round end and at startup with a verified, budgeted restore (compare-before-
  write, repair passes, generation-safe async chunk loading).
- **FFA mode:** immutable base kit, respawn on death, 10 credits per valid player kill (attributed
  from server damage data only), a market, a purchased-equipment loadout editor, and one owned
  max-health upgrade type.
- **Crash-safe player sessions:** each participant's original inventory and player state is
  written to a versioned, checksummed recovery file before any kit is granted, and restored when
  they leave the round. Pending recovery blocks a new FFA session.
- **Arena protection:** captured structure cannot be broken or exploded (admin bypass exists),
  and every block mutation inside the footprint is frozen while a restore runs.

## Requirements

- Java 25
- Paper 1.21.11+ (the `paper26Test` lane compiles and tests against Paper 26.3)
- PacketEvents (declared server dependency in `paper-plugin.yml`)
- Paper/Leaf only; not Folia

## Building and testing

```powershell
.\gradlew.bat build        # both test lanes plus the plugin jar
.\gradlew.bat test         # Paper 1.21.11 lane only
.\gradlew.bat paper26Test  # Paper 26.3 lane only
```

The shaded plugin jar is written to `build/libs/`.

## Commands

| Command | Permission | Description |
|---|---|---|
| `/bg join` | `battlegrounds.use` | Enter the round |
| `/bg leave` | `battlegrounds.use` | Return to the hub |
| `/bg market` | `battlegrounds.use` | Spend round credits |
| `/bg loadout` | `battlegrounds.use` | Arrange purchased round equipment |
| `/bg round start\|end\|settime <s>` | `battlegrounds.admin` | Control the live round |
| `/bg restore` | `battlegrounds.admin` | Retry a locked arena |
| `/bg map set [name]` | `battlegrounds.admin` | Create a new map from your selection and capture it (wand given if no selection; uses WorldEdit's cuboid selection when WorldEdit is installed) |
| `/bg map [id]` / `/bg map capture` | `battlegrounds.admin` | List/switch maps, save a snapshot |
| `/bg pos1`, `/bg pos2`, `/bg setregion` | `battlegrounds.admin` | Define the arena footprint (legacy path) |
| `/bg setspawn`, `/bg sethub` | `battlegrounds.admin` | Deploy point and return point |
| `/bg reload` | `battlegrounds.admin` | Reload config (idle arena only) |

## Arena setup

1. `/bg map set [name]` (default name: `default`; fails if that map already exists).
   With no selection it hands you a wand — left-click pos1, right-click pos2 — or uses
   your WorldEdit cuboid selection when WorldEdit is installed. Step outside the
   footprint and run it again to save the region and capture the snapshot.
2. `/bg setspawn` (inside the region) for the deploy point and `/bg sethub` for the return point,
   then `/bg reload`. An arena is only ready when the snapshot validates against the
   current region, world identity and deploy spawn.

Legacy equivalent: `/bg pos1` + `/bg pos2`, `/bg setregion`, then `/bg map capture`.

Then `/bg join` to enter a round.

## FFA rules

- Starting credits, per-kill credits, the kit, market offers and consumable materials are all in
  `config.yml` (`ffa.*`).
- Consumables (food, arrows, potions, ...) are tracked as authoritative counts that only ever
  decrease. Buying an unrelated item, respawning or opening the editor never refills them.
- Purchased durable equipment can only be rearranged by the editor, never created or destroyed.
- Kills award credits only when both players are participants and the death is attributable to a
  player through the server's damage source.

## Configuration

`config.yml` documents every setting inline. Invalid kit/market entries are skipped with a
console warning naming the exact path and value; an empty or oversized market catalogue is
disabled rather than partially applied.

## Operational notes

- **Pending recovery:** if a player has a preserved snapshot, joining FFA is blocked until it is
  restored. The file lives in `plugins/battlegrounds-core/player-snapshots/<uuid>.yml`. Corrupt
  files are kept, block that player, and are logged with the file path for manual recovery.
- **Locked arena:** check the console, then `/bg restore`. The arena stays protected and closed
  until a verified restore completes.
- **Startup:** the active map is always reconciled before deployment opens.
- **Shutdown:** online participants are restored on disable; offline ones keep their snapshot
  for the next start.

## Known limitations

- Arena regeneration restores **block states only**. Container contents and other block-entity
  data (chest inventories, sign text, spawner data) are not captured or restored, so participants
  cannot use external storage (containers, Ender Chests, shulker boxes) during a round.
- A snapshot kept because a player was dead is completed on their next respawn; until then that
  player stays recovery-blocked.
- Reload is only allowed while the arena is idle.

## License

Licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
