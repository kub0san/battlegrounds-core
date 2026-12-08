# FFA Mode, Economy, Market GUI & Loadout Editor — Design (Revised)

Date: 2026-12-07, revised 2026-12-08 · Status: **implemented 2026-12-08** — owner approved the
recommended call on every §17 open decision (OD-1 accept saveData handoff, OD-2 accept location
side-effect, OD-3 config consumables, OD-4 no-credit delayed deaths, OD-5 saturation captured,
OD-6 fail-closed >36) and the §18 divergences were implemented in the same change ·
Plugin: battlegrounds-core (Paper 1.21.11 floor, 26.3 lane, Java 25) · Revision report:
`2026-12-08-ffa-design-revision-report.md`

> **Implementation status note.** The repository already contains an implementation of the
> *pre-revision* design (commit `3f7d130`). This document is the revised target design. Where the
> current code diverges, §18 lists it explicitly; those divergences are follow-up implementation
> work for a separate task after this revision is approved. Nothing in this revision changes code.

## 1. Intent

The foundation runs rounds (arena snapshot/restore, clock, roster). FFA is the first gameplay mode: one fixed kit, respawn, kill-funded credits (**10 per valid kill — confirmed**), a market to spend them on durable equipment, consumables and one upgrade kind, and a loadout editor for purchased equipment. Two independent state families must never be conflated: the player's **original session state** (theirs before the round, crash-safe) and **round-player state** (temporary, discarded at round end).

## 2. Goals, non-goals, anti-goals

Goals: safe capture/restore of original state across leave, disconnect, death, round end, disable and crash; pending recovery completed *before* any new round join; immutable base kit strictly separated from editable purchased equipment; consumables that can never be replenished by respawn or GUI use; atomic prepare-and-commit purchases; precise kill attribution; both Paper lanes green.

Non-goals: Battlegrounds mode (the design keeps a selectable-kit seam, §5, but does not build it), mode registry, persistent economy, admin kit GUI, market pagination, winner logic beyond the existing timer/admin end.

Anti-goals (failures): losing or duplicating original items in any crash window; granting a kit over an unrecovered inventory; capturing temporary FFA inventory as "original"; editor/GUI replenishment or duplication; battlegrounds upgrade modifiers surviving session cleanup (especially offline); partial purchases; invalid config becoming free items.

## 3. Constraints and verified integration points

Foundation behaviour is preserved (snapshot-only arena truth, failed restore stays LOCKED, main-thread Bukkit access, Brigadier `/bg`). Verified current seams (2026-12-08):

- `RoundService.join` teleports first, then roster-adds, then calls `mode.onJoin` (§7 needs a pre-join recovery gate *before* teleport — see §7.3). `leave`/`onQuit` call `mode.onQuit` after roster removal; `endRound` calls `mode.onRoundEnd(result)` (roster already cleared, `RoundResult.participants` intact); mode callbacks are exception-isolated except `isRoundComplete`.
- `RoundListener` owns `PlayerDeathEvent`/`PlayerRespawnEvent`/`PlayerQuitEvent`/`PlayerJoinEvent`. Death currently returns a respawn boolean the listener uses to clear drops + `keepInventory`.
- `/bg reload` **already exists** (`BgCommand`, admin-only, refused while RUNNING/RESTORING); `/bg market` and `/bg loadout` exist from the pre-revision implementation. Reload re-parses full settings then swaps the holder (§14).
- InventoryFramework 0.12.2 shaded/relocated via Shadow (as in `pvp-core`), explicit plugin-owner constructors (classloader lookup fails under MockBukkit and is fragile when relocated). PacketEvents remains the only server plugin dependency.

## 4. Confirmed requirements vs proposed defaults

| Item | Status |
|---|---|
| 10 credits per valid player kill | **Confirmed** |
| Starting credits 0 | Proposed default (configurable) |
| Kit: iron sword, bow, 16 arrows, 4 cooked beef, iron helmet+chestplate | Proposed default (configurable) |
| Market prices/limits in §9 | Proposed defaults (configurable) |
| Vitality +4 max health, max 3, 80 | Proposed default (configurable) |
| Consumable classification list (§8.3) | Proposed default (configurable) |
| Delayed-death policy: no credit (§11) | Proposed policy — open decision OD-4 |
| >36 offers: fail-closed market | Proposed policy — open decision OD-6 |

