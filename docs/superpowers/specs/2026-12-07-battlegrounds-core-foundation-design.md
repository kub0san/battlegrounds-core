# battlegrounds-core - foundational design

- Date: 2026-12-07
- Status: draft for approval
- Scope: new Paper plugin `battlegrounds-core` - round system and arena regeneration foundation
- Reference implementation: `kub0san/shenanigans-core` (cloned read-only to `C:\Projects\shenanigans-core-reference`)

## Intent and why

`battlegrounds-core` is a Minecraft battleground platform: rounds, arena management and
map regeneration, eventually with multiple game modes and custom content. It is a clean
restart, not a continuation. The old plugin accumulated unrelated systems (Jujutsu Kaisen
origins, domains, custom weapons, resource packs, HUD, shop, economy, menus) until its
architecture could no longer carry its changing direction.

This document covers only the foundation: a new plugin project, the round system and the
arena regeneration system, plus the supporting pieces those two genuinely need. Custom
items, abilities, models, textures, HUD and the concrete FFA / Battle Royale rule sets are
deliberately not built.

The one rule the whole foundation serves:

> A round ends, the arena is reconciled back to its saved snapshot, and no round or
> player may enter the arena again until that reconcile has been verified.

## What the old implementation does

The reference repo was read before this design was written. Its current state (not an
earlier version) is the source of the recovered behaviour.

### Round system

- `RoundState`: `IDLE`, `RUNNING`, `WARNING`, `STAGING`, `RESTORING`, `LOCKED`.
- `RoundClock`: one-second ticks, duration captured at reset, warning threshold and
  "pause when empty" read live from config, `setRemaining` for admins.
- `RoundController` (about 650 lines): clock/HUD/restore schedulers, round reset,
  evacuation, restore start/completion, map-identity pinning across reloads, admin
  actions and async config reload.
- `BattlegroundManager`: facade holding round state, the roster, the arena store, the
  restore engine, staging, inventories, combat, economy, shop and dive services.
- Reset flow: evacuate every deployed/staged player to the hub, stop domains, sweep
  entities, roll per-round state, reconcile the snapshot, then open the next round.
- Fail-closed: a failed or skipped restore moves to `LOCKED`; only an admin retry may
  reopen it.
- Round readiness is a single one-shot gate (`RoundReadiness`), and deploy admission is
  decided by pure `RoundGates`.

### Arena regeneration

It is **not** world resetting and **not** WorldEdit pasting. It is an in-place block
reconcile:

- `ArenaSnapshotStore.capture` walks the configured region, reads one `ChunkSnapshot` per
  chunk, interns each distinct `BlockData` into a palette, stores per-chunk palette
  indices in ZXY order, and saves `battleground/arena/<mapId>/snapshot.bin` with
  temp file + fsync + atomic move. Air is a normal palette entry, so restore can erase
  player-placed blocks.
- `ArenaSnapshotCodec` is a pure binary codec (magic `SCARENA1`, version 4, run-length
  encoded chunks, defensive caps on palette size, chunk count, total decoded cells and
  block-entity NBT). Versions 1-4 still decode.
- `ArenaRestoreEngine` reconciles every snapshot cell:
  - async chunk loads with at most 8 in flight, plugin chunk tickets held until terminal
    verification, generation tokens so stale callbacks are ignored;
  - for every cell, read the current state through `SectionStateReader` and write only
    when it differs (compare-before-write), physics off, main thread;
  - a per-tick `WorkBudget` (ms, blocks, chunks, sections) bounds all work;
  - a full write-free verification scan follows, mismatches go to a persistent repair
    queue, at most 3 repair passes, then fail;
  - a cell that cannot be read fails the restore - it is never treated as clean;
  - progress counts verified chunk cells only, so retries cannot inflate it;
  - any failure ends in `LOCKED`; success is the only path that opens deploy.
- `ArenaSnapshotValidator` rejects a bad snapshot before any world write: map id, world
  identity, exact bounds, Y span inside build height, complete chunk coverage, exact
  per-chunk cell counts, palette indices in range and every palette string parseable.
- `ArenaProtection` freezes every cancellable block mutation inside the pinned region
  while a restore is in progress, and (separately, config-toggled) protects captured
  structure during normal play while letting player-placed blocks stay breakable.
