# battlegrounds-core

A modular Minecraft battleground platform for Paper: rounds, arena management, snapshot-based map regeneration, and a free-for-all mode with a round economy.

[![CI](https://github.com/kub0san/battlegrounds-core/actions/workflows/ci.yml/badge.svg)](https://github.com/kub0san/battlegrounds-core/actions/workflows/ci.yml)
[![License: GPLv3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-25-blue.svg)](https://adoptium.net/)
![Minecraft: Paper 1.21.11+ (26.3 lane tested)](https://img.shields.io/badge/Minecraft-Paper%201.21.11%2B%20%2F%2026.3%20tested-blue.svg)

## Overview

**battlegrounds-core** is built around one idea: a battleground is a set of arenas played in rounds, where the map is put back exactly the way it started after every round.

## Features

- **Round lifecycle:** join, deploy, countdown, warning, round end, restore, reopen. A failed or interrupted restore locks the arena until an admin retries it.
- **Snapshot-based arena regeneration:** capture an arena once, then reconcile it back to the snapshot at every round end and at startup with a verified, budgeted restore (compare-before-write, repair passes, generation-safe async chunk loading). Snapshots use the versioned binary codec (format v3, also reading v1/v2); block-state snapshot/restore and codec round-trip/corruption checks are covered by tests.
- **FFA mode:** immutable base kit, respawn on death, credits per valid player kill (attributed from server damage data only), a market, a purchased-equipment loadout editor, and one owned max-health upgrade type.
- **Crash-safe player sessions:** each participant's original inventory and player state is written to a versioned, checksummed recovery file before any kit is granted, and restored when they leave the round. Pending recovery blocks a new FFA session.
- **Arena protection:** captured structure cannot be broken or exploded (admin bypass exists), and every block mutation inside the footprint is frozen while a restore runs.

### FFA rules

- Starting credits, per-kill credits, the kit, market offers and consumable materials are all in `config.yml` (`ffa.*`).
- Consumables (food, arrows, potions, ...) are tracked as authoritative counts that only ever decrease. Buying an unrelated item, respawning or opening the editor never refills them.
- Purchased durable equipment can only be rearranged by the editor, never created or destroyed.
- Kills award credits only when both players are participants and the death is attributable to a player through the server's damage source.

## Requirements

- Java 25
- Paper 1.21.11 or newer (see [Compatibility](#compatibility))
- PacketEvents, declared as an optional server dependency in `paper-plugin.yml` (`required: false`, `join-classpath: true`); the plugin does not use its API and runs without it
- Folia is NOT supported (Paper/Leaf only).

## Installation

1. Build the plugin jar (see [Building from Source](#building-from-source)) or take a release artifact when one is published, and place it in your server's `plugins/` folder.
2. **PacketEvents is optional.** It is declared in `paper-plugin.yml` as `required: false` (`join-classpath: true`, loaded `BEFORE` when present), and the plugin does not call its API, so it runs standalone without PacketEvents installed.
3. **WorldEdit is optional** (`required: false` in `paper-plugin.yml`). When WorldEdit is installed, `/bg map set` uses its cuboid selection; otherwise the built-in selection wand is used instead. The InventoryFramework GUI library is shaded into the jar and needs no separate install.

Restart the server with the jars in place. Folia is NOT supported (Paper/Leaf only).

## Configuration

`config.yml` (shipped in `src/main/resources/config.yml`) documents its settings inline: `round.*`, `arena.*` / `arena:` tuning, `hub.*`, and the FFA sections under `ffa.*` (starting credits, credits per kill, consumables, kit, and market offers). Invalid kit/market entries are skipped with a console warning naming the exact path and value; an empty or oversized market catalogue is disabled rather than partially applied.

## Commands & Permissions

The single `/bg` command (alias `/battleground`) is registered through Paper's Brigadier lifecycle; `paper-plugin.yml` has no `commands` section. Bare `/bg` shows help.

| Command | Permission | Description |
|---|---|---|
| `/bg help` | `battlegrounds.use` | Show commands |
| `/bg join` | `battlegrounds.use` | Enter the round |
| `/bg leave` | `battlegrounds.use` | Return to the hub |
| `/bg market` | `battlegrounds.use` | Spend round credits |
| `/bg loadout` | `battlegrounds.use` | Arrange purchased round equipment |
| `/bg round start` | `battlegrounds.admin` | Start the round (arena must be ready and idle) |
| `/bg round end` | `battlegrounds.admin` | End the live round |
| `/bg round settime <seconds>` | `battlegrounds.admin` | Set remaining round time (live round only) |
| `/bg restore` | `battlegrounds.admin` | Retry restoring a locked arena |
| `/bg map` | `battlegrounds.use` to list; `battlegrounds.admin` to switch | List maps (active map and readiness), or switch with `/bg map [id]` while idle |
| `/bg map set [name]` | `battlegrounds.admin` | Create a new map from your selection and capture it (wand given if no selection; uses WorldEdit's cuboid selection when WorldEdit is installed) |
| `/bg map capture` | `battlegrounds.admin` | Save a snapshot of the active map |
| `/bg arena` / `/bg arena status` | `battlegrounds.admin` | Show arena integrity, writer and last restore |
| `/bg arena capture stage [force]` | `battlegrounds.admin` | Stage a capture preview (idle or locked only) |
| `/bg arena capture confirm` | `battlegrounds.admin` | Promote the staged capture |
| `/bg arena capture cancel` | `battlegrounds.admin` | Discard the staged capture |
| `/bg pos1` | `battlegrounds.admin` | Set the first selection corner at your feet |
| `/bg pos2` | `battlegrounds.admin` | Set the second selection corner at your feet |
| `/bg setregion` | `battlegrounds.admin` | Save the arena footprint from pos1/pos2 (legacy path) |
| `/bg setspawn` | `battlegrounds.admin` | Set the deploy point inside the region |
| `/bg sethub` | `battlegrounds.admin` | Set the hub return point outside the footprint |
| `/bg reload` | `battlegrounds.admin` | Reload config (idle arena only) |

Permissions declared in `paper-plugin.yml`:

| Permission | Default | Description |
|---|---|---|
| `battlegrounds.use` | `true` | Use battleground commands |
| `battlegrounds.admin` | `op` | Manage arenas and control rounds |

### Arena setup

1. `/bg map set [name]` (default name: `default`; fails if that map already exists). With no selection it hands you a wand — left-click pos1, right-click pos2 — or uses your WorldEdit cuboid selection when WorldEdit is installed. Step outside the footprint and run it again to save the region and capture the snapshot.
2. `/bg setspawn` (inside the region) for the deploy point and `/bg sethub` for the return point, then `/bg reload`. An arena is only ready when the snapshot validates against the current region, world identity and deploy spawn.

Legacy equivalent: `/bg pos1` + `/bg pos2`, `/bg setregion`, then `/bg map capture`.

Then `/bg join` to enter a round.

## Building from Source

Requires JDK 25 (locally under `C:\Tools\Java`, Zulu 25 on Windows; CI installs Temurin 25). See [CONTRIBUTING.md](CONTRIBUTING.md) for lanes and notes.

```powershell
.\gradlew.bat build        # both test lanes plus the plugin jar
.\gradlew.bat test         # Paper 1.21.11 lane only
.\gradlew.bat paper26Test  # Paper 26.3 lane only
```

On Linux/macOS use `./gradlew build` / `./gradlew test` / `./gradlew paper26Test`. The shaded plugin jar is written to `build/libs/` as `battlegrounds-core-<version>.jar`.

## Documentation

Project documentation lives in place under [`docs/`](docs/) (dated design specs and plans under `docs/superpowers/` are historical records). Maintainer instructions are in [AGENTS.md](AGENTS.md). See also [CONTRIBUTING.md](CONTRIBUTING.md), [SECURITY.md](SECURITY.md) and [CHANGELOG.md](CHANGELOG.md).

## Compatibility

- **Minecraft / Paper:** Paper 1.21.11 or newer. The descriptor declares `api-version: '1.21'`; the floor test lane compiles and tests against Paper 1.21.11 and the `paper26Test` lane against Paper 26.3. Paper 1.21.0–1.21.10 are not advertised or tested.
- **Server software:** Folia is NOT supported (Paper/Leaf only).
- **Java:** Java 25.
- **PacketEvents:** optional and unused, exactly as declared in `paper-plugin.yml` (`required: false`, `join-classpath: true`); the plugin runs standalone without it, and when PacketEvents is present `join-classpath` still loads it first. WorldEdit is also optional (`required: false`) in the same file.
- **Snapshot format:** format v3, reading v1/v2 snapshots.

### Known limitations

- **Block-entity coverage is handler-based and not yet test-verified per family.** Block-state snapshot/restore and the versioned snapshot codec (v3, reading v1/v2) are test-covered. The block-entity registry in code registers handler families for inventory containers, loot tables, signs, skulls, decorated pots, and brushable blocks, but there are no dedicated block-entity handler tests proving those families at runtime, so treat that coverage as implemented in code rather than verified. Block-entity or furniture state with no registered handler is not restored.
- A snapshot kept because a player was dead is completed on their next respawn; until then that player stays recovery-blocked.
- Reload is only allowed while the arena is idle.

### Operational notes

- **Pending recovery:** if a player has a preserved snapshot, joining FFA is blocked until it is restored. The file lives in `plugins/battlegrounds-core/player-snapshots/<uuid>.yml`. Corrupt files are kept, block that player, and are logged with the file path for manual recovery.
- **Locked arena:** check the console, then `/bg restore`. The arena stays protected and closed until a verified restore completes.
- **Startup:** the active map is always reconciled before deployment opens.
- **Shutdown:** online participants get their saved pre-round state back on disable; offline ones keep their snapshot for the next start.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). Dependencies are proposed by Dependabot on a weekly (Monday) cadence for the Gradle and GitHub Actions ecosystems; run both test lanes after any bump.

## License

Licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
