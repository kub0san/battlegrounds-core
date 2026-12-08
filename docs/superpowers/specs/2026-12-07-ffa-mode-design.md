# FFA Mode, Economy, Market GUI & Loadout Editor — Design

Date: 2026-12-07 · Status: approved-by-spec (builder defaults documented below) · Plugin: battlegrounds-core (Paper 1.21.11 floor, 26.3 lane, Java 25)

## 1. Intent and why

The foundation plugin can run rounds (arena snapshot/restore, clock, roster) but has no gameplay: the placeholder `RespawnMode` grants nothing, tracks nothing. FFA is the first real mode and the template the future Battlegrounds mode will extend: fixed kit, respawn, kill-funded economy (10 credits/valid kill), a market GUI to spend them, a loadout editor to organise purchases, and — before any of that is safe — preservation of each player's own pre-round inventory and state.

## 2. Goals / non-goals / anti-goals

Goals: one fixed config-defined FFA kit; respawn FFA with authoritative round loadouts; round-scoped credits (default 10/kill, 0 starting); atomic market purchases from a config catalogue; staged loadout editor (save/discard, no creation/duplication); crash-safe original-inventory snapshots; `/bg market` + `/bg loadout` for participants; both Paper test lanes green.

Non-goals: Battlegrounds mode, mode registry, admin kit GUI, persistent economy/profiles, NPCs, winner logic beyond the existing timer/admin end, pagination framework for GUIs.

Anti-goals (failure): losing/duplicating a player's original items on join/leave/quit/death/crash; free or partial purchases; kit definition mutated by play; GUI item-movement leaks (shift-click, number-key, drag, collect-to-cursor, cursor leftovers); permanent storage of round purchases.

## 3. Constraints

- Existing `AGENTS.md` rules stand (per-map snapshot is sole arena truth; main-thread world access; failed restore stays LOCKED; Brigadier commands; Paper/Leaf). One explicit override from the spec: InventoryFramework 0.12.2 shaded via Shadow (relocated to `com.hizeric.battlegrounds.inventoryframework`) — it is a bundled library, not a server plugin dependency; PacketEvents remains the only plugin dependency.
- InventoryFramework patterns borrowed from `pvp-core` (GuiGuard protection shapes, pane priorities), not its architecture.
- Main thread only for all inventory/GUI work; no `Thread.sleep`; no new dependencies besides IF (+ Shadow build plugin).

## 4. Approaches considered

**A. Live-inventory-as-truth (rejected).** Grant kit into player inventory, purchases go straight there, respawn = keepInventory. Rejected: vanilla death/drops/cursor handling duplicates or loses items, disconnect semantics unclear, editor leaks directly into real inventory.

**B. Authoritative round loadout + session snapshot (chosen).** Two independent stores: (1) durable pre-round player snapshot restored on every exit path; (2) round-owned loadout array per player (kit-initialised, purchases added), applied to the live inventory on join/purchase-save/respawn and reapplied after any editor closes. Live inventory is a cache, never truth. Slightly more code, but every duplication/loss path has one owner. This is the spec's recommended model.

**C. Kit-only loadouts, purchases delivered only to live inventory (rejected).** Simpler, but purchases vanish on death — contradicts "purchases survive death".

Upgrade support: one upgrade kind only (`max-health` attribute modifier) instead of a generic stat framework — enough to prove the seam, reapplied on join/respawn, removed implicitly with round state (modifier keyed per offer; cleared by reapply logic on restore).

## 5. Components (new packages under `com.hizeric.battlegrounds`)

| Class | Owns |
|---|---|
| `player/PlayerSessionService` | Durable pre-round snapshots (storage/armor/offhand/held slot/health/food/level/exp/gamemode), capture-once, remove-once restore, startup pending-load, shutdown restore |
| `mode/FfaMode` | FFA rules: kill validation + stats, join/respawn/quit/end wiring across services |
| `mode/EliminationContext` | Record `(Player victim, @Nullable Player killer)` |
| `kit/KitDefinition` | Immutable validated template: storage slots, armor slots, offhand (deep-cloned in/out) |
| `kit/KitService` | Parses/validates kit config; builds a fresh loadout's stacks from the definition |
| `economy/CreditService` | Round-scoped balances; register/award/trySpend; clear at round end |
| `loadout/LoadoutService` | Authoritative per-player arrays; canFit/add (atomic pre-check), staged snapshot + validated commit, applyTo(player) |
| `market/MarketOffer`, `MarketCatalog`, `MarketService` | Config offers (stable id, price, limit, item or max-health upgrade); purchase validation/execution/upgrade levels |
| `gui/GuiService` | Opens market/loadout per player; eligibility predicate; close-all |
| `gui/common/GuiProtection` | IF click/drag guards adapted from pvp-core (read-only + editable shapes), eligibility checked every click |
| `gui/market/MarketMenu`, `gui/loadout/LoadoutEditorMenu` | Rendering only; delegate to services |

Modified: `GameMode` (elimination context + `onRespawn`/`onDisable` defaults), `RoundService` (context-aware death, respawn/disable hooks; otherwise untouched), `RoundListener` (killer extraction, death drops, respawn hook), `PluginSettings` (FFA section), `BgCommand` (`market`/`loadout`), `BattlegroundsCore` (wiring), `build.gradle.kts` (Shadow+IF), `config.yml`, `AGENTS.md` (dependency rule), tests harness. `RespawnMode` deleted.