- `EntitySweeper` removes loose non-player entities inside the region before a restore.
- `ArenaStore` / `ArenaMapRegistry` persist N maps in `arena.yml` with an active map,
  deploy/return spawn and capture metadata. `ArenaStore` also prewarms the next map's
  chunks with a bounded sliding window and tracked tickets.

### Assessment: keep, improve, drop

| Old element | Verdict | Why |
| --- | --- | --- |
| Snapshot-only reconcile (snapshot is sole truth) | **Keep** | Exactly the right model. The diff ledger was already removed for good reasons. |
| Compare-before-write + full verification + repair | **Keep** | The safety core. A clean arena writes nothing; a dirty one is proven clean before opening. |
| Async chunk loads, tickets, generation tokens, work budget | **Keep** | Correct threading and bounded cost. |
| Fail-closed `LOCKED` gate | **Keep** | Never opens a round on a dirty arena. |
| Atomic snapshot save and defensive codec caps | **Keep** | Cheap and protects the last valid baseline. |
| Snapshot validator | **Keep** | Reject bad data before any world write. |
| `ArenaProtection` restore freeze | **Keep** | Verification is meaningless if the world keeps mutating underneath it. |
| Blocks-only restore (no block entities) | **Keep, document** | Container contents are not restored. Accepted foundation limitation; arenas can be re-captured. |
| `SectionStateReader` via `Chunk.getBlock` + `BlockData#getAsString` | **Keep for now** | Allocates per cell but is stable across both Paper lanes. An NMS section read is a future optimisation, not a foundation requirement. |
| Per-tick animation (`RestoreAnimator` particles/sounds) | **Drop** | Cosmetic, large, and not needed to prove the system works. Keep only a boss-bar progress display. |
| Block-entity NBT sections, capture engines, skipped counters | **Drop** | Dead weight: never replayed. New format has no block entities. |
| Legacy codec versions 1-3 | **Drop** | New plugin, new server, no old data to read (user decision). |
| `ArenaRestorer` interface and legacy `RestoreBudget` | **Drop** | Only one restore engine exists; the engine's `Deps` seam is the real test seam. |
| `WorldEditBridge`, `WorldEditSupport`, schematic files | **Drop** | WorldEdit is explicitly excluded. Region selection becomes our own `pos1`/`pos2` commands. |
| `ArenaEntryGuard`, `/back` transit tokens | **Drop** | Belongs to a broader command system that does not exist here. |
| Prewarm, map rotation | **Drop (for now)** | Optimisation, not correctness. Add when map switching is actually used. |
| Global `ArenaProtection.get()` singleton | **Improve** | Inject one instance; no global state. |
| `ArenaRegion` owning world loading, spawn and capture metadata | **Improve** | Region is geometry. Map config holds spawn; snapshot holds capture metadata. Worlds resolved at load/enable only. |
| Six round states with overlapping meanings | **Improve** | Four states; warning is a clock phase, not a state. |
| Round logic welded to economy, shop, staging, menus, dives | **Drop** | Round owns clock, roster and restore boundary only. |
| Map-identity pinning when a reload swaps the map mid-restore | **Simplify** | Map switch and arena reload are rejected while a restore is in flight. |
| `RoundController` doing lifecycle + admin + config + scheduler | **Improve** | Split pure round model from the Bukkit-facing service. |
| Sync snapshot load on the main thread every round | **Accept, note** | RLE files are small and the load is capped; async load is a future improvement. |

## Goals

- A clean, new, standalone Paper plugin project with its own identity and foundation.
- Recover the round-based gameplay loop: join/deploy, clock, warning, round end,
  regeneration, reopen.
- Recover arena regeneration: capture a map's blocks to a snapshot and reconcile the
  arena back to it at every round end, verified and fail-closed.
- Keep one game-mode seam so FFA and Battle Royale can be added later without a
  framework, with exactly one mode implemented now.
- Be safe across disconnects, restarts, failed restores and interrupted operations.
- Be fully unit-testable without a running server wherever the logic can be pure.

## Non-goals