## 5. Architecture (modules and seams)

Deep modules over shallow pass-throughs; GUI classes are adapters with no game rules.

- **`player/PlayerSessionService`** — owns original-state snapshots: format/version, durable write, recovery status per player, restore+handoff. Interface: `capture`, `recoverIfPending(player)` (used by join gate and join/enable recovery), `restoreAndConsume`, `hasPending`, `removeOwnModifiers` coordination. Session recovery state is *separate* from round membership (§7.1).
- **`loadout/RoundPlayerState` + `LoadoutService`** — owns everything round-scoped per player (§8). Interface hides composition/reconciliation: `applyTo(player)`, `reconcileConsumables(player)`, `preparePurchase`/`commitPurchase` helpers live here and in MarketService.
- **`economy/CreditService`** — balances only (register/award/trySpend on copies for prepare-commit).
- **`kit/KitDefinition`, `KitService`** — immutable template → per-player `BaseKitAssignment` (kit id seam for future selectable kits; FFA always assigns the single configured kit).
- **`market/MarketService`, `MarketCatalog`** — catalogue validation, prepare-and-commit purchases (§9), upgrade levels and modifier application/removal (§10).
- **`mode/FfaMode`** — thin wiring of lifecycle events to the above; owns kill validation/stats and the death guard.
- **`gui/*`** — rendering and click routing only; eligibility re-checked per interaction (§12).

## 6. Snapshot scope — every modified property, explicitly

| Property | FFA/round modifies? | Disposition |
|---|---|---|
| Storage (36), armor (4), offhand, held slot | Yes (kit/purchases applied) | **Captured + restored** |
| Health | Yes (damage; healed full on join/respawn) | **Captured + restored**, clamped to max *after* own-modifier removal (§10) |
| Food level | Yes (set to 20 on join/respawn) | **Captured + restored** |
| Saturation | Not set by FFA (decays naturally) | Captured + restored (cheap; avoids quiet divergence) — OD-5 |
| XP level, progress, total | Not set by FFA; vanilla death drops orbs in-round | **Captured + restored** (level+exp+total); round-earned XP is not authoritative and is discarded on exit |
| Game mode | Not modified by FFA | Captured + restored defensively (documented: a mid-round admin change is overwritten on exit) |
| Max-health attribute *base value* | Never | **Untouched** — only battlegrounds-owned modifiers are added/removed (§10) |
| Other attributes/modifiers | No | **Untouched**; cleanup removes only `NamespacedKey(plugin,"ffa_…")` modifiers |
| Potion effects | Not granted/removed by FFA | **Deliberately untouched** (round effects end naturally; no capture, no clearing) |
| Flight (`allowFlight`/flying) | No | Untouched |
| Fire ticks | No (damage source only) | Untouched |
| Location | Round teleports (existing RoundService) | Not in snapshot; `saveData()` side-effect handled in §7.4/OD-2 |
| Cursor item | Transient | Never captured; cleared on every restore/apply path |
| Inventory title/open GUI | Transient | Closed on exit paths (§12) |

## 7. Player session snapshot lifecycle (crash-safe)

### 7.1 Two-axis state model

Per player, independently:

- **Session recovery state:** `CLEAN` (no snapshot) · `PENDING` (validated snapshot on disk, recovery not durably completed) · `RECOVERING` (transient, main-thread) · `BLOCKED` (snapshot exists but unreadable/incompatible).
- **Round membership:** `NOT_IN_ROUND` · `ACTIVE` · `RETAINED_OFFLINE` (disconnected mid-round; round progress kept, §13) · round state discarded at round end for everyone.

A snapshot exists only while `ACTIVE` (or `RETAINED_OFFLINE` after a *failed* quit-restore). `PENDING` at connect/enable means the previous session never completed recovery.