## 6. Data flow

Join: `/bg join` → existing teleport → `FfaMode.onJoin`: session capture (before any grant) → credits register → loadout init from kit (or retained on mid-round rejoin) → applyTo → upgrades → heal/feed.
Kill: `PlayerDeathEvent` → listener extracts killer (DamageSource causing entity; projectile shooter via direct entity; `getKiller()` fallback) → `RoundService.onDeath(ctx)` → `FfaMode.onElimination` validates (both participants, killer≠victim, killer non-null, not already rewarded this life) → +10 credits, kill/death stats → drops cleared + keepInventory by listener.
Respawn: location from existing respawnTargets → `FfaMode.onRespawn`: reapply authoritative loadout + upgrades, full health/food, clear rewarded-dead flag.
Buy: MarketMenu click → `MarketService.purchase(uuid, offerId)` (participant + RUNNING + offer + limit + funds + fit) → deduct → grant (loadout add or upgrade level) → result enum → menu message + refresh (reopen). Grant failure after deduct refunds.
Editor: open stages deep copy → vanilla moves confined to editable slots by guards → Save: multiset-conservation validation (`isSimilar`-grouped) → commit + applyTo; Discard/close: applyTo authoritative (cursor cleared first). Post-save close reapplies the same committed state — leaks have nowhere to live.
Exit paths: leave → `onQuit` restores session; disconnect → same restore while player object valid; round end → restore all online participants from `RoundResult`, clear all round state, offline players keep pending snapshots (memory + file); plugin disable → `onDisable` restores online captured players + closes GUIs; crash/restart → pending snapshot files reload at enable, restored on next join (or on `/bg join` capture sees existing snapshot and round grant proceeds over it — original still safe).

## 7. Lifecycle invariants

1. Original inventory is captured before the kit is granted, and capture never overwrites an existing snapshot.
2. Restore is remove-once: snapshot map entry claimed before applying; file deleted only after successful apply; failure keeps the file and logs SEVERE.
3. Credits/loadout/stats are cleared exactly at round end (and disable); they survive death and disconnect-rejoin within the round.
4. A purchase either fully succeeds (credits deducted, item/upgrade granted, count incremented) or has zero net effect.
5. GUI actions re-validate participation + RUNNING on every click; GUIs close on death/quit/round-end/disable.
6. Kit/market definitions are never mutated by play (clones at every boundary); invalid config entries are skipped with warnings, never becoming free/negative offers.
7. Arena restore behaviour unchanged: mode/session failures must never open a round after a failed restore (session restore in onRoundEnd is exception-isolated by RoundService's existing modeCallback).

## 8. Configuration (defaults + balance assumptions)

`ffa.starting-credits: 0` (empty-handed start; first purchase after ~2 kills), `ffa.credits-per-kill: 10`. Kit default: iron sword, bow, 16 arrows, 4 cooked beef, iron helmet + chestplate. Market default (10/kill income): arrows×16 = 10, cooked beef×4 = 20, bow = 40, golden apple = 40, shield = 50, ender pearl×2 = 60, vitality (+4 max health, max 3) = 80, diamond sword = 150, diamond chestplate = 150. All prices/limits/materials/amounts config-editable; unknown material, duplicate id/slot, or negative price skips that entry with a console warning. Admin changes kit/market by editing `config.yml` and running `/bg reload` while no round is running.

## 9. Testing

Unit/MockBukkit per spec Part 8: credits (award rules, spend, clear), FfaMode (kill attribution matrix, duplicate-death guard, respawn reapply), kit parsing/cloning, market (atomicity, limits, unknown id, no-space, refunds, invalid config), loadout (fit/merge, snapshot isolation, commit validation rejects created items, kit immutable), sessions (round-trip, capture-once, restore-once, offline pending reload from disk, corrupt-file retention), GUI guard predicates + menu construction where MockBukkit supports IF, command eligibility. Live smoke test on the test server for real click/drag/death flows; anything MockBukkit can't prove is reported as untested in-game, not claimed verified.

## 10. Assumptions and leftover decisions

- Starting balance 0/kill reward 10: spec-mandated defaults (reward confirmed; balance unspecified → 0, configurable).
- Deaths by projectile credit the shooter; deaths where the causing entity is a player (melee/potion splash owner = causing entity player passes; snowball owner likewise via shooter resolution) credit that player. All other causes award nothing.
- Consumed items (food/arrows/pearls) are not decremented in authoritative state — respawn restores them. Deliberate, documented generosity of the round loadout; live-inventory pickups from the world are discarded at respawn/editor-close.
- Disconnect mid-round = session restored immediately, but round credits/loadout retained for a possible rejoin this round.
- Snapshot durability uses Paper `ItemStack.serializeAsBytes()` + Base64 in per-player YAML (chosen over Java serialization: MockBukkit's BukkitObject round-trip is broken, and byte serialization is component-aware on modern Paper; lifetime ≤ round on one server version). A snapshot written by one Minecraft version and read after a server upgrade mid-round may fail to deserialize: logged SEVERE, file retained for manual recovery, player inventory left untouched rather than partially restored. This is the one documented recovery limitation.
- Catalogue >36 offers: market shows first 36 slots (starter catalogue is 9); pagination is follow-up work if catalogues grow.
