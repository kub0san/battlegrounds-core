# AGENTS.md - battlegrounds-core

Paper plugin, Java 25, base package `com.hizeric.battlegrounds`. Licensed GPL-3.0.

## Build & verify

- `.\gradlew.bat build` - both test lanes plus the jar (definition of done).
- `.\gradlew.bat test` - Paper 1.21.11 lane.
- `.\gradlew.bat paper26Test` - Paper 26.3 lane (same sources, newer API + MockBukkit).
- JDK 25 under `C:\Tools\Java` on this machine; CI installs Temurin 25.

## Rules

- The per-map snapshot is the only source of truth for arena blocks. Never add a diff
  ledger, a fallback block source, or a path that opens a round after a failed/skipped
  restore.
- World access on the main thread only. Chunk loads are async; writes are main-thread
  with physics off. Never `Thread.sleep`.
- Any failed restore leaves the round `LOCKED`; only a verified reconcile reopens it.
- PacketEvents is an optional, unused plugin dependency (declared `required: false` in
  `paper-plugin.yml`; `join-classpath: true` still loads it first when present, and the
  code never calls its API, so the plugin runs standalone without it);
  WorldEdit is an optional soft-depend read reflectively at runtime (no compile or
  classpath link, own wand fallback). No FAWE or WorldGuard. InventoryFramework 0.12.2 is the one bundled library: shaded and
  relocated to `com.hizeric.battlegrounds.inventoryframework` via Shadow for the GUIs.
- Commands register through Paper's Brigadier lifecycle (`LifecycleEvents.COMMANDS` +
  `BasicCommand`); `paper-plugin.yml` has no `commands` section.
- Block-state snapshot/restore is test-covered. Block-entity handler families (inventory
  containers, loot tables, signs, skulls, decorated pots, brushable blocks) are registered
  and implemented in code but not yet test-verified per family at runtime, so treat that
  coverage as implemented rather than verified, with no guarantee. Block-entity/furniture
  state with no registered handler is not restored.
- Paper/Leaf, not Folia.