### 7.2 Capture (before any grant)

1. Only from `CLEAN`. If a snapshot already exists, capture is a no-op that returns `ALREADY_PRESENT` — it never overwrites (protects against capturing temporary FFA state as original).
2. Serialize (storage/armor/offhand via `ItemStack.serializeItemsAsBytes`, scalars per §6) with envelope: format version, player UUID, capture time, SHA-256 checksum of payload.
3. Write to `<uuid>.yml.tmp` in the snapshot directory, `force()` the channel, then `Files.move(tmp, dest, ATOMIC_MOVE|REPLACE_EXISTING)`; on `AtomicMoveNotSupportedException` fall back to plain replace (Windows may refuse atomic replace over an open/existing target — the temp+rename still shrinks the torn-write window, and the checksum detects any tear that remains). Best-effort directory `force` where the platform allows.
4. Only after the rename succeeds is the in-memory state `PENDING`-backed and the kit allowed to be granted. **Decision:** if persistence fails, the kit grant is **refused** (join fails cleanly, player untouched) — an in-memory-only original would be lost on crash, and granting over it recreates exactly the loss this design exists to prevent. (Differs from current code; see §18.)
5. Load validation: version must equal supported; checksum must match; stack arrays must decode with expected lengths; health/food in range. Failure → `BLOCKED` (file retained, player warned, manual recovery path documented; never silently dropped, never partially applied).

### 7.3 Recovery gate — before any new join

`PENDING`/`BLOCKED` players may not join a round. `RoundService.join` must consult a pre-join gate *before* teleport/roster-add (new default `GameMode.canJoin(player)` seam; FfaMode implements it):

1. `PENDING` → attempt recovery now (§7.4). Success → `CLEAN`, join may proceed. Then, still pre-teleport, the gate performs the fresh capture (§7.2) for the new session; only a durably persisted snapshot lets the join proceed to teleport/grant.
2. Failure or `BLOCKED` → deny join with a clear message; snapshot retained; no kit granted; player is not teleported and not a participant.
3. Recovery is also attempted automatically at `PlayerJoinEvent` and, for players already online when the plugin enables (no join event will fire — e.g. `/reload`-style enable or plugin reload), by scanning `Bukkit.getOnlinePlayers()` during enable and recovering each `PENDING` player. Recovery is idempotent: repeated attempts either complete once or keep failing safely.

### 7.4 Restoration and durable handoff

Order (main thread): remove own upgrade modifiers (§10) → claim snapshot (`RECOVERING`; file retained) → apply §6 properties (clamp health vs base max) → clear cursor → **`player.saveData()`** → only then consume: delete file (tombstone-on-delete-failure as today) and mark `CLEAN`.

Guarantees, honestly bounded (Paper API: `saveData()` "saves location, health, inventory, motion… into `<uuid>.dat`" — verified present on 1.21.11 and 26.3 via `javap` + Paper Javadoc):

- **Process crash after `saveData()` returns:** original state is in `.dat`; consuming the snapshot is safe. ✔ guaranteed by ordering.
- **Crash between apply and `saveData()`:** `.dat` still holds FFA state, snapshot file still exists → `PENDING` on restart → §7.3 recovery reapplies. ✔ no loss.
- **OS/power loss:** `saveData()` gives no documented fsync guarantee; a just-written `.dat` could theoretically be lost while our snapshot delete also reached disk. Residual risk accepted and documented (OD-1); mitigation available (defer consumption until next login) was rejected as it breaks idempotent recovery semantics.
- **`saveData()` throws/fails:** snapshot retained, player stays `PENDING`, joins denied, in-memory applied state is *not* trusted as durable. Never delete the only copy on failure.
- Location side-effect: `saveData()` also persists current location (arena, because restore precedes the hub teleport in `RoundService.leave`). Accepted: startup/join evacuation already moves players out of a frozen arena footprint. OD-2 records the alternative (reorder restore after teleport) if the owner prefers.

### 7.5 Crash windows (summary)

