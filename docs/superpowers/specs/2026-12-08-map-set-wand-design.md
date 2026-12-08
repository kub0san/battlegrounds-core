# Design: `/bg map set` one-shot map creation with selection wand / WorldEdit

Date: 2026-12-08 · Status: approved (approach A; remaining calls delegated to builder)
Plan: `.planning/2026-12-08-map-set-wand-worldedit/`

## Intent and why

Setting up an arena today is a five-step manual sequence (`pos1`, `pos2`,
`setregion`, step out of the arena, `map capture`, then `setspawn`/`reload`),
easy to get wrong or leave half-done on a fresh server. This change collapses
map creation into one command, `/bg map set [name]`, with a WorldEdit-style
wand for selecting the region when WorldEdit is not available.

## Goals

- `/bg map set [name]` creates a **new** map: saves its region and captures
  its snapshot in one command.
- Selection comes from WorldEdit's cuboid selection when WorldEdit is present
  and enabled; otherwise from our own in-memory selection (wand clicks or the
  existing `pos1`/`pos2` commands).
- With no selection available, the player is given the means to make one
  (our wand, or instructions to use WorldEdit) and told the exact command to
  re-run. Nothing is created.
- Creation is fail-closed: existing map name (including an omitted name
  resolving to an already-existing `default`), invalid map id, live round,
  or a player inside the new footprint all refuse without side effects
  beyond a possibly-given wand.

## Non-goals

- Updating an existing map's region via `map set` — stays `setregion` +
  `map capture` (which also remains the LOCKED-recovery path).
- Non-cuboid WorldEdit selections (ellipsoid, poly, …): rejected with a message.
- Removing or deprecating the legacy `pos1`/`pos2`/`setregion`/`map capture`
  commands; they keep working and feed the same selection maps.
- Auto-setting the deploy spawn, and a compile-time dependency on WorldEdit.

## Constraints (and one rule change)

- Project rule change, owner-requested: `AGENTS.md` currently says "One plugin
  dependency: PacketEvents. No WorldEdit." Amended to: PacketEvents is the only
  **required** dependency; WorldEdit is an **optional soft-depend**, accessed
  only reflectively at runtime, never linked at compile or class-load time.
- Snapshot remains the only source of truth for arena blocks; a failed
  capture on a new map leaves the map unplayable (`NEEDS_SNAPSHOT`/`INVALID`),
  never half-playable. Main-thread only; no new threads.
- Map ids stay single-sourced in `MapIds` (`[a-z0-9][a-z0-9._-]*`, normalized).

## Approaches considered

- **A — softdepend + reflection bridge, own wand fallback (chosen).**
  Declare WorldEdit optional in `paper-plugin.yml` (`required: false`,
  `join-classpath: false`); when enabled, read the player's selection
  reflectively through WorldEdit's own classloader. No compile dependency,
  both Paper test lanes unchanged, and any reflection failure degrades to
  the own-selection/wand path. Cost: brittle if WorldEdit reshapes its API —
  the surface used is tiny (session → selection → cuboid pos1/pos2/world).
- **B — compile-only WorldEdit API + softdepend.** Typed, but breaks the
  one-dependency rule harder, pins a coordinate that must track the server's
  WorldEdit build, and risks the Paper 26.3 lane.
- **C — detect WorldEdit, still require our `pos1`/`pos2`.** Still manual;
  defeats the purpose. Rejected.

## Design

### `/bg map set [name]` flow (`BgCommand.map`)

1. Admin + player only. Round must be `IDLE` (`RUNNING`/`RESTORING` refused by
   the existing live-guard; `LOCKED` also refused for creation — switching
   away would abandon the locked arena's restore duty; `map capture` remains
   the LOCKED-recovery tool).
2. Resolve the name: third argument if present, else `default`. More than one
   word → usage error. Normalize + validate via `MapIds`; if the id already
   exists in `ArenaStore`, fail ("map already exists") before any selection
   work or wand give.
3. Resolve the selection (below). If none is available: give the wand (or
   WorldEdit instructions), print the exact re-run command
   (`/bg map set <name>`, with the resolved name spelled out), and stop.
4. Build the candidate region from both corners (same world required).
   If any player is inside its horizontal footprint, refuse with
   "step outside and re-run" — selection is retained. (The executor who just
   clicked corners is normally inside; this mirrors the existing capture guard.)
5. `arenaStore.setRegion(name, …)` persists the new map (no spawn). On save
   failure, nothing is created (existing persist-or-revert) and the selection
   is kept. On success, the executor's two corners are cleared.
