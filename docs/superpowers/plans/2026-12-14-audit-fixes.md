# Audit Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix every validated finding from the 2026-12-14 whole-repo audit (GitHub issues #11–#49 plus the five follow-up issues filed for previously dropped items), wave by wave, with tests, ending in a green `./gradlew.bat build` (both test lanes + shaded jar).

**Architecture:** Sequential waves grouped by file overlap (same-file waves never run in parallel). Each wave is handed to a fresh `coder` subagent with exact issue bodies, files, test expectations, and a commit instruction; the orchestrator reviews each wave diff before starting the next. Smallest fix per issue; no unrelated cleanup; delete dead code only in its designated wave.

**Tech Stack:** Java 25, Paper API (1.21.11 floor lane + 26.3 lane), Gradle + Shadow, JUnit Jupiter 6 / MockBukkit, `gh` for issue closing after merge.

**Spec:** GitHub issues #11–#49 (audit of 2026-12-14) + 5 follow-up issues (perf×2, projectile admin bypass, wand hands/permissions, generation-counter invariant). Issue bodies carry evidence `file:line` — **re-verify line numbers on this branch** (audit ran on dependabot branch `16a23a6`; this worktree bases on `master` `cf16bab`).

## Global Constraints

- AGENTS.md rules bind every wave: per-map snapshot is the only source of truth; never open a round after a failed/skipped restore (any failed restore leaves round `LOCKED`); world access main thread only; never `Thread.sleep`.
- DoD per wave: relevant tests pass in-wave; `./gradlew.bat build` green before the wave is marked done (both lanes).
- One atomic conventional commit per wave (`fix:`, `test:`, `chore:`, `docs:`), referencing issue numbers. No push until the final integration report (owner pre-approved the campaign; push/PR is the last step).
- Ponytail full: smallest complete fix, reuse existing patterns (e.g. `ArenaSnapshotStore.syncDirectory`, `safeHubLocation`), no new abstractions/dependencies unless the issue demands it.
- Where an issue says "profile first" (perf pair), do not optimize blind — measure, then fix or close with data.

## Review Focus