| Window | State on restart | Outcome |
|---|---|---|
| During temp write | Temp file orphaned, dest absent/old | Checksum/absence → no snapshot; capture simply never happened (join had not granted yet) |
| After rename, before grant | Valid `PENDING` | Recovery gate applies/restores before any join |
| In-round crash | `.dat`=FFA state, snapshot valid | §7.3 recovery on connect |
| Apply→`saveData` crash | `.dat`=FFA, snapshot valid | Recovery reapplies |
| `saveData`→delete crash | `.dat`=original, snapshot still present | Recovery reapplies same original idempotently (inventory setters overwrite; no duplication), then consumes |
| Delete fails | Tombstone `consumed:true` | Loader discards tombstone, never resurrects |

## 8. Round-player state: base kit vs purchased equipment

### 8.1 Structure (per participant, round-scoped, in-memory only)

```text
RoundPlayerState
├── credits: int
├── kills, deaths: int
├── deathGuardRewardedThisLife: boolean
├── baseKit: BaseKitAssignment        // immutable after assignment
│   ├── kitId (seam; FFA: the one configured kit)
│   ├── durableStacks: template slots (storage/armor/offhand) — never edited
│   └── consumableCounts: signature → count   // initialised from kit amounts
├── purchased: PurchasedEquipment
│   ├── ownedDurables: multiset of ItemStack (identity = isSimilar group)
│   ├── arrangement: slot[36] references into ownedDurables (editor-owned)
│   └── consumableCounts: signature → count
└── upgrades: offerId → level
```

Item *identity* for ownership/conservation is the `isSimilar` group (material + meta/components, amount excluded). The editor operates only on `arrangement` over `ownedDurables`; base-kit stacks are not present in the editor inventory at all, so they cannot be moved, deleted or duplicated there. (Current whole-inventory multiset conservation is the divergence in §18.)

### 8.2 Composition (`applyTo`) — the only writer of the live round inventory

1. Base-kit durable stacks at their template slots.
2. Purchased durables at arrangement slots; a slot occupied by base kit displaces that purchased stack to the first free storage slot (deterministic order).
3. Consumables (base + purchased counts): fill remaining free storage slots, merging to max stack size, deterministic material order.
4. Armor/offhand: base-kit template wins; purchased armor/offhand only via arrangement-applied armor/offhand slots when the base slot is empty (editor validates slot eligibility per item type — armor pieces only into armor arrangement slots, etc.).
5. Cursor cleared before apply. Live pickups/world items are not authoritative and are overwritten by the next apply.

### 8.3 Consumables: classification, tracking, reconciliation

- **Classification:** material ∈ configured `ffa.consumables` set (default proposal: arrows, cooked beef + other foods, golden/enchanted apples, ender pearls, chorus fruit, snowballs, eggs, splash/lingering potions, firework rockets, milk buckets, honey bottles, ominous bottles). Anything unlisted is durable (operator responsibility; documented).
- **Tracking:** authoritative per-signature **counts** (base and purchased buckets separate, same signature merges when granted).
- **Reconciliation (monotonic-decrease rule):** at death (before drops are cleared), at editor open, at editor close *before* apply, at disconnect, and at purchase: `authoritative := min(authoritative, liveCountInStorage+Offhand)`. Consumption, dropping, storing elsewhere, or losing items can therefore only decrease the count; splitting/merging stacks changes nothing; world pickups never increase it. Editor save/discard/open/close can never raise a count — the editor does not edit consumable stacks at all (counts are displayed read-only).
- **Respawn policy (chosen): consumables remain consumed.** Respawn grants exactly the reconciled remaining counts. No refill, ever. Exploits tested: respawn, editor open/close/save/discard, disconnect/reconnect, moving/splitting/combining, dropping (dropped copy is the only copy — death reconciliation sees the lower live count), moving into unauthorized containers (treated as consumed).

## 9. Market: prepare-and-commit purchases, catalogue policy

### 9.1 Transaction (all rules in `MarketService`, none in the GUI)