- Implementing FFA or Battle Royale rules, scoring, respawn waves or win conditions.
- Custom items, abilities, domains, models, textures, resource packs or HUD.
- Economy, shop, menus, kits, inventory snapshots or loadouts.
- WorldEdit / FAWE / WorldGuard integration.
- Multi-server, database storage, player stats or persistent round state.
- Restoring block-entity contents (chests, signs, spawners).
- Map rotation and chunk prewarm.

## Anti-goals (failure even if it compiles)

- Any path that opens deploy after a failed, skipped or unverified restore.
- Reintroducing a diff ledger or any second source of truth for arena blocks.
- A fallback block source (auto-capture, WorldEdit, diff) when the snapshot is
  missing or invalid: the arena stays locked.
- A restore that writes blocks off the main thread, or that blocks the main thread
  with synchronous chunk loads.
- A "game mode framework" with registries, events and lifecycle buses before a second
  mode exists.
- Carrying over any Jujutsu Kaisen / Terraria / domain / weapon / HUD / resource-pack
  code.
- A single manager class that owns rounds, arena, config, commands and player flow.

## Constraints

- Java, JDK 25.
- Paper, minimum 1.21.11, intended latest 26.3. Two build lanes are used exactly as the
  reference proves they work: the main lane compiles/tests against Paper API
  `1.21.11-R0.1-SNAPSHOT`, and an optional `paper26Test` lane recompiles the same sources
  against Paper API `26.3.build.200-stable`.
- PacketEvents is a hard runtime dependency and the only plugin dependency. It is
  declared in `paper-plugin.yml` (`load: BEFORE`, `required: true`, `join-classpath:
  true`). No foundation code calls its API yet; no bridge class is added until something
  needs it.
- No other plugin dependencies. No shaded/runtime libraries: the foundation uses only
  the JDK and Paper's API (including Paper-bundled Adventure and Gson), so no Shadow
  plugin is needed.
- Paper/Leaf only, not Folia. Main-thread world access throughout; Paper's global
  region scheduler is used for scheduled tasks.
- License: GPL-3.0. The recovered code derives from the GPL-3.0 `shenanigans-core`, so
  the new project must carry the same license. Flagged here because it is easy to
  forget on a "new" project.

## Approaches considered

### 1. Where does round lifecycle live?

- **A. Round owns the lifecycle, mode is a thin hook (chosen).** `Round` owns phase,
  clock, roster and the restore boundary. A small `GameMode` decides only what differs:
  elimination outcome, early completion, and round-end notification. One built-in
  `RespawnMode` now.
- **B. No mode seam yet.** Smallest today, but the first mode's assumptions end up
  embedded in `Round` and the seam is added by refactoring live code.
- **C. Mode owns the round.** Maximum flexibility, but every mode re-implements the
  restore boundary and can get it wrong. Rejected: the one invariant must live in one
  place.

A costs one interface and one implementation and keeps the restore invariant central.
The user chose A.

### 2. Arena regeneration strategy

- **A. Recover and trim the old reconcile (chosen).** Port `ArenaSnapshot`,
  `ArenaSnapshotCodec`, `ArenaSnapshotStore`, `ArenaSnapshotValidator`,
  `ArenaRestoreEngine`, `ArenaRestoreQueue`, `ArenaVerification`, `ArenaChunkWork`,
  `SectionStateReader`, `ArenaProtection` and `EntitySweeper`, then delete the legacy
  interfaces, animation layer, block-entity data and old codec versions. Proven design,
  real functionality, less risk than a rewrite.
- **B. Rewrite the regenerate from scratch.** No legacy baggage, but re-derives a
  verification and budgeting design that already exists and is tested. More risk for no
  functional gain.
- **C. WorldEdit/FAWE paste.** Rejected outright: new dependency, ignores per-tick
  budgets and spikes TPS.

### 3. Smaller how-choices

- **Persistence:** Bukkit `YamlConfiguration` for `config.yml` and `arena.yml` (chosen)
  over Configurate (extra dependency) or JSON (less admin-friendly). `arena.yml` saves
  through temp file + atomic move.
- **Commands:** one `/bg` root declared in `paper-plugin.yml`, dispatched by a plain
  `onCommand` switch with permission checks (chosen) over a Brigadier tree framework or
  a custom command-node system. No command framework is built before there is enough
  command surface to need one.
- **Snapshot format:** new magic and version, RLE, no block entities. No backward
  compatibility (user decision: entirely new plugin and server).
