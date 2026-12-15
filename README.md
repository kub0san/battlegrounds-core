# battlegrounds-core
A Minecraft Paper plugin for round-based battlegrounds. Think of it as a framework that runs arenas in rounds, snaps the map back to exactly how it started after each round, and adds FFA-style economy & loadout stuff on the side.

---
**Badges?** Nah, we'll keep it simple.

- Java 25
- Paper 1.21.11 or newer (tested on 1.21.11 and 26.3)
- Folia? Nope. Paper/Leaf only.
- PacketEvents? Optional. The plugin doesn't use it, so it just works either way.
- WorldEdit? Optional. If it's there, `/bg map set` uses it. If not, there's a built-in wand.

---
## The big idea
The core loop is: join → deploy → countdown → round → end → restore map to snapshot → repeat. If a restore fails, the arena locks up and an admin has to manually retry. Everything is driven by a "capture" of the map at setup time, and then the plugin reconciles the world back to that capture after every round.

---
## Features (the good stuff)
- **Round lifecycle** – join, deploy, countdown, warning, round end, restore, reopen. If something goes wrong during restore, the arena stays locked until an admin forces a retry.
- **Snapshot-based map regen** – capture the arena once, then automatically snap it back at every round end and on plugin startup. The compare-before-write, repair passes, and async chunk loading are all budgeted and verified. Snapshots use a versioned binary codec (format v3, also reads v1/v2). There are checks for corruption and round-trip integrity, and tests cover the block-state restore & codec.
- **FFA mode** – immutable base kit, respawn on death, credits per valid kill (credited from server damage data only), a market, a loadout editor, and one max‑health upgrade type.
- **Crash‑safe player sessions** – before any kit is granted, the player's original inventory and state are written to a versioned, checksummed recovery file. When they leave the round, it's restored. If a recovery file is corrupt or missing, that player is blocked from joining until it's manually fixed.
- **Arena protection** – the captured structure can't be broken or exploded (admin bypass exists). While a restore is running, every block mutation inside the footprint is frozen.

### FFA rules (kept simple)
- Starting credits, per‑kill credits, the kit, market offers, and consumable materials are all in `config.yml` under `ffa.*`.
- Consumables (food, arrows, potions…) are tracked as authoritative counts that only ever decrease. Respawning or opening the editor never refills them.
- Purchasable durable equipment can only be rearranged via the editor – never created or destroyed.
- Kills only award credits when both players are participants and the death is attributable to a player through the server's damage source.

---
## Requirements
- Java 25
- Paper 1.21.11 or newer
- Folia is NOT supported (Paper/Leaf only)
- PacketEvents is optional (declared `required: false` in `paper-plugin.yml`; the plugin never calls its API)
- WorldEdit is optional (same file). When present, `/bg map set` uses WorldEdit's cuboid selection. Otherwise, the built‑in wand is used.
- InventoryFramework is shaded into the jar – no separate install needed.

---
## Installation
1. Build the plugin jar (see [Building from Source](#building-from-source)) or grab a release artifact, drop it in your server's `plugins/` folder, and restart.
2. Restart the server. Folia is not supported.

---
## Configuration
`config.yml` (shipped in `src/main/resources/config.yml`) documents its settings inline: `round.*`, `arena.*`, `hub.*`, and the FFA sections under `ffa.*` (starting credits, credits per kill, consumables, kit, and market offers). Invalid kit/market entries are skipped with a console warning that names the exact path and value; an empty or oversized market catalogue is disabled rather than partially applied.

---
## Commands & permissions
The single `/bg` command (alias `/battleground`) is registered through Paper's Brigadier lifecycle. There's no `commands` section in `paper-plugin.yml`.

| Command | Permission | What it does |
|---|---|---|
| `/bg help` | `battlegrounds.use` | Show the command list |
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

Permissions (in `paper-plugin.yml`):
- `battlegrounds.use` – default `true` – use battleground commands
- `battlegrounds.admin` – default `op` – manage arenas and control rounds

---
## Arena setup (the short version)
1. `/bg map set [name]` (default name: `default`; fails if that map already exists). With no selection it hands you a wand – left‑click pos1, right‑click pos2 – or uses your WorldEdit cuboid selection when WorldEdit is installed. Step outside the footprint and run it again to save the region and capture the snapshot.
2. `/bg setspawn` (inside the region) for the deploy point and `/bg sethub` for the return point, then `/bg reload`. An arena is only ready when the snapshot validates against the current region, world identity and deploy spawn.
3. Then `/bg join` to enter a round.

---
## Building from source
- JDK 25 locally (CI installs Temurin 25).
- Windows: `.\gradlew.bat build` (both test lanes + jar), `.\gradlew.bat test` (Paper 1.21.11), `.\gradlew.bat paper26Test` (Paper 26.3)
- Linux/macOS: `./gradlew build` / `./gradlew test` / `./gradlew paper26Test`
- The shaded jar ends up in `build/libs/` as `battlegrounds-core-<version>.jar`.

---
## Documentation
Project docs live under `docs/` (dated design specs and plans under `docs/superpowers/` are historical records). Maintainer instructions are in `AGENTS.md`. Also check `CONTRIBUTING.md`, `SECURITY.md`, and `CHANGELOG.md`.

---
## Compatibility
- **Minecraft/Paper:** 1.21.11 or newer. CI tests against 1.21.11 and 26.3.
- **Server software:** Folia not supported (Paper/Leaf only).
- **Java:** 25.
- **PacketEvents:** optional and unused, exactly as declared in `paper-plugin.yml` (`required: false`, `join-classpath: true`). The plugin runs standalone without it.
- **WorldEdit:** also optional in `paper-plugin.yml`. 
- **Snapshot format:** format v3, reading v1/v2.

### Known limitations
- Block‑entity coverage is handler‑based and not yet test‑verified per family. The block‑entity registry registers handler families for inventory containers, loot tables, signs, skulls, decorated pots, and brushable blocks, but there are no dedicated runtime tests proving those families, so treat the coverage as "implemented in code" rather than verified. Block‑entity/furniture state with no registered handler is not restored.
- A snapshot kept because a player was dead is completed on their next respawn; until then that player stays recovery‑blocked.
- Reload is only allowed while the arena is idle.
- Pending recovery: if a player has a preserved snapshot, joining FFA is blocked until it's restored. The file lives in `plugins/battlegrounds-core/player-snapshots/<uuid>.yml`. Corrupt files are kept, that player is blocked, and it's logged with the file path for manual recovery.
- Locked arena: check the console, then `/bg restore`. The arena stays protected and closed until a verified restore completes.
- Startup: the active map is always reconciled before deployment opens.
- Shutdown: online participants get their saved pre‑round state back on disable; offline ones keep their snapshot for the next start.

---
## Contributing
See `CONTRIBUTING.md`. Dependencies are proposed by Dependabot on a weekly (Monday) cadence for the Gradle and GitHub Actions ecosystems; run both test lanes after any bump.

---
## License
Licensed under the GNU General Public License v3.0. See `LICENSE`.