1. Validate eligibility (round RUNNING, participant), offer exists in current catalogue, purchase limit, balance ≥ price.
2. Prepare on copies: proposed balance, proposed `PurchasedEquipment` (durable added to owned set + arrangement first-fit, or consumable count += amount), proposed upgrade level+1.
3. Validate the complete proposal: composition (§8.2) fits the 36+armor+offhand space with consumable merging; limits still satisfied.
4. Commit together: swap state (balance, purchased, upgrades), then apply to live player (composition), then apply/remove+add the upgrade modifier (§10). Post-validation steps are plain setters; a `RuntimeException` during live-apply leaves authoritative state committed-and-consistent (next apply reconciles the view) and is logged — no refund path exists or is needed.
5. Round ends / eligibility lost mid-interaction: step 1 revalidation fails the purchase with zero effect; open GUIs are closed by protection (§12).

### 9.2 Catalogue validation (fail-closed where it matters)

Per-entry (skip + actionable warning): unknown/non-item material, amount outside 1..maxStack, negative or missing price, max-purchases < 0, max-health offer with non-positive `upgrade-amount`, unknown type, blank/duplicate id. Conflicting definitions: duplicate id is the only conflict rule (same material under different ids/prices is legitimate). **Catalogue-level:** more than 36 offers → whole market disabled with SEVERE log (no silent truncation, no pagination framework for a config error — OD-6); zero valid offers with the section present → market disabled. Disabled market renders as unavailable; rounds continue.

## 10. Max-health upgrade lifecycle (owned modifiers only)

- Identity: one modifier per offer, `NamespacedKey(plugin, "ffa_max_health_" + sanitizedOfferId)`, operation `ADD_NUMBER`, amount = per-level × level. Single-modifier recompute (remove own key, then add if level > 0) makes application idempotent — duplicates impossible.
- Remove/reconcile points: purchase (recompute), respawn (recompute from levels), join (recompute), **leave and disconnect** (remove before session restore), **round end** (remove for online participants), **recovery** (remove all catalogued `ffa_max_health_*` keys from the recovering player before health restore — covers offline-at-round-end players whose `.dat` still carries the modifier), **plugin disable** (remove for online; offline covered by recovery). Clearing the in-memory level map is never treated as cleanup by itself.
- Only battlegrounds-owned keys are ever removed; base values and other plugins' modifiers are untouched.
- Health adjustment: raising max never heals; lowering max clamps current health to the new max (`setHealth(min(current, newMax))`, guarding dead players).

## 11. Killer attribution and the 10-credit reward (precise)

Resolution from `PlayerDeathEvent`'s `DamageSource` (Paper Javadoc: `getCausingEntity` is "the entity to which the damage is ultimately attributed if the receiver is killed… if damaged by a projectile, the shooter/thrower"): (1) causing entity is a Player → killer. (2) Else direct entity is a Player → killer. (3) Else direct entity is a Projectile with Player shooter → killer (defensive; normally subsumed by (1)). (4) Else **null — no credit**. `getKiller()` is deliberately **not** used for credit (last-damager semantics would inconsistently credit delayed deaths).

| Case | Killer | Credit |
|---|---|---|
| Melee by participant | attacker | ✔ if victim participant |
| Arrow/snowball/egg/potion by participant | shooter/thrower (causing entity) | ✔ |
| Player primed TNT / environmental-after-hit (fall, lava, cactus) | causing entity is not a Player/null | ✘ (explicit policy, OD-4) |
| Self-inflicted (own arrow/TNT suicide) | victim themself | ✘ (killer = victim excluded) |
| Non-participant damages participant to death | non-participant | ✘ |
| Participant kills non-participant | — (victim not in round; death ignored) | ✘ |
| Mob/environment, unresolvable source | null | ✘ |

Reward conditions (all must hold): victim is a participant, killer is a participant, killer ≠ victim, death guard not already set for this life. Exactly **10 credits** (`ffa.credits-per-kill`, default 10 — confirmed value; changing the config is an operator choice). Death guard: set on first counted death; cleared on successful respawn, on (re)join without respawn (death-screen disconnect), and at round start/end. While dead no second death event can occur, so a delayed/failed respawn cannot double-pay.