- **Package:** `com.hizeric.battlegrounds`, plugin main class `BattlegroundsCore`.

## The design

### Project shape

Single-module Gradle project (Kotlin DSL), Gradle 9.x wrapper, Java 25 toolchain.
`gradle.properties` pins the installed JDK path (under `C:\Tools\Java`) so the toolchain
resolves without a download. Artifact `battlegrounds-core-<version>.jar` built by the
plain `jar` task - no runtime dependencies means no shadow jar.

Dependencies:

- `compileOnly("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")`
- `testImplementation` Paper API, JUnit 5, MockBukkit v1.21
- `paper26Test` source set: Paper API `26.3.build.200-stable`, MockBukkit v26.3

`paper-plugin.yml` declares the plugin, PacketEvents as a server dependency, the `/bg`
command and the two permission nodes (`battlegrounds.use` default true,
`battlegrounds.admin` default op).

### Package layout

```
com.hizeric.battlegrounds
  BattlegroundsCore           plugin entry: wiring, enable/disable, reload
  config/
    PluginSettings            typed view of config.yml
  util/
    BlockKey                  packed block coordinates
    MapIds                    map-id normalisation and path safety
  arena/
    ArenaRegion               normalised bounds, containment, world identity
    ArenaMap                  id + region + deploy spawn
    ArenaMapRegistry          in-memory map set and active id
    ArenaStore                arena.yml load/atomic save
    ArenaEvacuation           safe hub destination and "is the region empty" check
    EntitySweeper             remove loose entities before capture/restore
    ArenaProtection           listener: restore freeze + captured-structure protection
    snapshot/
      ArenaSnapshot           palette/index copy of a map, pure data
      ArenaSnapshotCodec      deterministic binary codec with defensive caps
      ArenaSnapshotStore      capture/load/save of snapshot.bin
      ArenaSnapshotValidator  fail-closed preflight (pure world-info input)
    restore/
      ArenaRestoreEngine      the one reconcile implementation
      ArenaRestoreQueue       pure per-chunk cursor/phase/progress
      ArenaChunkWork          Policy, WorkBudget, TicketLedger
      ArenaVerification       lazy positions view + resumable chunk scan
      SectionStateReader      current block state, Paper API adapter
      RestoreProgress         boss-bar display driven by engine progress
  round/
    RoundState                IDLE, RUNNING, RESTORING, LOCKED
    RoundClock                pure timer arithmetic
    Round                     pure round model: state, number, roster, clock
    RoundService              Bukkit side: scheduler, restore orchestration, players
    RoundListener             join/quit/death/respawn wiring
  mode/
    GameMode                  the thin seam
    EliminationDecision       RESPAWN, ELIMINATE
    EndReason                 TIME, ADMIN, MODE
    RespawnMode               the one mode implemented now
  command/
    BgCommand                 /bg root and subcommand dispatch
```

`BattlegroundsCore` wires the few objects. There is no god manager: `RoundService`
orchestrates a round, `ArenaStore` owns map persistence, `ArenaSnapshotStore` owns
snapshot files, `ArenaRestoreEngine` owns the reconcile.

### Round model

#### State machine

```
IDLE --join/start--> RUNNING --time/admin/mode end--> RESTORING --verified--> IDLE
                                                  \--failure------> LOCKED
LOCKED --/bg restore (verified)--> IDLE
```

- `IDLE`: no live round; the arena is ready (or absent). Join is allowed only when a
  map with a region, deploy spawn and snapshot exists.
- `RUNNING`: clock counting. The clock's `WARNING` phase is announced once but is not a
  separate round state.
- `RESTORING`: the arena is reconciling (after a round end or at startup). Join, map
  switch and arena reload are refused.
- `LOCKED`: reconcile failed. Join is refused; only an admin retry can recover.

`Round` (pure) holds `RoundState`, round number, the participant `Set<UUID>` and
`RoundClock`. It answers `canJoin()`, `start()`, `join/leave`, `tick()` and `end()`. The
one-shot "this restore opened the arena" guard lives in `Round` so a late completion
cannot open twice.

`RoundClock` keeps the recovered behaviour: duration captured at reset, warning
threshold and pause-when-empty read live, `setRemaining` clamped to the captured
duration, and no time counted while `STAGING`/`RESTORING` (i.e. not in `RUNNING`).