- Failed join / restart paths must never apply a stale session snapshot over newer inventory (#11, #19).
- No code path may call `round.restoreSucceeded()` except after an explicitly successful engine result (#14).
- Capture/promote paths must never swap the baseline while a round is live or the arena is unverified (#17, #28).
- Persistence writes (arena.yml, integrity.state, session files) must survive power loss per existing durability pattern (#23).
- Map-id handling must have exactly one validator; invalid ids are rejected, never aliased (#12).

---

## Wave 1 — Session data loss (#11, #18, #19)

**Files:** `round/RoundService.java`, `mode/FfaMode.java`, `player/PlayerSessionService.java`; tests `RoundServiceTest`, `PlayerSessionServiceTest`, `FfaModeTest`.

- [ ] #11: on every post-`canJoin` failure return in `RoundService.join` (teleport false, deploy-region, evacuate, `round.join` false), consume/discard the capture just made. Test: cancelled deploy teleport leaves `hasPending == false`.
- [ ] #18: per-file `IOException` catch around tombstone delete in `loadPending`; scan continues. Test: failing delete does not abort recovery scan.
- [ ] #19: durable consumed marker written before `saveData` handoff is considered complete; marked snapshots are consume-only on load. Test: restart after failed consume does not re-apply.
- [ ] Run `./gradlew.bat build`. Commit `fix(session): stop failed joins and restarts overwriting newer inventories (#11, #18, #19)`.

## Wave 2 — Map ids & command guards (#12, #17, #26, #27, #29)

**Files:** `command/BgCommand.java`, `arena/ArenaMapRegistry.java`, `util/MapIds.java`, `arena/ArenaStore.java`; tests `BgCommandTest`, `ArenaStoreTest`, `MapIdsTest`.

- [ ] #12: single validator — `BgCommand` uses `ArenaMapIds`; `ArenaMapRegistry.normalize` rejects invalid ids (no `default` alias); delete or delegate `util.MapIds`. Test: `setRegion("a.b",…)` and >32-char ids rejected, `default` untouched.
- [ ] #17: apply IDLE/LOCKED gate (+ no-players-inside where applicable) to `arena capture confirm`. Test: confirm refused while RUNNING.
- [ ] #26: catch palette-overflow `IllegalStateException` at `map capture`/`map set` call sites (message, no stack trace).
- [ ] #27: `sethub` writes config via temp-file + atomic move; preserve comments (text-level edit) or explicitly document loss in code. Test: injected save failure leaves original file intact.
- [ ] #29: clear `pos1/pos2` on `PlayerQuitEvent` and on map switch/create outcomes. Test: quit clears selection.
- [ ] Build green. Commit `fix(command): single map-id validator and guarded capture/sethub paths (#12, #17, #26, #27, #29)`.

## Wave 3 — Restore engine fail-open, watchdog, hygiene (#14, #15, #40, gen-invariant issue)

**Files:** `arena/restore/ArenaRestoreEngine.java`, `round/RoundService.java` (tickRestore only); tests `RoundServiceTest` + new engine-level tests if harness allows (else Wave 10 backfills).

- [ ] #14: `tickRestore`/`completeRestore` open only on explicit engine success; CANCELLED/IDLE treated as failure → `LOCKED`. Test: cancelled restore locks, never opens.
- [ ] #15: progress watchdog — ticks since last state change beyond bound (derive from existing budgets; make it a named constant) fails restore → `LOCKED` with log. Test: never-completing load eventually locks.
- [ ] #40: clear `snapshot`/`palette` unconditionally in `stopCurrent`/`resetCounters`.
- [ ] gen-invariant: comment the invariant at stale-generation drop sites and clamp counter decrements at 0 (or assert); test cancel-during-inflight leaves engine reusable.
- [ ] Build green. Commit `fix(restore): fail closed on cancel, add progress watchdog, clear stale engine state (#14, #15, #40)`.

## Wave 4 — Round-open gates & lifecycle (#13, #31, #32, #41, #43)

**Files:** `round/RoundService.java`, `round/RoundListener.java`; tests `RoundServiceTest`, `RoundListenerTest`.

- [ ] #13: gate `join`/`startRound` on `!arenaStatus.needsRestore()` (message tells admin to `/bg restore`); map switch while IDLE with DIRTY marker does not silently enable joins. Test: DIRTY after switch blocks join.
- [ ] #31: clock-tick exceptions handled separately from restore failures — log and end/lock the round, no per-second spam loop. Test: throwing mode cannot wedge a RUNNING round.
- [ ] #32: `endRound` does not reconcile/reopen when `onRoundEnd` callback fails (lock + retry guidance). Test: throwing callback ⇒ not reopened cleanly.
- [ ] #41: participant death suppresses drops for ELIMINATE too (or defer session restore post-event). Test with fake ELIMINATE mode: originals retained, no drops.
- [ ] #43: all exit/rollback teleports use `safeHubLocation`; release vehicle/passenger before teleport (reuse `ArenaEvacuation.release` logic). Test: rollback target outside footprint.
- [ ] Build green. Commit `fix(round): gate joins on integrity and fail closed on lifecycle errors (#13, #31, #32, #41, #43)`.

## Wave 5 — Persistence durability (#20, #22, #23, #24)

**Files:** `arena/snapshot/ArenaSnapshotStore.java`, `arena/ArenaStore.java`, `arena/ArenaIntegrity.java`, `player/PlayerSessionService.java`; tests `ArenaSnapshotStoreTest`, `ArenaStoreTest`, `PlayerSessionServiceTest`.

- [ ] #22: `load` falls back to `snapshot.bin.bak1..N` on decode/IO failure, logging which file was used. Test: corrupt primary recovers from bak1.
- [ ] #23: fsync temp file + best-effort directory sync in `ArenaStore.save`, `ArenaIntegrity.write`, session `persist` (reuse `ArenaSnapshotStore` pattern).
- [ ] #24: size caps in `loadStaged` (same 64 MB) and before player-YAML parse; discard/expire orphan staged files at startup. Tests: oversized files refused.
- [ ] #20: freeze region during capture (reuse restore freeze) or mark dirty + require verify — pick freeze if wiring is small, else dirty-marking; capture must not silently mark CLEAN over a mutating world. Test per chosen mechanism.
- [ ] Build green. Commit `fix(persistence): backup fallback, fsync/dirsync, size caps, frozen capture (#20, #22, #23, #24)`.

## Wave 6 — Capture lifecycle (#16, #28, #29-confirm)

**Files:** `arena/ArenaCaptureService.java`, `command/BgCommand.java`, `arena/EntitySweeper.java` (call-site only); tests `BgCommandTest` + new `ArenaCaptureServiceTest` skeleton.

- [ ] #16: staged capture/promote tags furniture (`EntitySweeper.tagFurniture`) like direct capture. Test: staged path tags furniture.
- [ ] #28 (orchestrator call): plain `/bg map capture` refused while `LOCKED`; deliberate recovery stays available via staged `force` path; messages must not advise `/bg restore` against a just-captured unverified baseline. Update `captureIsAllowedWhileLockedForRecovery` test to the new contract.
- [ ] #29-confirm (GitHub #29): remove pending entry only after successful promote. Test: failed promote remains confirmable.
- [ ] Build green. Commit `fix(capture): tag furniture on staged path, refuse unverified LOCKED capture (#16, #28, #29)`.

## Wave 7 — GUI & market smalls (#45, #46, #48)

**Files:** `gui/GuiService.java`, `gui/loadout/LoadoutEditorMenu.java`, `gui/loadout/DiscardConfirmMenu.java`, `market/MarketService.java`; tests `LoadoutEditorMenuTest`, `MarketServiceTest`.

- [ ] #45: skip deferred GUI reopen when `!plugin.isEnabled()` in both close handlers. Test: disable with dirty editor open is clean.
- [ ] #46: clear cursor only after `applyTo` succeeds (both menus). Test: failed apply preserves cursor stack.
- [ ] #48: surface `applyTo` failure to player; do not report plain SUCCESS. Test: projection failure is messaged/distinct result.
- [ ] Build green. Commit `fix(gui): shutdown-safe menu close, cursor-safe apply, honest purchase result (#45, #46, #48)`.

## Wave 8 — Status & integrity markers (#30, #31)

**Files:** `arena/ArenaStatus.java`, `arena/restore/ArenaRestoreEngine.java`, `round/RoundService.java`; tests `ArenaStatusTest`, `RoundServiceTest`.

- [ ] #30: don't cache world-not-loaded INVALID (or include loaded-state in cache key). Test: world loads ⇒ READY without reload.
- [ ] #31: mark integrity CLEAN only after post-restore readiness passes; failure branch re-marks FAILED/DIRTY. Test: post-restore readiness failure leaves marker non-CLEAN.
- [ ] Build green. Commit `fix(arena): stop caching world-unloaded state; CLEAN only after verified reopen (#30, #31)`.

## Wave 9 — Reload & shipped config (#21, #36, #49)

**Files:** `round/RoundService.java`, `arena/ArenaRegeneration.java`, `BattlegroundsCore.java`, `config/PluginSettings.java`, `arena/ArenaConfig.java`, `src/main/resources/config.yml`; tests `PluginSettingsTest`, `ShippedConfigTest`, `FfaConfigTest`.

- [ ] #21: `/bg reload` actually applies arena engine/protection config (wire to live settings) — or, only if wiring is large, say restart-required explicitly. Preference: wire it.
- [ ] #36: one shared `blocks-per-tick` range constant for both layers. Test: boundaries agree.
- [ ] #49: ship extended `arena.restore` knobs uncommented with defaults/comments (except any proven inert one, which #33 handles).
- [ ] Build green. Commit `fix(config): live arena reload, unified tick clamp, documented restore knobs (#21, #36, #49)`.

## Wave 10 — Test backfill (#34, #47)

**Files:** new/extended tests under `src/test/java/.../arena/restore/`, `.../blockentity/`, `.../arena/` (integrity), `.../arena/` (capture service).

- [ ] #34: `ArenaRestoreEngine` tests with fake writer/world double — failure→retry→success, cancel-during-inflight (with Wave 3), non-convergence locks, BE reconcile accounting.
- [ ] #47: per-family block-entity handler round-trips (inventory, loot, signs, skulls, decorated pots, brushable); `ArenaIntegrity` persist/mark tests; `ArenaCaptureService` stage/expire/confirm/cancel tests.
- [ ] Build green. Commit `test: engine, block-entity, integrity and capture-service coverage (#34, #47)`.

## Wave 11 — Cleanup, perf, build/CI hygiene (#35, #37, #38, perf×2, projectile, wand)

**Files:** dead-code sites per #35 (incl. `ArenaEvacuation`, `PlayerSessionService`, `ArenaProtection`, `ArenaMap`, `ArenaConfigLoader`, `ArenaRegeneration` overload), `round/RoundListener.java`, `arena/ArenaProtection.java`, `command/BgCommand.java` (wand), `build.gradle.kts`, `.github/workflows/ci.yml`, `arena/restore/WritePlanner.java` + `ArenaRestoreEngine.java` (perf, only if measured hot).

- [ ] #35: delete dead API (`evacuateAsync` or wire it — default: delete; `restoreAllOnline`/`pendingCount`; `clearPlayerPlaced`; `withRegion/withSpawn`; `handles`; `DEFAULT_MAP_ID` alias; unused start overload + loader if truly unreferenced; test-only accessors kept only with justification comment). Grep whole tree before each deletion. Update tests that used test-only hooks.
- [ ] projectile issue: resolve shooter for admin bypass in furniture/damage checks. Test: admin arrow bypasses, non-admin arrow cancelled.
- [ ] wand issue: permission check before cancel; both hands consistent. Test both.
- [ ] perf×2: profile first (add a quick benchmark via existing test harness or a one-off timed run on a large synthetic snapshot); optimize only hot paths (per-chunk fetch hoist; incremental layout counters); record numbers on the issues. If not hot, close with data.
- [ ] #37: split dependency-submission so build job is `contents: read`.
- [ ] #38: investigate pinned paper-api release availability; pin if a real release exists, else enable Gradle dependency locking for the floor lane with a comment — never break the build to satisfy this.
- [ ] #33 (NMS dead path, docs half): if no NMS module is coming in this campaign, annotate `nms-section-threshold` + loader log/config comments as inert-unless-module-present (Wave 9 covers knobs; keep consistent).
- [ ] Build green. Commit(s): `chore: remove dead code … (#35)`, `fix: projectile/wand consistency (…)`, `chore(ci/build): … (#37, #38)` as separate atomic commits.

## Wave 12 — Integration & close-out

- [ ] Full `./gradlew.bat build` on both lanes; fix any cross-wave breakage.
- [ ] Per-issue checklist: every issue #11–#49 + 5 follow-ups verified fixed or closed-with-data (perf), with commit refs.
- [ ] Whole-branch self-review of diff vs issues; update plan checkboxes.
- [ ] Push branch + open PR (owner pre-approved campaign); close issues via PR merge or `gh issue close` with commit references. No merge to master without owner review of the PR.

## Self-review notes

- Coverage: every audit issue maps to exactly one wave (perf pair + projectile + wand + gen-invariant in Wave 11; #33 split across Waves 9/11 docs note).
- Sequential waves are deliberate: RoundService, BgCommand, PlayerSessionService, and ArenaRestoreEngine recur across waves — parallel coders on the same file would collide.
- Test-first where the issue names a test; engine tests land in Wave 10 but Wave 3 coder adds minimal tests inline if the harness supports it.