## 12. GUIs (InventoryFramework 0.12.2, focused layer)

Per-player menu instances only; no shared mutable GUI state; GUI never owns credits/items/upgrades.

- **MarketMenu** (read-only): offer icon/name/lore/price, owned-count/limit, player balance; click → `MarketService.purchase(player, offerId)` → result message, reopen on success (tokenised registration so the old close cannot unregister the new menu). Drags into the screen, shift-clicks, collect-to-cursor cancelled.
- **LoadoutEditorMenu** (editable arrangement only): shows purchased durables in arrangement slots + read-only consumable-count display + base kit **absent**. Save validates the staged arrangement against `ownedDurables` (same multiset, legal slots per item type, stack limits) and commits via `LoadoutService` only; Discard/close discards. Reconciliation (§8.3) runs on open and on close-before-apply, so close can never replenish.
- **Protection matrix** (both menus): eligibility re-checked on every click/drag (fail → cancel + close); ordinary clicks confined per above; shift-click into screen cancelled; number-key/offhand swaps into non-editable or editor slots cancelled; double-click collect-to-cursor always cancelled; drags touching non-editable screen slots cancelled; cursor cleared on editor close; drop actions from the top screen impossible (top clicks that would move items out of *editable* slots are the staged move itself — authoritative state untouched until a valid Save, and close reapply wipes live copies). Round end / disconnect / death close menus via `GuiService` tokens; a stale menu's handlers re-validate and no-op.

## 13. Lifecycle flows

Owners: **S** = PlayerSessionService, **R** = round state (FfaMode/services), **RS** = RoundService, **G** = GuiService. "Persist" = disk writes.

1. **First join:** RS gate `canJoin` = S.recoverIfPending (no-op if `CLEAN`) + S.capture durable (§7.2) → teleport/roster → FfaMode.onJoin: R init (credits, base kit, empty purchased) → apply → heal. Persist: snapshot (at gate). Fail: recovery or capture-persistence failure at the gate → join denied before teleport, player untouched (§7.2.4). Continue: yes.
2. **Reconnect mid-round:** JoinEvent → S: no pending (quit-restore consumed it) or pending-from-failed-quit → recover first (§7.4) → then `/bg join` gate passes → `onJoin` resumes retained R state (credits/purchases/stats), fresh capture of the just-restored original. Persist: snapshot (new). Fail: recovery fails → join denied, R retained untouched. Continue: only after recovery.
3. **Pending snapshot at connect:** JoinEvent/enable-scan → S.recoverIfPending: remove own modifiers → apply → `saveData()` → consume. Persist: `.dat` then delete. Fail: stays `PENDING`/`BLOCKED`, join denied (§7.3). Continue: outside round only.
4. **Death/respawn:** DeathEvent → RS.onDeath(ctx): FfaMode counts death, guard set, reward per §11, consumable reconciliation (live inventory still intact). Listener clears drops + keepInventory. RespawnEvent → location, guard cleared, R.applyTo (remaining consumables only), upgrade recompute, heal. Persist: none. Fail: dead player cannot interact; guard blocks duplicates. Continue: yes.
5. **Valid kill reward:** as §11 — R.credits.award(killer, 10), stats++. No persistence. Fail: none (in-memory); invalid → no-op.
6. **Purchase:** §9.1 prepare→validate→commit→apply. Persist: none (round state memory-only by design). Fail at validation: zero effect. Continue: yes.
7. **Editor save:** stage ← owned durables; on Save validate conservation+slots → commit arrangement → applyTo. Persist: none. Fail: authoritative unchanged, message, close discards. Continue: yes.
8. **Editor discard/close:** reconcile consumables (min-rule) → applyTo authoritative. Persist: none. Fail: n/a. Continue: yes.
9. **Normal leave:** G.closePlayer → remove own modifiers → S.restoreAndConsume (apply→saveData→delete) → RS teleports hub (location side-effect §7.4). Session state is clean on exit; round state R is *retained* while the round runs for a possible rejoin (§13.2) and discarded for everyone at round end. Persist: `.dat`, snapshot delete. Continue: outside round.
10. **Unexpected disconnect:** PlayerQuitEvent → G.close (editor close-handler must not fight restore: close applies R view, then restore overwrites — order close→restore), reconcile consumables, remove own modifiers, S.restoreAndConsume while the Player object is still valid. Persist: `.dat` (saveData) + vanilla disconnect save. Fail: snapshot stays `PENDING` → §13.3 on reconnect. Continue: rejoin per §13.2.
11. **Round end, all online:** RS.endRound → FfaMode.onRoundEnd: per participant close GUI, remove own modifiers, restore+consume; then clear all R. RS restore workflow evacuates arena. Persist: `.dat` ×N. Fail: per-player failure keeps that snapshot `PENDING` (recovery next connect); round/arena flow unaffected. Continue: no.
12. **Round end with offline participants:** R cleared for all (including offline); online restored as §13.11; offline keep `PENDING` snapshots (their `.dat` may still hold FFA state *and* possibly a stale vitality modifier — recovery removes own modifiers first, §10). Persist: snapshot files remain. Continue: on reconnect §13.3, then clean.
13. **Plugin disable:** FfaMode.onDisable: G.closeAll → remove own modifiers online → restore+consume online → clear R. Offline players: snapshots remain `PENDING`. Persist: `.dat` for online. Fail: retained snapshots recover at next enable (§7.3 scan). Continue: n/a.
14. **Server restart with pendings:** enable: S loads+validates all snapshots (corrupt → `BLOCKED`); scan already-online players and recover; future connects recover at JoinEvent. No round exists yet (RS starts closed until arena reconciled). Persist: as §7.4 per player. Continue: join gate enforces.
15. **Restore fails / corrupt:** apply/saveData failure → snapshot retained, state `PENDING`, join denied, SEVERE log with manual-recovery instructions; corrupt/unreadable → `BLOCKED`, file retained forever until an operator removes/fixes it (recapture blocked). Never partially apply; never delete the only copy. Continue: outside round only.