#### Player flow

- `/bg join`: refused in `RESTORING`/`LOCKED` or without a usable arena. Teleports to
  the active map's deploy spawn, adds to the roster, calls `GameMode.onJoin`. In `IDLE`
  it starts the round (number increments, clock resets).
- `/bg leave`: removes from the roster, calls `GameMode.onQuit`, teleports to the hub.
- Quit: removed from the roster; no offline participant is kept.
- Death: `GameMode.onElimination` returns `RESPAWN` or `ELIMINATE`. `RESPAWN` keeps the
  player in the roster and sends them to the deploy spawn on respawn. `ELIMINATE`
  removes them from the roster and sends them to the hub on respawn. After either, the
  round asks the mode whether it is complete.
- Round end: call `GameMode.onRoundEnd`, announce, evacuate **every player inside the
  arena footprint** (participants, admins, spectators - anyone; the reference did the
  same and a roster-only evacuation would leave a player inside the frozen region),
  clear the roster, sweep entities, reconcile the snapshot. On success, `IDLE` and
  announce that the arena is ready. On failure, `LOCKED`.
- On enable: always reconcile the active map's snapshot before anyone can join (there is
  no clean/unclean distinction and no persisted round to trust). Online players inside
  the arena footprint are evacuated first. Startup runs through the same `Round`
  `RESTORING` state and the same one-shot completion guard as a round end - it is not
  a second code path. No map configured at all means `IDLE` with join refused and a
  clear log line (nothing to reconcile). A map that is configured but whose region,
  world or snapshot is missing/invalid means `LOCKED`: the arena exists and cannot be
  trusted.

The round is not persisted across restarts. Recovery is the startup reconcile plus
evacuation; streaks, scores and mode state do not exist yet.

#### Mode seam

```java
public interface GameMode {
    String id();
    default void onRoundStart(Round round) { }
    default void onJoin(Round round, Player player) { }
    default void onQuit(Round round, Player player) { }
    default EliminationDecision onElimination(Round round, Player player) {
        return EliminationDecision.RESPAWN;
    }
    default boolean isRoundComplete(Round round) { return false; }
    default void onRoundEnd(Round round, EndReason reason) { }
}
```

`RespawnMode` (`id = "respawn"`) uses every default: players respawn, the round ends on
the clock or an admin. A future Battle Royale implements `ELIMINATE` and
`isRoundComplete` (last standing) without touching the restore boundary. No mode
registry exists until a second mode does; `RoundService` is constructed with one
`GameMode`.

The time limit always ends the round regardless of mode; a mode can only end it
earlier.

#### Scheduler and threading

- All world, roster and state access on the main thread.
- One 1-second clock task while `RUNNING` (global region scheduler).
- One 1-tick restore task, scheduled only while a reconcile is in flight and cancelled
  the moment it ends.
- Async work is limited to Paper's `getChunkAtAsync` inside the engine; every callback is
  marshalled to the main thread through the global region scheduler before touching the
  world.
- Plugin disable cancels both tasks and calls `engine.cancel()`, which releases chunk
  tickets and invalidates callbacks.

#### Failure and recovery

- Evacuation cannot be confirmed -> restore not started, `LOCKED`.
- Missing/invalid snapshot, missing region/world for a configured map -> restore not
  started, `LOCKED`.
- No map configured at all -> `IDLE`, join refused; this is the only "nothing to
  restore" case.
- Engine failure at any point -> `LOCKED`, boss bar removed, admin message with the
  reason in the log.
- `/bg restore` only acts in `LOCKED`, only when no reconcile is active, and runs the
  same full reconcile. `/bg round start` is refused in `LOCKED`; there is no bypass.
- Server shutdown during a reconcile: the engine is cancelled, tickets released, and the
  next startup always reconciles before opening.

### Arena management

#### Region and maps

`ArenaRegion` is geometry only: world UUID/name, normalised min/max, containment
(`containsBlock`, `containsHorizontal`), size. It does not load worlds, hold spawns or
capture metadata. `ArenaMap` pairs a map id with a region and a deploy spawn.
`ArenaMapRegistry` holds maps and the active id. Worlds are resolved once at
load/enable; no hot path triggers a world create.

