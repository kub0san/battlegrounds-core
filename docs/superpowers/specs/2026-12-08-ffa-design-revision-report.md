# FFA Design Revision Report — 2026-12-08

Scope: design-only revision of `2026-12-07-ffa-mode-design.md` (status now **awaiting-review**).
No Java, build, config or test files were changed by this revision (verify: `git status` shows
only the two spec documents). Note: the repository already contains a pre-revision implementation
(commit `3f7d130`); §18 of the revised spec lists every divergence as follow-up work.

## Architectural changes (summary)

1. **Session recovery is now a two-axis state model** (recovery state × round membership, §7.1)
   with a durable handoff: remove own modifiers → apply → `Player.saveData()` → only then consume
   the snapshot. Crash windows are tabled per stage (§7.5) with honest guarantees (§7.4).
2. **Recovery-before-join gate** (§7.3): pending snapshots are recovered and *verified* before a
   new join; capture also moves into the pre-teleport gate so persistence failure refuses cleanly.
   Already-online players are recovered by an enable-time scan (no `PlayerJoinEvent` assumption).
3. **Snapshot scope is now an explicit per-property table** (§6), including saturation/XP-total
   in, potion effects/flight/fire untouched, base attribute values never written.
4. **Round-player state split** (§8): immutable `BaseKitAssignment` vs `PurchasedEquipment`
   (owned durables + arrangement + consumable counts). The editor physically cannot contain base
   kit items; whole-inventory conservation is gone.
5. **Consumables reconciled by a monotonic min-rule** (§8.3): counts only decrease; respawn
   policy = remain consumed; editor open/close/save/discard can never replenish.
6. **Purchases are prepare-and-commit** (§9.1) — no deduct-then-refund path.
7. **Market >36 offers fails closed** (§9.2) instead of silent truncation.
8. **Upgrade modifiers get an ownership lifecycle** (§10): single stable key per offer,
   remove-own-only cleanup at leave/disconnect/round-end/disable/recovery (incl. offline players).
9. **Killer attribution is a precise resolution chain** (§11) with an explicit case table;
   `getKiller()` deliberately unused for credit; no invented time window.
10. **Reload semantics verified and tightened** (§14): `/bg reload` already exists, whole-settings
    parse-before-swap, refused mid-round (existing `blockedWhileLive`).

## Findings disposition

| # | Finding | Resolution in revised spec |
|---|---|---|
| §3 Critical | Snapshot delete-after-apply not crash-safe | §7.2 temp+fsync+atomic-move, version+SHA-256; §7.4 `saveData()` handoff before consumption; §7.5 window table; failure retains snapshot, joins denied |
| §4 Critical | Join over pending snapshot | §7.3 gate (recover → verify → fresh capture → teleport), enable-time already-online scan, §7.1 states |
| §5 High | Snapshot scope undefined | §6 per-property disposition table (health/food/saturation/XP/gamemode captured; attributes/effects/flight/fire untouched-with-reason) |
| §6 Critical | Kit vs purchased not separated | §8.1 `RoundPlayerState` structure; §8.2 composition; §12 editor contains purchased durables only |
| §7 Critical | Consumable replenishment | §8.3 classification, counts, min-rule reconciliation, remain-consumed respawn policy, exploit list |
| §8 High | Max-health cleanup undefined | §10 stable key, idempotent recompute, six removal points incl. offline-via-recovery, health clamp rule |
| §9 High | Attribution imprecise | §11 chain (causing → direct → projectile-shooter), 10-row case table, guard lifecycle, no-window justification |
| §10 High | Disconnect lifecycle vague | §7.1 two-axis model + §13 flows 2/9/10/12/14 with owners/persist/failure per transition |
| §11 | Refund-based atomicity | §9.1 prepare-and-commit, round-end/eligibility cases |
| §12 | Silent >36 truncation | §9.2 fail-closed catalogue policy; per-entry validation list |
| §13 | Defaults treated as settled | §4 confirmed-vs-proposed table (only 10/kill confirmed) |
| §14 | Commands assumed | §3/§14 verified against current `BgCommand` (market/loadout/reload all exist; reload blocked mid-round) |
| §15 | GUI edge cases | §12 per-menu design + protection matrix; tokenised registration retained |
| §16 | Architecture conflation | §5 module seams; session vs round-player state separated (§7.1/§8.1) |
| §17 | Lifecycle diagrams missing | §13 fifteen flows + §7.5 crash-window table |
| §18 | Test plan gaps | §16 mapped to invariants, unit/integration/live distinguished |

## Paper API research (this revision)

Verified via `javap` on paper-api 1.21.11-R0.1 and 26.3.build.200 jars plus Paper Javadoc
(`jd.papermc.io`): `Player.saveData()` exists on both lanes and synchronously writes the player's
`<uuid>.dat` (location/health/inventory/motion) — the basis of the §7.4 handoff, with the
power-loss caveat recorded as OD-1. `DamageSource.getCausingEntity()` is documented as the entity
ultimately attributed if the receiver is killed (projectile → shooter/thrower), which grounds the
§11 chain. `ItemStack.serializeItemsAsBytes`/`deserializeItemsFromBytes` exist on both lanes
(recommended codec in §7.2 over the current per-stack encoding). `AttributeModifier(NamespacedKey,…)`
constructions and `AttributeInstance` key-based modifier accessors exist on both lanes (§10).
Subagents A/B were dispatched but hit the environment usage limit; API verification was done
directly by the orchestrator and cross-checked against the current code.

## Open decisions (owner approval needed — spec §17)

OD-1 power-loss residual risk acceptance · OD-2 `.dat` location side-effect ordering ·
OD-3 consumable classification configurability · OD-4 delayed-death credit policy ·
OD-5 saturation in snapshot scope · OD-6 >36-offer fail-closed policy. Recommendations are in the
spec; none blocks reading the rest, but OD-1/OD-4/OD-6 change guarantees or gameplay and should be
explicitly approved.

## Assumptions needing owner sign-off

All §4 "proposed defaults" (starting credits, kit contents, catalogue prices/limits, vitality
values, consumable list). The confirmed 10-credits-per-kill reward is unchanged.

## Confirmation

Design-only: no Java source, build configuration, plugin metadata, runtime config, or tests were
modified for this revision; the only changed files are this report and the revised specification.
The pre-existing implementation (commit `3f7d130`) is untouched and its divergences are listed in
spec §18 for a follow-up implementation task after approval.