## 14. Commands and configuration

Existing (verified): `/bg join|leave|market|loadout|reload|restore|map|round|pos1|pos2|setregion|setspawn|sethub`. Reload semantics (preserved, tightened): admin-only; refused while RUNNING/RESTORING; parse the *entire* new settings (kit + catalogue validation per §9.2) before swapping the holder — no partial application; active round state is never mutated by reload (it cannot run mid-round); arena snapshot/restore untouched. Market disabled-by-validation (§9.2) is reported on reload output/log.

## 15. Lifecycle invariants

1. No kit is granted over a `PENDING`/`BLOCKED` session; capture never overwrites an existing snapshot; temporary FFA state is never captured as original.
2. Snapshot consumption happens only after `saveData()` succeeds (or verified tombstone); failure retains the snapshot and denies joins.
3. Base kit is immutable and structurally absent from the editor; purchased durables are conserved by ownership, consumables only decrease (min-rule) and are never refilled by respawn/GUI.
4. Purchases are prepare-and-commit: validation failures have zero observable effect (no deduct-then-refund path).
5. Battlegrounds-owned modifiers are removed at every session exit (leave, disconnect, round end, disable, recovery) — including offline players via recovery; other modifiers/base values are never touched.
6. Credits/loadouts/upgrades/stats live and die with the round; original-state snapshots live independently of them.
7. GUI actions re-validate eligibility; stale menus cannot mutate state.
8. Arena restore/locking semantics unchanged; session failures never open a round after a failed restore.

## 16. Test plan