`arena.yml`:

```yaml
active: default
maps:
  default:
    world: arena
    world-id: <uuid>
    min: { x: 0, y: 0, z: 0 }
    max: { x: 0, y: 0, z: 0 }
    spawn:
      world: arena
      x: 0.5
      y: 64.0
      z: 0.5
      yaw: 0.0
      pitch: 0.0
```

Saving is temp file + atomic move. Hand-edited swapped min/max are normalised on load.
Unsafe map ids are skipped with a warning, never used as a path.

#### Snapshot capture and storage

`ArenaSnapshotStore` owns `battleground/arena/<mapId>/snapshot.bin`.

- Capture is synchronous and admin-only: `ChunkSnapshot` per chunk, one `BlockData ->
  palette index` intern map, ZXY order, Y clipped to build height, volume cap checked
  before any chunk load.
- Save is atomic (temp, fsync, move) and refuses to replace the last valid baseline with
  an unloadable/oversized file.
- Load enforces a byte cap and decodes with the codec's defensive caps.
- The snapshot records `mapId`, world UUID string, exact bounds, capture timestamp,
  palette and chunk cells. No block entities, no capture-engine string.
- Capture is refused while a restore is active or a player is inside the region, and
  only runs in `IDLE` so a live round cannot bake its dirt into the baseline.
- Changing a map's region does not delete its snapshot; it warns that a new capture is
  required, and the validator fails the restore closed until then.

Codec v1 (new magic `BGCARENA1`):

```
magic | version | mapId | worldId | min/max (6 ints) | capturedAt
palette count + canonical sorted state strings
chunk count + per chunk: x, z, cellCount, runCount, (varint palette index, varint run)*
```

Caps: palette entries, chunk count, total decoded cells (same as capture volume),
per-entity limits are gone with block entities, and the snapshot byte cap stays.

`ArenaSnapshotValidator.validate` is pure: it takes map id, snapshot, region bounds,
world identity and build-height range, and returns the first reason to refuse. It
checks map id, world identity, exact bounds, Y span in build height, exact chunk
coverage of the required grid, exact per-chunk cell counts, palette indices in range
and (through an injected parser) every palette string parses. The command/service layer
supplies the real `Bukkit.createBlockData` parser on the main thread.

#### Restore pipeline

`ArenaRestoreEngine` is the single regeneration implementation, recovered from the
reference and trimmed:

1. `beginRestore(region, mapId, snapshot)`: cancel any previous generation, validate,
   enqueue each chunk's lazy positions view, open a boss-bar progress display.
2. Per tick (main thread): drain rejected scheduler handoffs, derive `Policy` and
   `WorkBudget` from config, dispatch bounded async chunk loads (tickets acquired,
   generation captured), process load callbacks on the main thread with compare-before-
   write, advance each chunk cursor only for cells whose compare/write decision is done.
3. When no dispatch remains and no load is in flight: run the write-free verification
   scan. Zero mismatches -> mark verified chunks complete. Mismatches -> bounded repair
   queue, then verify again; after 3 repair passes, fail.
4. Terminal: success only when every chunk is verified complete. Release all tickets,
   drop transient state, close progress.

Kept safety properties (non-negotiable):

- Unreadable cell -> fail the restore; never a silent skip.
- Budgeted work, bounded in-flight loads, async loads, main-thread writes with physics
  off.
- Stale callbacks ignored by generation; tickets always released.
- Progress = verified cells / total cells; failures cap below 100%.
- Any failure leaves the round `LOCKED`.

Deliberate simplifications: no `ArenaRestorer` interface, no `RestoreBudget` parameter
(the engine builds its `WorkBudget`), no animation hooks (boss bar only), no block-entity
replay, no map-identity pinning (map switch and arena reload are refused while
restoring).

#### Protection and entity sweep

`ArenaProtection` is one injected listener, not a singleton:

- While a restore is active (region pinned at start), every cancellable block mutation
  inside the region is cancelled: break/place, explosions, pistons, fluid flow, fire,
  growth/fade/spread/decay, physics, buckets, dispensers, entities changing blocks,
  bone meal, sponge, entity block form. Player movement/teleport into the region is
  blocked during the freeze.