6. Switch the new map active (`switchTo` + `rounds.reload()`, as `/bg map <id>`
   does), then run the shared capture routine against the now-active map:
   snapshot write, furniture tag/sweep, status refresh. IO failure → message
   telling the admin to retry with `/bg map capture`; the map exists but is
   not playable until a snapshot validates.
7. Success messages state the remaining manual steps honestly: a new map has
   no deploy spawn, so readiness is not `READY` and protection is not armed
   until `/bg setspawn` (inside the arena) followed by `/bg reload`.

### Selection resolution order

1. **WorldEdit** (only when the plugin is enabled): reflective cuboid
   selection for the player. Complete cuboid → its pos1/pos2/world, also
   copied into our per-player corner maps. No selection or non-cuboid →
   instructions (`//wand`, left/right-click, re-run), no wand given.
   Reflection failure → warning log + fall through to our own selection.
2. **Own selection**: the existing in-memory `pos1`/`pos2` maps, however they
   were set (wand clicks or `pos1`/`pos2` commands). Incomplete → give wand
   (step below), instructions, exact re-run command.

### Wand (`BgCommand` as listener; no new service layer)

- Wooden axe (WorldEdit tradition), display name + lore via Adventure,
  tagged with a PDC `NamespacedKey(plugin, "selection_wand")`.
- Given only when WorldEdit is absent and selection incomplete; not duplicated
  if a tagged wand is already in the inventory/offhand. Leftovers drop at the
  player's feet (`addItem` remainder).
- `PlayerInteractEvent` (main hand, tagged item, clicked block):
  `LEFT_CLICK_BLOCK` → pos1, `RIGHT_CLICK_BLOCK` → pos2; event cancelled with
  item/block use denied so the axe does not strip or place. Admin permission
  re-checked per click — a wand that changed hands does nothing for non-admins
  (interaction still cancelled). Clicking air does nothing.
  `ArenaProtection` has no interact handler, so there is no listener conflict.
- `BlockBreakEvent` with a tagged wand in the main hand → cancelled, so
  setting pos1 in survival/creative never breaks the clicked block.
- Corners recorded through the same code path as `/bg pos1`/`pos2`, with the
  same coordinate message. Both corners set → message telling the player to
  run `/bg map set [name]` (no auto-create on the second click: corners may
  be adjusted, and the map name is only known to the command).
- Registered as a listener in `BattlegroundsCore`, alongside `RoundListener`.

### WorldEdit reflection bridge (isolated, duck-typed)

- One new class (e.g. `arena/WorldEditSelection`) with **no WorldEdit imports** —
  pure `java.lang.reflect`, so it loads safely with or without WorldEdit.
  Classes are loaded through WorldEdit's own plugin classloader
  (`join-classpath: false` keeps our loader from ever linking them).
- Chain: WorldEdit instance → session manager → session for the adapted
  player → selection for the adapted world → if the selection is a cuboid
  region, its pos1/pos2 block vectors and world. Exact signatures verified
  against current WorldEdit docs at implementation time (Context7) and
  recorded in `findings.md`.
- Result is an enum-ish outcome: `OK(corners)`, `NONE` (no/non-cuboid
  selection), `UNAVAILABLE` (reflection error; logged, caller falls back).

### Help, suggestions, descriptor

- Help gains `/bg map set [name]` as the primary admin setup line; legacy
  lines remain.
- Tab suggestions: `map` sub-suggestions gain `set` next to `capture` and ids.
- `paper-plugin.yml`: optional `worldedit` server dependency
  (`load: BEFORE`, `required: false`, `join-classpath: false`).
- `AGENTS.md` dependency line amended per Constraints above. README setup
  section updated if it documents the manual sequence.

## Testing

MockBukkit unit tests in `BgCommandTest` (both lanes run the same sources):

- `map set` with no selection gives exactly one tagged wand and creates nothing.
- Wand left/right clicks (fired `PlayerInteractEvent`s) set corners; with the
  player then outside, `/bg map set other` creates + activates `other` and a
  snapshot exists for it.
- Wand in hand cancels `BlockBreakEvent`; without the wand it does not.
- `/bg map set` when `default` exists fails and creates/changes nothing.
- `/bg map set <invalid id>` fails.
- `/bg map set` while a round is running fails.
- Player inside the footprint → refused, selection kept; step out, re-run succeeds.
- Legacy path still works: `pos1`/`pos2` commands feed `/bg map set`.

WorldEdit-present behaviour cannot be exercised in MockBukkit (no WorldEdit
classes); it is verified manually on a live server with WorldEdit installed
(selection read, no wand given), and the bridge test seam is the duck-typed
result mapping. Definition of done remains `.\gradlew.bat build` (both lanes).