Unit (MockBukkit/pure): snapshot scope round-trip per §6 row; version/checksum validation; torn temp file ignored; atomic-replace fallback path; corrupt → BLOCKED+retained; restore-failure retains file; recovery gate denies join while pending and allows after recovery (§7.3); already-online recovery scan; repeated recovery idempotent (no dup/loss). Loadout: base kit uneditable (absent from editor model), owned-durable conservation valid/invalid saves, slot-legality, stack limits/meta identity, consumable min-rule across death/editor-open-close/disconnect/drop/split-merge/container-store, composition displacement. Death/reward: every §11 table row, duplicate death event, guard reset via respawn and via death-screen-disconnect+rejoin, exactly 10. Market: prepare-commit validation failures (funds/limit/capacity/eligibility/round-end-during-GUI) leave balance+state byte-identical, >36 catalogue disables market, invalid entries skipped, upgrade cap. Upgrades: applied once (single key), respawn reconcile, removal on leave/disconnect/round-end/disable/recovery, foreign modifiers preserved, health clamp on max decrease. GUI: click/shift/number-key/offhand/collect/drag/cursor/drop/close-with-cursor cases per §12, two-player independence, eligibility loss and round-end with open GUI, stale-menu no-op.
Integration: existing foundation suite unchanged-green; arena restore/locking untouched; both lanes (`test` 1.21.11, `paper26Test` 26.3) compile+pass. Live smoke (reported separately, never claimed from unit tests): enable on Leaf 26.3, bot-driven join/editor/purchase/death/leave/crash-recovery; crash-window tests that MockBukkit cannot prove (real `saveData` `.dat` contents) are marked live-only.

## 17. Open decisions (needs owner approval)

- **OD-1 Power-loss residual (§7.4):** accept `saveData()`-ordered handoff (process-crash-safe, power-loss best-effort) vs defer snapshot consumption to next login (safer vs power loss; complicates idempotent recovery and lets a restored player accumulate new items that a later reapply would clobber). *Recommendation: accept §7.4 as-is.*
- **OD-2 `.dat` location side-effect:** accept arena location persisted by restore-then-teleport ordering (evacuation covers it) vs restructure `RoundService.leave` to restore after teleport (new seam). *Recommendation: accept.*
- **OD-3 Consumable classification:** config list (recommended, defaults proposed in §8.3) vs hardcoded material categories.
- **OD-4 Delayed/environmental deaths:** no-credit policy (recommended; precise and abuse-proof) vs a last-damager window (needs justified duration/rules; `getKiller()` semantics). Owner-visible gameplay choice.
- **OD-5 Saturation in snapshot scope:** include (recommended) or drop for minimal scope.
- **OD-6 >36 offers:** fail-closed whole market (recommended) vs skip excess with SEVERE (risks silent omission) vs pagination (deferred).

## 18. Divergence appendix — current implementation (`3f7d130`) vs this revision

For the follow-up implementation task; not fixed by this design-only revision: whole-inventory loadout + multiset conservation instead of base/purchased separation (§8); consumables refilled on respawn/editor-close (§8.3 fixes); snapshot deleted after apply without `saveData()` handoff (§7.4); `/bg join` proceeds over a pending snapshot (§7.3 gate absent); no already-online recovery scan (§7.3); vitality modifiers not removed on leave/round-end for offline players (§10); `getKiller()` fallback in attribution (§11); deduct-then-refund purchases (§9.1); >36 offers silently truncated (§9.2); per-stack comma codec instead of `serializeItemsAsBytes` (§7.2). Saturation not captured (§6).

## 19. References

Paper Javadoc (`jd.papermc.io`): `Player.saveData()`/`loadData()`; `DamageSource.getCausingEntity()`/`getDirectEntity()`. API surface verified with `javap` on paper-api 1.21.11 and 26.3 jars (Gradle cache): `saveData`, `serializeItemsAsBytes`/`deserializeItemsFromBytes`, `DamageSource`, `AttributeModifier(NamespacedKey,…)` + `AttributeInstance` modifier accessors — identical on both lanes. Foundation: `docs/superpowers/specs/2026-12-07-battlegrounds-core-foundation-design.md`, `docs/superpowers/plans/2026-12-07-battlegrounds-core-foundation.md`. GUI patterns: `pvp-core` `GuiGuard`/`GuiScreen` (read-only vs editable shapes, explicit plugin owner).