- When `arena.protection-enabled` is true, captured structure cannot be broken or
  exploded outside a restore either, using the snapshot's `isSolidAt`; admin bypass
  permission applies. Player-placed blocks over captured coordinates stay breakable
  through an in-memory override set that is cleared on restore/reload.
- `EntitySweeper` removes loose entities inside the region before capture/restore, except
  players and entities tagged as arena furniture via persistent data.

### Commands and permissions

One root `/bg` (alias `/battleground`), plain dispatch, permission checked at each
action.

`battlegrounds.use`:
- `/bg`, `/bg help` - help
- `/bg join` - enter the round
- `/bg leave` - return to the hub

`battlegrounds.admin`:
- `/bg round start|end|settime <seconds>`
- `/bg restore` - retry a locked reconcile
- `/bg map [id]` - list maps or switch the active map (IDLE only)
- `/bg map capture` - capture the active map snapshot (IDLE, no players inside)
- `/bg pos1`, `/bg pos2` - set the sender's pending selection corners
- `/bg setregion` - apply the sender's pending selection to the active map (IDLE or LOCKED)
- `/bg setspawn` - set the active map's deploy spawn to the sender's position (IDLE or LOCKED)
- `/bg sethub` - set the hub return point to the sender's position (any time)
- `/bg reload` - reload config and arena data (IDLE or LOCKED)

Arena-shaping actions are refused while `RUNNING` or `RESTORING`: the region, spawn,
protection target and snapshot must not change under live participants or an in-flight
reconcile. The hub point is outside the arena and may change any time.

Console can run `/bg round ...`, `/bg restore`, `/bg reload`; positional commands
require a player.

### Configuration

`config.yml` (few, intentional keys):

```yaml
round:
  duration-seconds: 1200
  warning-seconds: 15
  pause-when-empty: true
arena:
  protection-enabled: true
  restore:
    ms-per-tick: 30
    blocks-per-tick: 256
    chunks-per-tick: 4
hub:
  world: world
  x: 0.5
  y: 64.0
  z: 0.5
  yaw: 0.0
  pitch: 0.0
```

Invalid values are clamped with a warning. Everything else is a Java constant, not a
config option.

### Persistence

- `config.yml`: Paper's own config.
- `arena.yml`: maps, active id, deploy spawns (atomic save).
- `battleground/arena/<mapId>/snapshot.bin`: the only block source of truth.
- Nothing about the live round, roster or mode is persisted.

### Logging

- Enable: version, active map, region, snapshot presence.
- Restore start: map, cells, chunks, budget.
- Restore end: verified cells, chunks written, repair passes, duration.
- Every failure: reason, then the `LOCKED` announcement.
- No swallowed exceptions: engine callbacks catch only to fail the restore and log.

## Testing

- **Pure unit tests (no server):** `RoundClock` arithmetic (pause, warning, clamp,
  set-time, no advance outside `RUNNING`); `Round` transitions and roster rules;
  `ArenaSnapshot` bounds/cell-count/state lookup; codec round-trip, RLE, corrupt and
  oversized inputs, duplicate chunks, run overflow, total-cell cap; validator (wrong
  map/world/bounds, Y outside height, missing chunks, bad palette index, unparseable
  state); `MapIds`; `BlockKey`; `ArenaRestoreQueue` cursor/phase/progress; `ArenaChunkWork`
  budgets and ticket ledger; `ArenaVerification` chunk scan resumability.
- **Engine tests with injected `Deps` (no server):** clean arena reconciles without
  writes; changed cells restored; air erases player blocks; missing chunk retried then
  fails; unreadable cell fails; write exception fails; stale generation callback
  ignored; tickets released on success/failure/cancel; retries do not inflate progress;
  failed restore never reports 100%.
- **MockBukkit tests (1.21.11 lane):** config defaults/clamping, arena.yml round-trip,
  protection cancellation during a pinned restore, evacuation destination selection.
- **Second lane:** `paper26Test` recompiles the same sources against Paper 26.3 and runs
  the API-sensitive tests, proving the 1.21.11 floor really is compatible upward.
- **Build gate:** `gradlew build` (compile + all JUnit + jar) is the definition of done
  for every change; `paper26Test` before release.

Live in-game smoke test (join, round end, restore progress, verified reopen, retry after
a forced failure) is done on the test server when the plan reaches that stage.

## Non-negotiable requirements

| Requirement | Behaviour |
| --- | --- |
| Source of truth | The per-map snapshot only |
| Strategy | Compare-before-write full reconcile at every round end and every startup |
| Missing/invalid snapshot | Abort; arena `LOCKED`; never auto-capture (no map configured at all: `IDLE`, join refused) |
| Validation | Before any world write |
| Block coverage | Every captured cell, including air |
| Block entities | Not captured or restored in the foundation |
| Reads | Main thread, Paper API, budgeted by time |
| Writes | Main thread, physics off, budgeted by blocks |
| Chunk loads | Asynchronous, bounded, ticketed |
| Verification | Full write-free re-scan; bounded repair passes |
| Progress | Verified unique cells only |
| Failure | `LOCKED`; only an admin retry; no force start |
| Reopen | Only a verified reconcile |
| Game modes | One thin seam, one mode now |

## Revision after plan review (2026-12-08)

The implementation plan was reviewed before execution. These decisions supersede the
text above.

- **Commands:** Paper plugins register commands through the Brigadier lifecycle
  (`LifecycleEvents.COMMANDS` + `BasicCommand`), not a `commands` section in
  `paper-plugin.yml`. One `/bg` root with alias `battleground`.
- **Arena readiness:** new `ArenaReadiness { UNCONFIGURED, NEEDS_SNAPSHOT, READY, INVALID }`
  and `ArenaStatus`. A map cannot accept players unless its snapshot validates against
  the current region and world identity.
- **Recovery:** capture is allowed in `IDLE` or `LOCKED` (never while running or
  restoring), so a locked arena can be re-captured and then retried with `/bg restore`.
- **Round result:** `Round.end(EndReason)` returns an immutable `RoundResult`
  (round number, reason, participants, ended-at); `GameMode.onRoundEnd` consumes it
  before the active roster is cleared.
- **Restore workflow:** one `beginRestoreWorkflow()` freezes protection, evacuates the
  whole footprint, verifies it is empty, loads the snapshot and starts the engine for
  round end, startup recovery and retry alike.
- **World identity:** exact world UUID equality only. A recreated world with the same
  name is rejected.
- **Immutability:** `BlockPosition(int x, int y, int z)` records replace mutable
  `BlockVector` inside `ArenaRegion`.
- **Entities:** sweep before capture, before restore, and again after a verified restore
  before unfreezing. Furniture is an explicit PDC-tagged allowlist (armor stands, item
  frames, paintings, displays, markers, interactions) tagged at capture.
- **Protection:** protect every captured non-air block, not only solid ones. The restore
  freeze stays unconditional and unbypassable; normal protection stays configurable
  with admin bypass.
- **Snapshot codec:** CRC32C checksum, trailing-byte rejection, sorted chunks.
  `contentFingerprint` hashes palette and cells only.
- **Height bounds:** `WorldInfo.maxYExclusive`, checked with `maxY < maxYExclusive`.
- **Budgets:** default `ms-per-tick` is 5 (was 30); the section budget is removed.
- **Ticket release:** `TicketLedger.releaseAll()` returns failed keys, keeps failed
  leases tracked, and the engine exposes the failure count.
- **Clock:** warning is clamped below the round duration; the clock counts scheduled
  seconds and accepts lag drift.
- **Empty roster:** `pause-when-empty` pauses the clock; it never auto-ends the round.
- **Join:** teleport first, roll back on failure, then add to the round.
- **Build:** Gradle wrapper pinned to 9.9.3; no machine-specific JDK path in the repo;
  `check` depends on `paper26Test`, so `build` runs both lanes.
- **Kept against review advice:** Java 25 bytecode (JDK 25 is a hard requirement) and
  the PacketEvents dependency (a hard project requirement), and synchronous capture
  (documented shortcut with a volume cap and timing log; a budgeted capture engine is
  deferred).

## What is left to the builder

- Exact boss-bar copy and help text.
- Minor file layout choices inside the packages above, and which engine tests need
  MockBukkit versus pure fakes.
- The precise MockBukkit versions that match each Paper lane (the reference's pins are
  the starting point; adjust if resolution fails).
- Live smoke-test checklist execution once the plugin builds.
