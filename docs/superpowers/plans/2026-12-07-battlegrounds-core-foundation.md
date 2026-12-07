# battlegrounds-core Foundation Implementation Plan (revision 2)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. The active progress tracker is the planning-with-files plan in `.planning/`.

**Goal:** Build a new Paper plugin, `battlegrounds-core`, with a round lifecycle and a verified snapshot-based arena regeneration system.

**Architecture:** One round model owns phase, roster and clock; one thin `GameMode` hook varies elimination/completion rules. Arena regeneration is a budgeted, async-chunk-loaded, main-thread compare-before-write reconcile against a per-map snapshot, followed by a full write-free verification scan; any failure locks the arena.

**Tech Stack:** Java 25, Paper API (floor 1.21.11, target 26.3), Gradle Kotlin DSL (wrapper 9.9.3), JUnit 5, MockBukkit, PacketEvents declared as the only plugin dependency.

**Spec:** `docs/superpowers/specs/2026-12-07-battlegrounds-core-foundation-design.md` (copied from `C:\Projects\battlegrounds-core-design.md` in Task 1; the design doc carries a revision section for every change below).

## Review disposition

| Review item | Disposition |
| --- | --- |
| Paper commands via Brigadier lifecycle, not `paper-plugin.yml` | **Accepted.** Verified against Paper docs. Tasks 13/14 use `LifecycleEvents.COMMANDS` + `BasicCommand`. |
| Snapshot capture has no performance control | **Partly accepted.** Capture stays a synchronous admin-only action (documented shortcut, 16M-block volume cap, timing log), not a second engine. A budgeted capture engine is deferred. |
| Arena readiness state | **Accepted.** `ArenaReadiness` + `ArenaStatus`; a map cannot accept players unless its snapshot validates against the current region/world. |
| Recovery is a dead end when `LOCKED` | **Accepted.** Capture is allowed in `IDLE` or `LOCKED`; after a recovery capture the admin runs `/bg restore`. |
| Evacuation test contradicts its implementation | **Accepted.** Configured hub may be in another world; fallback destinations must be outside the footprint in the arena world. |
| Round end clears the roster before the mode sees it | **Accepted.** `Round.end(EndReason)` returns an immutable `RoundResult`; `GameMode.onRoundEnd(RoundResult)`. |
| Startup recovery does not freeze protection | **Accepted.** One `beginRestoreWorkflow()` freezes, evacuates, verifies empty, loads and starts for every restore. |
| World identity too permissive | **Accepted.** Exact world UUID equality only. |
| `ArenaRegion` is not immutable | **Accepted.** Immutable `BlockPosition` records replace `BlockVector`. |
| Entity sweeping misses unloaded chunks | **Accepted (lifecycle version).** Sweep before capture, before restore, and again after a verified restore before unfreezing; furniture is an explicit PDC-tagged allowlist. |
| Protection of non-solid blocks | **Accepted.** Protect every captured non-air block; restore freeze stays unconditional and unbypassable. |
| Empty roster leaves a round running | **Kept, documented.** `pause-when-empty` (default true) means pause, never auto-end. Tests added for leave and quit. |
| End transition inside the death event | **Accepted.** Death only updates the roster; the running clock task checks `mode.isRoundComplete` on its next tick and ends there. |
| Join is not transactional | **Accepted.** Teleport first, roll back on failure, then add to the roster. |
| Reload does not call `reloadConfig` | **Accepted.** |
| Warning can exceed round duration / clock drift | **Accepted for the clamp; drift documented.** Warning is clamped below the duration; the clock counts scheduled seconds and lag drift is an accepted shortcut. |
| Snapshot checksum / trailing bytes / deterministic chunk order | **Accepted.** CRC32C, trailing-byte rejection, sorted chunks. |
| `contentFingerprint` includes `capturedAt` | **Accepted.** It hashes palette + cells only; metadata identity is compared separately. |
| Height-bound inclusive/exclusive | **Accepted.** `WorldInfo.maxYExclusive`, checked with `maxY < maxYExclusive`. |
| Block-entity limitation must be explicit | **Accepted.** README and design doc state it as a product limitation. |
| Placeholder tests | **Accepted.** The three placeholders are replaced with concrete tests, plus the async scenarios below. |
| Section budget has no purpose | **Accepted.** Sections are removed from `Policy`/`WorkBudget`. |
| Ticket release failure is hidden | **Accepted.** `releaseAll()` returns the failed keys, keeps failed leases tracked, and the engine exposes the failure count. |
| 30 ms default budget is aggressive | **Accepted.** Default is 5 ms; block/chunk caps stay. |
| Java 21 bytecode for 1.21.11 | **Rejected.** The project requires JDK 25; Java 25 bytecode is kept. |
| Remove PacketEvents until used | **Rejected.** PacketEvents is an explicit non-negotiable requirement of this project. It stays declared even though the foundation does not call it. |
| Live integration checkpoints after Tasks 5/8/9/12 | **Partly accepted.** Mid-plan live checks are not possible because the composition root is one place; the final phase runs the checks in staged order (capture, restore, protection, round) and stops at the first failure. Each stage also has unit coverage. |
| Explicit reference source paths per task | **Accepted.** Each task lists them. |

## Global Constraints

- Java 25 toolchain and Java 25 bytecode; JDK at `C:\Tools\Java\zulu25` (machine setup, never committed).
- Paper only, minimum 1.21.11, intended latest 26.3; not Folia.
- Base package `com.hizeric.battlegrounds`; group `com.hizeric`.
- PacketEvents is the only plugin dependency and is declared in `paper-plugin.yml` (`load: BEFORE`, `required: true`, `join-classpath: true`). No foundation code calls its API.
- No other plugin or runtime dependencies; no Shadow plugin, no bundled libraries.
- Snapshot is the only source of truth for arena blocks. No diff ledger, no fallback block source.
- All world access on the main thread; async chunk loads only; writes with physics off.
- Any failed, skipped or unreadable restore leaves the round `LOCKED`; only a verified reconcile opens it.
- GPL-3.0 license (derived from the GPL-3.0 reference project).
- `.\gradlew.bat test` runs the 1.21.11 lane; `.\gradlew.bat paper26Test` runs the 26.3 lane; `check` depends on both, so `.\gradlew.bat build` is the definition of done for each task.
- Write files as UTF-8 (PowerShell defaults to ASCII on Windows).

## Review Focus

Five failure modes the spec implies but no single feature owns. Each is pinned by a test in the task named here.

1. **A non-roster player inside the arena when a round ends** (admin, spectator, misplaced player): they must be evacuated too, or the restore must not start. Test in Task 12.
2. **A restore cancelled or failed mid-write**: chunk tickets must be released or the leak reported, and no stale async callback may write afterwards. Tests in Task 8.
3. **Server restart with a dirty arena, or a configured map with no snapshot**: startup must reconcile before join opens, and a broken configured map must lock, never silently open. Tests in Task 12.
4. **A snapshot captured before the region bounds, world or height changed**: readiness/validation must reject it before any world write or round start. Tests in Tasks 6 and 12.
5. **A round end triggered twice** (clock + admin + mode): only one restore may run and only one completion may open. Test in Task 12.

---

## File Structure

```
battlegrounds-core/
  build.gradle.kts, settings.gradle.kts, gradle.properties
  gradlew, gradlew.bat, gradle/wrapper/*
  .github/workflows/build.yml
  .gitignore, .gitattributes, LICENSE, README.md, CONTRIBUTING.md, AGENTS.md
  docs/superpowers/specs/2026-12-07-battlegrounds-core-foundation-design.md
  docs/superpowers/plans/2026-12-07-battlegrounds-core-foundation.md
  src/main/resources/paper-plugin.yml
  src/main/resources/config.yml
  src/main/java/com/hizeric/battlegrounds/
    BattlegroundsCore.java
    config/PluginSettings.java, SettingsHolder.java
    util/BlockKey.java, MapIds.java
    arena/ArenaRegion.java, BlockPosition.java, ArenaMap.java, ArenaMapRegistry.java,
          ArenaStore.java, ArenaReadiness.java, ArenaStatus.java, ArenaEvacuation.java,
          EntitySweeper.java, ArenaProtection.java
    arena/snapshot/ArenaSnapshot.java, ArenaSnapshotCodec.java, ArenaSnapshotStore.java,
          ArenaSnapshotValidator.java
    arena/restore/RestoreHandle.java, ArenaRestoreEngine.java, ArenaRestoreQueue.java,
          ArenaChunkWork.java, ArenaVerification.java, SectionStateReader.java
    round/RoundState.java, RoundClock.java, Round.java, RoundResult.java, EndReason.java,
          RoundService.java, RoundListener.java, RestoreProgress.java
    mode/GameMode.java, EliminationDecision.java, RespawnMode.java
    command/BgCommand.java
  src/test/java/com/hizeric/battlegrounds/...
```

**Refinement vs the design doc:** `RoundService` uses a narrow `RestoreHandle` interface (implemented by `ArenaRestoreEngine`) so round orchestration is testable with a fake restore. The engine keeps its own `Deps` seam.

**Invariants established before implementation:**

1. A map cannot accept players unless `ArenaStatus.readiness() == READY`.
2. Every restore begins with arena protection frozen.
3. No player remains horizontally inside the region when a restore starts.
4. No restore writes before complete snapshot validation.
5. No restore reports success before complete verification.
6. Any restore failure leaves the round `LOCKED`.
7. A cancelled restore cannot write through a stale callback.
8. A new capture cannot replace a valid snapshot until it is complete and durably saved.
9. Only one restore runs per arena at a time.
10. Every round completion produces exactly one immutable `RoundResult` and one restore.

---

### Task 1: Bootstrap the project and repository

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`
- Copy: `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`, `gradle/wrapper/gradle-wrapper.properties` from `C:\Projects\shenanigans-core-reference` (Gradle 9.9.3; Java 25 needs Gradle 9.1+)
- Create: `.gitignore`, `.gitattributes`, `LICENSE` (copy the GPL-3.0 text from the reference), `README.md`, `CONTRIBUTING.md`, `AGENTS.md`, `.github/workflows/build.yml`
- Create: `docs/superpowers/specs/2026-12-07-battlegrounds-core-foundation-design.md` (copy `C:\Projects\battlegrounds-core-design.md`)
- Create: `src/main/resources/paper-plugin.yml`
- Create: `src/main/java/com/hizeric/battlegrounds/BattlegroundsCore.java`

**Reference sources:** `C:\Projects\shenanigans-core-reference\{build.gradle.kts,settings.gradle.kts,gradle.properties,.gitignore,.gitattributes,.github/workflows/build.yml,src/main/resources/paper-plugin.yml}`.

**Interfaces:**
- Produces: a buildable empty plugin; `BattlegroundsCore` is the `JavaPlugin` entry point every later task wires into.

- [ ] **Step 1: Copy the wrapper and write the build files**

`settings.gradle.kts`:

```kotlin
rootProject.name = "battlegrounds-core"
```

`gradle.properties` (no machine-specific JDK path; the local environment already provides Java 25, CI installs it):

```properties
group=com.hizeric
org.gradle.configuration-cache=true
org.gradle.parallel=true
org.gradle.caching=true
```

`build.gradle.kts`:

```kotlin
plugins {
    java
}

group = "com.hizeric"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

val paperFloorApi = "io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT"
val paper26Api = "io.papermc.paper:paper-api:26.3.build.200-stable"
val mockBukkitFloor = "org.mockbukkit.mockbukkit:mockbukkit-v1.21:4.116.3"
val mockBukkit26 = "org.mockbukkit.mockbukkit:mockbukkit-v26.3:4.129.0"
val junit = "org.junit.jupiter:junit-jupiter:6.1.3"

dependencies {
    compileOnly(paperFloorApi)
    testImplementation(paperFloorApi)
    testImplementation(mockBukkitFloor)
    testImplementation(junit)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val paper26Test = sourceSets.create("paper26Test") {
    java.setSrcDirs(listOf("src/main/java", "src/paper26Test/java", "src/test/java"))
    resources.setSrcDirs(listOf("src/main/resources", "src/paper26Test/resources", "src/test/resources"))
}

dependencies {
    "paper26TestImplementation"(paper26Api)
    "paper26TestImplementation"(mockBukkit26)
    "paper26TestImplementation"(junit)
    "paper26TestRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks.processResources {
    val versionForDescriptor = version.toString()
    filesMatching("paper-plugin.yml") { expand("version" to versionForDescriptor) }
}

tasks.named<ProcessResources>("processPaper26TestResources") {
    val versionForDescriptor = version.toString()
    filesMatching("paper-plugin.yml") { expand("version" to versionForDescriptor) }
}

tasks.compileJava { options.encoding = "UTF-8" }
tasks.compileTestJava { options.encoding = "UTF-8" }

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}

tasks.register<Test>("paper26Test") {
    description = "Compiles the plugin and runs the tests against Paper 26.3."
    group = "verification"
    testClassesDirs = paper26Test.output.classesDirs
    classpath = paper26Test.runtimeClasspath
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}

tasks.named("check") { dependsOn("paper26Test") }
```

- [ ] **Step 2: Create the plugin descriptor and entry point**

`src/main/resources/paper-plugin.yml` (no `commands` section - Paper registers commands through the Brigadier lifecycle, added in Task 13):

```yaml
name: battlegrounds-core
version: '${version}'
main: com.hizeric.battlegrounds.BattlegroundsCore
api-version: '1.21'
authors: [hizeric]
description: A modular Minecraft battleground platform.
permissions:
  battlegrounds.use:
    description: Use battleground commands
    default: true
  battlegrounds.admin:
    description: Manage arenas and control rounds
    default: op
dependencies:
  server:
    packetevents:
      load: BEFORE
      required: true
      join-classpath: true
```

`BattlegroundsCore.java`:

```java
package com.hizeric.battlegrounds;

import org.bukkit.plugin.java.JavaPlugin;

public final class BattlegroundsCore extends JavaPlugin {

    @Override
    public void onEnable() {
        getLogger().info("battlegrounds-core enabled.");
    }

    @Override
    public void onDisable() {
        getLogger().info("battlegrounds-core disabled.");
    }
}
```

- [ ] **Step 3: Add the repository meta files matching the reference repo**

- `.gitignore`: `.gradle/`, `build/`, `out/`, `.idea/`, `*.iml`, `.DS_Store`, `Thumbs.db`, `.snapshots/`, `.planning/`, `.superpowers/`, `.scratch/`, `codereview-*.md`.
- `.gitattributes`: copy the reference (LF text, CRLF for `*.bat`, binary for `*.png`/`*.jar`).
- `LICENSE`: copy the reference GPL-3.0 text.
- `CONTRIBUTING.md`: build `.\gradlew.bat build`; both lanes are part of `build`; run `.\gradlew.bat test` or `.\gradlew.bat paper26Test` alone when iterating.
- `README.md`: name, vision ("a modular Minecraft battleground platform: rounds, arena management, map regeneration"), requirements (Java 25, Paper 1.21.11+, PacketEvents), build/test, and the explicit limitation: **arena regeneration restores block states only; container and other block-entity contents are not restored.**
- `AGENTS.md`: package, both lanes, the snapshot-is-truth rule, main-thread world access, no extra dependencies, and the block-entity limitation.
- `.github/workflows/build.yml`: same as the reference, but upload `build/libs/*.jar` as `plugin-jar` (`./gradlew build` now also runs the 26.3 lane through `check`; keep the explicit `./gradlew paper26Test` step as an independent signal).

- [ ] **Step 4: Build and verify the jar**

Run: `.\gradlew.bat build`
Expected: both lanes run, `BUILD SUCCESSFUL`, and `jar tf build/libs/battlegrounds-core-0.1.0-SNAPSHOT.jar` contains `paper-plugin.yml` and `com/hizeric/battlegrounds/BattlegroundsCore.class`.

- [ ] **Step 5: Commit**

```powershell
git add .
git commit -m "chore: bootstrap battlegrounds-core Paper plugin"
```

---

### Task 2: Core utilities and plugin settings

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/util/BlockKey.java`, `util/MapIds.java`
- Create: `src/main/java/com/hizeric/battlegrounds/config/PluginSettings.java`, `config/SettingsHolder.java`
- Test: `src/test/java/com/hizeric/battlegrounds/util/BlockKeyTest.java`, `MapIdsTest.java`, `config/PluginSettingsTest.java`

**Reference sources:** `core/util/BlockKey.java`, `battleground/arena/MapIds.java`, `battleground/arena/ArenaRuntimeConfig.java` (clamping ideas).

**Interfaces:**
- Produces: `BlockKey.pack/unpackX/unpackY/unpackZ`; `MapIds.normalize/isValid`.
- Produces: `PluginSettings(int roundDurationSeconds, int roundWarningSeconds, boolean pauseWhenEmpty, boolean protectionEnabled, int restoreMsPerTick, int restoreBlocksPerTick, int restoreChunksPerTick, Location hub)` with `defaults()`, `from(FileConfiguration, Logger)` and `withHub(Location)`; `SettingsHolder.get()/set(PluginSettings)`.

- [ ] **Step 1: Write the failing tests**

`BlockKeyTest`:

```java
@Test
void packsAndUnpacksWorldCoordinates() {
    int[][] points = {{0, 0, 0}, {-1234, -64, 5678}, {29_999_999, 319, -29_999_999}, {-1, -1, -1}};
    for (int[] p : points) {
        long key = BlockKey.pack(p[0], p[1], p[2]);
        assertArrayEquals(p, new int[]{BlockKey.unpackX(key), BlockKey.unpackY(key), BlockKey.unpackZ(key)});
    }
}
```

`MapIdsTest`:

```java
@Test
void normalizesToLowercaseAndValidates() {
    assertEquals("arena-1", MapIds.normalize(" Arena-1 "));
    assertTrue(MapIds.isValid("arena-1"));
    assertTrue(MapIds.isValid("a"));
    assertFalse(MapIds.isValid("../arena"));
    assertFalse(MapIds.isValid("Arena"));
    assertFalse(MapIds.isValid(""));
    assertNull(MapIds.normalize(null));
}
```

`PluginSettingsTest` (MockBukkit for the hub world):

```java
@Test
void clampsOutOfRangeValuesAndResolvesHub() {
    WorldMock world = server.addSimpleWorld("hub");
    YamlConfiguration config = new YamlConfiguration();
    config.set("round.duration-seconds", 5);
    config.set("round.warning-seconds", 999);
    config.set("arena.restore.ms-per-tick", 500);
    config.set("arena.restore.blocks-per-tick", 0);
    config.set("arena.restore.chunks-per-tick", -1);
    config.set("hub.world", world.getName());
    config.set("hub.x", 1.0);
    config.set("hub.y", 64.0);
    config.set("hub.z", 2.0);
    PluginSettings settings = PluginSettings.from(config, Logger.getLogger("test"));
    assertEquals(60, settings.roundDurationSeconds());
    assertEquals(300, settings.roundWarningSeconds());
    assertEquals(50, settings.restoreMsPerTick());
    assertEquals(1, settings.restoreBlocksPerTick());
    assertEquals(1, settings.restoreChunksPerTick());
    assertEquals(1.0, settings.hub().getX());
}

@Test
void defaultsUseASmallRestoreBudget() {
    PluginSettings settings = PluginSettings.from(new YamlConfiguration(), Logger.getLogger("test"));
    assertEquals(1200, settings.roundDurationSeconds());
    assertEquals(5, settings.restoreMsPerTick());
    assertNull(settings.hub());
    assertTrue(settings.pauseWhenEmpty());
    assertTrue(settings.protectionEnabled());
}

@Test
void holderPublishesTheLatestSettings() {
    SettingsHolder holder = new SettingsHolder(PluginSettings.defaults());
    PluginSettings next = PluginSettings.from(new YamlConfiguration(), Logger.getLogger("test"));
    holder.set(next);
    assertSame(next, holder.get());
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.util.*" --tests "com.hizeric.battlegrounds.config.*"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `BlockKey`: the reference layout (26-bit X, 26-bit Z, 12-bit Y biased by 2048), documented in the javadoc.
- `MapIds`: `[a-z0-9][a-z0-9._-]*`; trim + lowercase with `Locale.ROOT`; null stays null.
- `PluginSettings`: clamp duration 60..86400 (default 1200), warning 1..300 (default 15), ms 1..50 (default **5**), blocks 1..4096 (default 256), chunks 1..64 (default 4); warn once per clamped key; hub resolved from `hub.world` (missing world warns, hub null); `withHub` returns a copy.
- `SettingsHolder`: one volatile field.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.util.*" --tests "com.hizeric.battlegrounds.config.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: add block key, map id and plugin settings primitives"
```

---

### Task 3: Arena geometry and map persistence

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/BlockPosition.java`, `ArenaRegion.java`, `ArenaMap.java`, `ArenaMapRegistry.java`, `ArenaStore.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/ArenaRegionTest.java`, `ArenaStoreTest.java`

**Reference sources:** `battleground/arena/ArenaRegion.java`, `ArenaMapRegistry.java`, `ArenaStore.java`.

**Interfaces:**
- Consumes: `MapIds`.
- Produces: `record BlockPosition(int x, int y, int z)`.
- Produces: `ArenaRegion(UUID worldId, String worldName, BlockPosition min, BlockPosition max)` with `worldId()`, `worldName()`, `min()`, `max()`, `world()`, `inWorld(World)`, `containsBlock(int,int,int)`, `containsBlock(World,int,int,int)`, `containsHorizontal(Location)`, `contains(Location)`, `sizeX/Y/Z()`.
- Produces: `ArenaMap(String id, ArenaRegion region, Location spawn)` with `withRegion`, `withSpawn`.
- Produces: `ArenaMapRegistry.load(ConfigurationSection)`, `save(ConfigurationSection)`, `activeId()`, `setActive(String)`, `activeMap()`, `map(String)`, `ids()`, `put(String, ArenaRegion, Location)`, `remove(String)`.
- Produces: `ArenaStore(JavaPlugin, File)` with `load()`, `save()`, `activeMapId()`, `region()`, `region(String)`, `spawn()`, `mapIds()`, `switchTo(String)`, `setRegion(String, World, BlockPosition, BlockPosition)`, `setSpawn(String, Location)`.

- [ ] **Step 1: Write the failing tests**

`ArenaRegionTest`:

```java
@Test
void normalizesSwappedBoundsAndIsImmutable() {
    ArenaRegion region = new ArenaRegion(UUID.randomUUID(), "arena",
            new BlockPosition(10, 20, 30), new BlockPosition(-5, -6, -7));
    assertEquals(-5, region.min().x());
    assertEquals(-6, region.min().y());
    assertEquals(16, region.sizeX());
    assertEquals(12, region.sizeZ());
}

@Test
void containmentSeparatesFullBlockFromHorizontal() {
    WorldMock world = server.addSimpleWorld("arena");
    ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
            new BlockPosition(0, 60, 0), new BlockPosition(15, 70, 15));
    assertTrue(region.containsBlock(1, 61, 1));
    assertFalse(region.containsBlock(1, 59, 1));
    assertTrue(region.containsHorizontal(new Location(world, 1, 200, 1)));
    assertFalse(region.containsHorizontal(new Location(world, 16, 65, 1)));
    assertTrue(region.inWorld(world));
}
```

`ArenaStoreTest` (MockBukkit + `@TempDir`):

```java
@Test
void roundTripsMapsActiveIdAndSpawn() {
    WorldMock world = server.addSimpleWorld("arena");
    ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
    store.load();
    store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(15, 70, 15));
    store.setSpawn("default", new Location(world, 8, 65, 8, 90f, 0f));
    assertTrue(store.save());

    ArenaStore reloaded = new ArenaStore(plugin, tempDir.toFile());
    reloaded.load();
    assertEquals("default", reloaded.activeMapId());
    assertEquals(16, reloaded.region().sizeX());
    assertEquals(8.0, reloaded.spawn().getX());
    assertEquals(90f, reloaded.spawn().getYaw());
}

@Test
void activeIdFallsBackToAnExistingMap() throws IOException {
    WorldMock world = server.addSimpleWorld("arena");
    ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
    store.load();
    store.setRegion("alpha", world, new BlockPosition(0, 60, 0), new BlockPosition(1, 61, 1));
    store.save();
    Files.writeString(tempDir.resolve("arena.yml"),
            "active: ghost\nmaps:\n  alpha:\n    world: arena\n    min: {x: 0, y: 60, z: 0}\n    max: {x: 1, y: 61, z: 1}\n");
    store.load();
    assertEquals("alpha", store.activeMapId());
}

@Test
void setRegionKeepsThePreviousSnapshotFileButChangesBounds() {
    // The snapshot invalidation itself is asserted in Task 6; here only that the map bounds change.
    WorldMock world = server.addSimpleWorld("arena");
    ArenaStore store = new ArenaStore(plugin, tempDir.toFile());
    store.load();
    store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
    store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(5, 63, 5));
    assertEquals(6, store.region().sizeX());
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.ArenaRegionTest" --tests "com.hizeric.battlegrounds.arena.ArenaStoreTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `BlockPosition`: a plain immutable record.
- `ArenaRegion`: normalize via `Math.min/max` on the coordinates in the constructor; `world()` = `Bukkit.getWorld(worldId)` then name, **never creates a world**; `inWorld` compares UUID then name; containment uses coordinate arithmetic.
- `ArenaMap`: immutable, spawn cloned in and out.
- `ArenaMapRegistry`: read/write `active` + `maps.<id>.{world,world-id,min,max,spawn}`; skip unsafe ids with a warning; fall back to the first map when the active id is missing; save removes stale ids.
- `ArenaStore`: `arena.yml` via `YamlConfiguration`; worlds resolved once on load; `save()` writes a temp file and atomically moves it, returning true only on success; `switchTo` saves before reporting success; `setRegion` logs a warning when bounds change.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: add arena region, map registry and arena.yml persistence"
```

---

### Task 4: Snapshot model and binary codec

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/snapshot/ArenaSnapshot.java`, `ArenaSnapshotCodec.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/snapshot/ArenaSnapshotTest.java`, `ArenaSnapshotCodecTest.java`

**Reference sources:** `arena/snapshot/ArenaSnapshot.java`, `ArenaSnapshotCodec.java`.

**Interfaces:**
- Produces: `ArenaSnapshot(String mapId, String worldId, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, long capturedAt, List<String> palette, Map<ChunkPos,int[]> chunks)`.
- Produces: `ChunkPos`, `ChunkCells`, `AIR`, `CHUNK_SIZE`, `cellCount(...)`, `isAir(String)`, `stateAt`, `isSolidAt`, `capturedAt`, `palette`, `chunkPositions`, `chunkCellsView`, `cellsInChunk`, `contentFingerprint`.
- Produces: `ArenaSnapshotCodec.MAGIC`, `FORMAT_VERSION`, `encode`, `decode`.

- [ ] **Step 1: Write the failing tests**

`ArenaSnapshotTest`:

```java
@Test
void stateAtWalksTheChunkGridInZxyOrder() {
    int[] cells = {0, 1, 2, 3, 4, 5, 6, 7}; // y outer, z middle, x inner for a 2x2x2 region
    ArenaSnapshot snapshot = new ArenaSnapshot("default", "world", 0, 60, 0, 1, 61, 1, 123L,
            List.of("minecraft:air", "minecraft:stone", "minecraft:dirt", "minecraft:grass_block",
                    "minecraft:sand", "minecraft:water", "minecraft:lava", "minecraft:glass"),
            Map.of(new ArenaSnapshot.ChunkPos(0, 0), cells));
    assertEquals("minecraft:air", snapshot.stateAt(0, 60, 0));
    assertEquals("minecraft:dirt", snapshot.stateAt(0, 60, 1));
    assertEquals("minecraft:glass", snapshot.stateAt(1, 61, 1));
    assertNull(snapshot.stateAt(2, 61, 1));
}

@Test
void rejectsInvertedBounds() {
    assertThrows(IllegalArgumentException.class, () -> new ArenaSnapshot("m", "w",
            10, 60, 0, 0, 61, 1, 0L, List.of("minecraft:air"),
            Map.of(new ArenaSnapshot.ChunkPos(0, 0), new int[]{1})));
}

@Test
void contentFingerprintIgnoresCaptureTime() {
    ArenaSnapshot first = snapshotAt(100L);
    ArenaSnapshot second = snapshotAt(999L);
    assertEquals(first.contentFingerprint(), second.contentFingerprint());
}
```

`ArenaSnapshotCodecTest`:

```java
@Test
void roundTripsAndIsDeterministic() throws IOException {
    ArenaSnapshot snapshot = twoChunkSnapshot();
    byte[] first = ArenaSnapshotCodec.encode(snapshot);
    assertArrayEquals(first, ArenaSnapshotCodec.encode(snapshot));
    ArenaSnapshot decoded = ArenaSnapshotCodec.decode(first);
    assertEquals(snapshot.contentFingerprint(), decoded.contentFingerprint());
    assertEquals("minecraft:stone", decoded.stateAt(0, 60, 0));
}

@Test
void rejectsACorruptedChecksum() throws IOException {
    byte[] bytes = ArenaSnapshotCodec.encode(twoChunkSnapshot());
    bytes[bytes.length / 2] ^= 0x5A;
    assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(bytes));
}

@Test
void rejectsTrailingBytes() throws IOException {
    byte[] bytes = ArenaSnapshotCodec.encode(twoChunkSnapshot());
    byte[] extended = Arrays.copyOf(bytes, bytes.length + 3);
    assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(extended));
}

@Test
void rejectsDuplicateChunk() { assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(withDuplicateChunk())); }

@Test
void rejectsRunThatOverflowsItsChunk() { assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(payloadWithRunLength(999))); }

@Test
void rejectsOutOfRangePaletteIndex() { assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(payloadWithPaletteIndex(99))); }

@Test
void rejectsImplausibleHeaderCounts() {
    assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(payloadWithChunkCount(-1)));
    assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode(new byte[0]));
    assertThrows(IOException.class, () -> ArenaSnapshotCodec.decode("not a snapshot".getBytes(StandardCharsets.UTF_8)));
}
```

Payload helpers write the v1 layout by hand with a `DataOutputStream`, appending a correct CRC32C so each test isolates exactly one defect.

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotTest" --tests "com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotCodecTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `ArenaSnapshot`: the reference class minus `capturedBlocks`, `captureEngine`, block entities and the v3/v4 constructors. Keep bounds validation, defensive copies, `ChunkCells`, ZXY indexing. `contentFingerprint` hashes **palette + chunk cells only** (not `capturedAt`, map id, world or bounds); document that metadata identity is compared separately.
- `ArenaSnapshotCodec`: `MAGIC = "BGCARENA1"`, `FORMAT_VERSION = 1`:

```
body   = magic | version | mapId | worldId | min/max (6 ints) | capturedAt
         palette count + UTF state strings
         chunk count + per chunk (sorted by x,z): x, z, cellCount, runCount,
                                          (varint palette index, varint run length)*
file   = body | int crc32c(body)
```

  Decode verifies the CRC32C before parsing, rejects trailing bytes after the last field, and keeps the reference caps (palette 100_000, chunks 1_000_000, total decoded cells 16_000_000, exact per-chunk cell count, run count `0..cells`, run no overflow, palette index in range, duplicate chunk rejected, varint max 5 bytes).

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.snapshot.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: add checksummed arena snapshot model and codec"
```

---

### Task 5: Snapshot store (capture, load, atomic save)

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/snapshot/ArenaSnapshotStore.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/snapshot/ArenaSnapshotStoreTest.java`

**Reference sources:** `arena/snapshot/ArenaSnapshotStore.java`.

**Interfaces:**
- Produces: `ArenaSnapshotStore(Path arenaRoot, Logger logger)` with `snapshotPath(String)`, `exists(String)`, `load(String)`, `save(String, ArenaSnapshot)`, `capture(String, ArenaRegion)`, constants `DEFAULT_MAP_ID`, `MAX_SNAPSHOT_BYTES`, `MAX_CAPTURE_VOLUME`.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void capturesAndReloadsTheSameBlocks() throws IOException {
    world.getBlockAt(1, 64, 1).setType(Material.STONE);
    world.getBlockAt(2, 64, 2).setType(Material.AIR);
    ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
            new BlockPosition(0, 64, 0), new BlockPosition(3, 65, 3));
    ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
    ArenaSnapshot captured = store.capture("default", region);
    assertEquals("minecraft:stone", captured.stateAt(1, 64, 1));
    assertEquals("minecraft:air", captured.stateAt(2, 64, 2));
    assertEquals(captured.contentFingerprint(),
            store.load("default").contentFingerprint());
}

@Test
void refusesRegionOutsideTheBuildHeight() {
    ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
            new BlockPosition(0, world.getMaxHeight(), 0),
            new BlockPosition(1, world.getMaxHeight() + 5, 1));
    ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
    assertThrows(IOException.class, () -> store.capture("default", region));
    assertFalse(store.exists("default"));
}

@Test
void refusesOversizedVolumeBeforeScanning() {
    ArenaRegion region = new ArenaRegion(world.getUID(), world.getName(),
            new BlockPosition(0, 0, 0), new BlockPosition(20_000, 255, 20_000));
    ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
    assertThrows(IOException.class, () -> store.capture("default", region));
}

@Test
void missingSnapshotLoadsNothing() throws IOException {
    ArenaSnapshotStore store = new ArenaSnapshotStore(tempDir, Logger.getLogger("test"));
    assertNull(store.load("default"));
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotStoreTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

Recover the reference store, minus block entities and capture-engine fields:

- `snapshotPath`: normalize + validate the map id before resolving `arenaRoot/<id>/snapshot.bin`.
- `load`: missing file warns and returns null; enforce the 64 MiB cap; decode.
- `save`: temp file, `FileChannel.force(true)`, atomic move with a non-atomic fallback; refuse an oversized encoding so the last valid baseline stays untouched.
- `capture`: reject an inverted/out-of-height Y span before scanning; reject `volume > MAX_CAPTURE_VOLUME` (`16_000_000`) with saturating arithmetic before loading chunks; one `ChunkSnapshot` per chunk; intern `BlockData` into palette indices; ZXY order; log the elapsed time and a warning that capture blocks the main thread.
- Add the documented shortcut in `capture`:

```java
// shortcut: capture runs synchronously on the main thread. It is an explicit
// admin action outside a round, capped by MAX_CAPTURE_VOLUME and logged with its
// duration; replace with a budgeted capture engine if arenas grow past that.
```

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.snapshot.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: capture and persist arena snapshots atomically"
```

---

### Task 6: Snapshot validator and arena readiness

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/snapshot/ArenaSnapshotValidator.java`
- Create: `src/main/java/com/hizeric/battlegrounds/arena/ArenaReadiness.java`, `ArenaStatus.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/snapshot/ArenaSnapshotValidatorTest.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/ArenaStatusTest.java`

**Reference sources:** `arena/snapshot/ArenaSnapshotValidator.java`.

**Interfaces:**
- Produces: `WorldInfo(UUID id, String name, int minY, int maxYExclusive)`; `ValidationResult(boolean valid, String reason)`; `validate(String requestedMapId, ArenaSnapshot snapshot, ArenaRegion region, WorldInfo world, Function<String,Boolean> paletteParses)`.
- Produces: `ArenaReadiness { UNCONFIGURED, NEEDS_SNAPSHOT, READY, INVALID }`.
- Produces: `ArenaStatus(ArenaStore maps, ArenaSnapshotStore snapshots)` with `readiness()`, `refresh()`, `invalidate()`.

- [ ] **Step 1: Write the failing tests**

`ArenaSnapshotValidatorTest`:

```java
private static final WorldInfo WORLD = new WorldInfo(
        UUID.fromString("00000000-0000-0000-0000-000000000001"), "arena", -64, 320);

@Test void acceptsACompleteSnapshot() {
    assertTrue(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), WORLD).valid());
}
@Test void rejectsMapIdMismatch() {
    assertFalse(validate("other", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), WORLD).valid());
}
@Test void rejectsRecreatedWorldWithTheSameName() {
    WorldInfo recreated = new WorldInfo(UUID.randomUUID(), "arena", -64, 320);
    assertFalse(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), recreated).valid());
}
@Test void rejectsBoundsMismatchAfterRegionEdit() {
    assertFalse(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 16, 61, 15), WORLD).valid());
}
@Test void rejectsMaxYAtTheExclusiveWorldLimit() {
    WorldInfo tiny = new WorldInfo(WORLD.id(), "arena", 0, 62);
    assertFalse(validate("default", snapshot(0, 60, 0, 15, 62, 15), region(0, 60, 0, 15, 62, 15), tiny).valid());
}
@Test void rejectsIncompleteChunkCoverage() {
    ArenaSnapshot missing = new ArenaSnapshot("default", WORLD.id().toString(), 0, 60, 0, 16, 61, 1,
            1L, List.of("minecraft:air"), Map.of(new ChunkPos(0, 0), new int[2 * 1 * 2]));
    assertFalse(validate("default", missing, region(0, 60, 0, 16, 61, 1), WORLD).valid());
}
@Test void rejectsOutOfRangePaletteIndex() {
    ArenaSnapshot bad = new ArenaSnapshot("default", WORLD.id().toString(), 0, 60, 0, 0, 60, 0,
            1L, List.of("minecraft:air"), Map.of(new ChunkPos(0, 0), new int[]{7}));
    assertFalse(validate("default", bad, region(0, 60, 0, 0, 60, 0), WORLD).valid());
}
@Test void rejectsUnparseablePaletteEntry() {
    assertFalse(validate("default", snapshot(0, 60, 0, 15, 61, 15), region(0, 60, 0, 15, 61, 15), WORLD,
            state -> !state.equals("minecraft:not_a_block")).valid());
}
```

`ArenaStatusTest` (MockBukkit):

```java
@Test void readyOnlyWhenSnapshotMatchesTheRegion() throws IOException {
    store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
    snapshots.capture("default", store.region());
    assertEquals(ArenaReadiness.READY, status.refresh());
}

@Test void regionChangeMakesTheMapInvalid() throws IOException {
    store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
    snapshots.capture("default", store.region());
    status.refresh();
    store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(5, 63, 5));
    assertEquals(ArenaReadiness.INVALID, status.readiness());
}

@Test void recreatedWorldWithTheSameNameIsInvalid() throws IOException {
    // Snapshot worldId is a random UUID while the region resolves the real world.
    snapshots.save("default", snapshotWithWorldId(world, UUID.randomUUID().toString()));
    assertEquals(ArenaReadiness.INVALID, status.refresh());
}

@Test void missingSnapshotIsNotReady() {
    store.setRegion("default", world, new BlockPosition(0, 60, 0), new BlockPosition(3, 63, 3));
    assertEquals(ArenaReadiness.NEEDS_SNAPSHOT, status.refresh());
}

@Test void unconfiguredArenaIsUnconfigured() {
    assertEquals(ArenaReadiness.UNCONFIGURED, status.refresh());
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.snapshot.ArenaSnapshotValidatorTest" --tests "com.hizeric.battlegrounds.arena.ArenaStatusTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `ArenaSnapshotValidator`: the reference checks, with `WorldInfo.maxYExclusive` (`snapshot.maxY() >= maxYExclusive` is a failure) and exact UUID world identity (name only for the error message). Injected palette parser.
- `ArenaReadiness`: the four states.
- `ArenaStatus`: computes readiness for the active map: no map/region -> `UNCONFIGURED`; no snapshot file -> `NEEDS_SNAPSHOT`; world missing or validator failure -> `INVALID`; else `READY`. Cache the result under a key of `(world UUID, six bounds, snapshot contentFingerprint)` so repeated `readiness()` calls are cheap; `refresh()` recomputes and stores, `invalidate()` clears. Main thread only.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: validate snapshots and track arena readiness"
```

---

### Task 7: Restore primitives (budget, queue, verification, state reader)

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/restore/ArenaChunkWork.java`, `ArenaRestoreQueue.java`, `ArenaVerification.java`, `SectionStateReader.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/restore/ArenaChunkWorkTest.java`, `ArenaRestoreQueueTest.java`, `ArenaVerificationTest.java`

**Reference sources:** `arena/restore/ArenaRestoreQueue.java`, `ArenaChunkWork.java`, `ArenaVerification.java`, `SectionStateReader.java`; `arena/RestoreBudget.java` (concept only).

**Interfaces:**
- Produces: `Policy(int msPerTick, int blocksPerTick, int chunksPerTick)` with `from(PluginSettings)`; `WorkBudget(int ms, int blocks, int chunks, LongSupplier clock)` with `beginTick`, `canContinue`, `canWriteBlock`, `recordBlock`, `canStartChunk`, `recordChunk`, `blocksThisTick`, `chunksThisTick`; `TicketLedger<K>` with `Lease`, `acquire`, `release`, `releaseAll` (returns failed keys), `heldCount`, `holds`.
- Produces: `ArenaRestoreQueue` (package-private): per-chunk cursor/phase, `enqueue`, `next`, `hasDispatchable`, `advance`, `recordChunkDone`, `fail`, `cancel`, `phaseOf`, `allChunksComplete`, `progressPercent`.
- Produces: `ArenaVerification.positionsView`, `StateProbe`, `ChunkScan`.
- Produces: `SectionStateReader` with `StateProbe`, `stateAt`, `forProbe`, `create`.

- [ ] **Step 1: Write the failing tests**

`ArenaChunkWorkTest`:

```java
@Test void timeBudgetStopsWork() {
    long[] now = {0};
    WorkBudget budget = new WorkBudget(10, 1000, 8, () -> now[0]);
    budget.beginTick();
    assertTrue(budget.canContinue());
    now[0] = 11_000_000L;
    assertFalse(budget.canContinue());
}

@Test void blockAndChunkCapsAreIndependent() {
    WorkBudget budget = new WorkBudget(50, 2, 1, System::nanoTime);
    budget.beginTick();
    assertTrue(budget.canWriteBlock()); budget.recordBlock();
    assertTrue(budget.canWriteBlock()); budget.recordBlock();
    assertFalse(budget.canWriteBlock());
    assertTrue(budget.canStartChunk()); budget.recordChunk();
    assertFalse(budget.canStartChunk());
}

@Test void ticketLedgerReleasedOnlyAfterLastLease() {
    List<String> events = new ArrayList<>();
    TicketLedger<String> ledger = new TicketLedger<>(k -> events.add("+" + k), k -> events.add("-" + k));
    var first = ledger.acquire("chunk");
    var second = ledger.acquire("chunk");
    first.close(); first.close();
    assertEquals(List.of("+chunk"), events);
    assertTrue(ledger.holds("chunk"));
    second.close();
    assertEquals(List.of("+chunk", "-chunk"), events);
}

@Test void failedReleaseStaysTrackedForRetry() {
    TicketLedger<String> ledger = new TicketLedger<>(k -> { }, k -> {
        if (k.equals("bad")) throw new IllegalStateException("boom");
    });
    ledger.acquire("bad");
    assertEquals(List.of("bad"), ledger.releaseAll());
    assertEquals(1, ledger.heldCount());
}
```

`ArenaRestoreQueueTest`: cursor advances only for done cells, busy chunks are not dispatched, progress counts completed chunks only, failure caps at 99 (same assertions as revision 1).

`ArenaVerificationTest`: the positions view enumerates region-clipped cells in ZXY order, the chunk scan resumes after a budget stop, and mismatches are recorded (same assertions as revision 1).

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.restore.ArenaChunkWorkTest" --tests "com.hizeric.battlegrounds.arena.restore.ArenaRestoreQueueTest" --tests "com.hizeric.battlegrounds.arena.restore.ArenaVerificationTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `Policy`: three fields, `from(PluginSettings)` with `Math.max(1, ...)` guards.
- `WorkBudget`: time, block and chunk caps only; **no section budget** (there is no section-based reader, so the counter had no consumer).
- `TicketLedger`: refcounted leases; a lease is removed from the open set only after its release consumer succeeds, so a failed release stays tracked and `heldCount()` is honest; `releaseAll()` attempts every lease and returns the failed keys.
- `ArenaRestoreQueue`, `ArenaVerification`, `SectionStateReader`: as the reference.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.restore.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: add restore budget, queue, verification and state reader"
```

---

### Task 8: Restore engine (the one reconcile)

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/restore/RestoreHandle.java`, `ArenaRestoreEngine.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/restore/ArenaRestoreEngineTest.java`

**Reference sources:** `arena/restore/ArenaRestoreEngine.java`.

**Interfaces:**
- Produces: `RestoreHandle` with `beginRestore(ArenaRegion, String, ArenaSnapshot)`, `restoreStep()`, `isRestoring()`, `restoreFailed()`, `progressPercent()`, `cancel()`.
- Produces: `ArenaRestoreEngine implements RestoreHandle`; production constructor `(Plugin, Logger)`; package-private test constructor `(Deps, Logger, LongSupplier)`; nested seams `ChunkLoader`, `MainRunner`, `BlockWriter`, `PolicySource`, `Deps(ChunkLoader, MainRunner, BlockWriter, PolicySource, TicketLedger<String>, World forcedWorld)`; observability getters `writtenChunks()`, `loadFailures()`, `stateReadFailures()`, `repairPasses()`, `ticketReleaseFailures()`.

- [ ] **Step 1: Write the failing tests**

Harness: MockBukkit world, a `Map<Long,String> states`, a recording writer, a `TicketLedger` recording `+key`/`-key`, `Deps` with a completed-future loader, `Runnable::run` runner and `Policy(50, 10_000, 8)`. `runToCompletion()` loops `restoreStep()` while `isRestoring()` (max 10_000).

```java
@Test void cleanArenaReconcilesAndWritesNothing()
@Test void restoresAChangedCell()
@Test void erasesAPlayerBlockWhenTheSnapshotIsAir()
@Test void unreadableCellFailsTheRestore() {
    engine.stateReader(SectionStateReader.forProbe((chunk, x, y, z) -> null));
    engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:air"));
    runToCompletion();
    assertTrue(engine.restoreFailed());
    assertTrue(engine.progressPercent() < 100);
}

@Test void staleCallbackAfterCancelCannotWrite() {
    QueueingMainRunner runner = new QueueingMainRunner();
    CompletableFuture<Chunk> load = new CompletableFuture<>();
    EngineHarness harness = harness(runner, (w, cx, cz) -> load);
    harness.engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:stone"));
    harness.engine.restoreStep();       // dispatch, load pending
    harness.engine.cancel();           // generation++, tickets released
    load.complete(world.getChunkAt(0, 0));
    runner.drain();                    // the queued main-thread callback runs now
    assertTrue(harness.writes.isEmpty());
    assertTrue(harness.ticketEvents.stream().filter(e -> e.startsWith("-")).count() >= 1);
}

@Test void chunkLoadFailuresAreRetriedThenFailTheRestore() {
    // loader always returns CompletableFuture.failedFuture(new IllegalStateException("nope"))
    // runToCompletion(); assertTrue(engine.restoreFailed()); assertEquals(3, engine.loadFailures());
}

@Test void writeFailureFailsTheRestore() {
    // writer throws on the first write; restoreFailed() true; tickets released
}

@Test void verificationMismatchesAreRepaired() {
    // reader always reports "minecraft:dirt" while the target is stone:
    // reconcile writes, verify mismatches, repair writes, after 3 passes -> failed
    engine.stateReader(SectionStateReader.forProbe((chunk, x, y, z) -> "minecraft:dirt"));
    engine.beginRestore(region(), "default", oneCellSnapshot("minecraft:stone"));
    runToCompletion();
    assertTrue(engine.restoreFailed());
    assertEquals(3, engine.repairPasses());
}

@Test void schedulerHandoffRejectionIsRetriedThenFails() {
    // MainRunner that always throws; after enough restoreStep() calls the restore fails
}

@Test void ticketReleaseFailureIsObservable() {
    // ticket release consumer throws; after completion assertEquals(1, engine.ticketReleaseFailures())
}

@Test void beginRestoreRejectsAMismatchedRegion() {
    ArenaRegion other = new ArenaRegion(world.getUID(), world.getName(),
            new BlockPosition(0, 60, 0), new BlockPosition(5, 60, 5));
    assertFalse(engine.beginRestore(other, "default", oneCellSnapshot("minecraft:air")));
    assertTrue(engine.restoreFailed());
}
```

`QueueingMainRunner` is a test class: `run(task)` adds to a list; `drain()` runs and clears the list in order.

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.restore.ArenaRestoreEngineTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

Recover the reference engine and trim:
- Remove `ArenaRestorer` methods `prepare`/`capture`, `RestoreEffects`/animation, the legacy `RestoreBudget` parameter (`restoreStep()` takes none), sections and block entities.
- Keep: `Phase {IDLE, RESTORING, DONE}`, `MAX_IN_FLIGHT = 8`, `MAX_CHUNK_LOAD_ATTEMPTS = 3`, `MAX_REPAIR_PASSES = 3`, generation tokens, handoff rejections, loaded-chunk map, ticket leases, verify rounds, the repair queue/cursor, unreadable cells failing closed, `maybeFinish`, ticket release in `cancel`/`finish`/`fail`, and the guarded `fail()` in the tick catch.
- `releaseTicketsSafely()` collects failed keys from `releaseAll()`, increments `ticketReleaseFailures`, logs a warning, and never pretends the tickets were released.
- Production `Deps` uses `world.getChunkAtAsync`, `Bukkit.getScheduler().runTask`, a `BlockData` string cache for writes, and `Policy.from(settings)` supplied by the composition root.
- `beginRestore` validates through `ArenaSnapshotValidator` (WorldInfo from the region's world, `Bukkit.createBlockData` parser); invalid -> `queue.fail()`, return false.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.restore.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: reconcile arenas from snapshots in the restore engine"
```

---

### Task 9: Arena protection and entity sweep

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/ArenaProtection.java`, `EntitySweeper.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/ArenaProtectionTest.java`

**Reference sources:** `arena/ArenaProtection.java`, `EntitySweeper.java`.

**Interfaces:**
- Produces: `ArenaProtection(JavaPlugin plugin, Supplier<PluginSettings> settings, Supplier<ArenaRegion> activeRegion)` implementing `Listener`; `reload(ArenaSnapshot)`, `reloadPreservingPlaced(ArenaSnapshot)`, `setRestoreInProgress(boolean, ArenaRegion)`, `isRestoreInProgress()`, `restoreFrozenRegion()`, `clearPlayerPlaced()`.
- Produces: `EntitySweeper.sweep(ArenaRegion)`, `markFurniture(Entity)`, `tagFurniture(ArenaRegion)`.

- [ ] **Step 1: Write the failing tests**

Setup: MockBukkit world `arena`, player, region `0..15 / 60..70`, `SettingsHolder(PluginSettings.defaults())`, protection registered as a listener, `protection.reload(snapshotWith(...))`.

```java
@Test void cancelsBreakingCapturedStructure()
@Test void protectsNonSolidCapturedBlocksToo() {
    // snapshot has minecraft:torch at (1, 61, 1)
    BlockBreakEvent event = new BlockBreakEvent(world.getBlockAt(1, 61, 1), player);
    server.getPluginManager().callEvent(event);
    assertTrue(event.isCancelled());
}
@Test void adminBypassStillBreaksCapturedStructure() {
    player.setOp(true);
    BlockBreakEvent event = new BlockBreakEvent(world.getBlockAt(1, 61, 1), player);
    server.getPluginManager().callEvent(event);
    assertFalse(event.isCancelled());
}
@Test void playerPlacedBlockOnCapturedCoordinateStaysBreakable()
@Test void everyMutationIsCancelledWhileRestoreIsInProgress() {
    protection.setRestoreInProgress(true, region);
    BlockBreakEvent broken = new BlockBreakEvent(world.getBlockAt(5, 62, 5), player);
    server.getPluginManager().callEvent(broken);
    assertTrue(broken.isCancelled());
    BlockPlaceEvent placed = new BlockPlaceEvent(world.getBlockAt(6, 62, 5), world.getBlockAt(6, 62, 5).getState(),
            world.getBlockAt(6, 61, 5), new ItemStack(Material.STONE), player, true);
    server.getPluginManager().callEvent(placed);
    assertTrue(placed.isCancelled());
}
@Test void sweepRemovesLooseEntitiesButKeepsPlayersAndTaggedFurniture() {
    Zombie zombie = world.spawn(new Location(world, 2, 61, 2), Zombie.class);
    ArmorStand furniture = world.spawn(new Location(world, 3, 61, 3), ArmorStand.class);
    EntitySweeper.markFurniture(furniture);
    assertEquals(1, EntitySweeper.sweep(region));
    assertFalse(zombie.isValid());
    assertTrue(furniture.isValid());
    assertTrue(player.isValid());
}
@Test void tagFurnitureMarksOnlyDecorativeEntityTypes() {
    ArmorStand stand = world.spawn(new Location(world, 3, 61, 3), ArmorStand.class);
    Zombie zombie = world.spawn(new Location(world, 2, 61, 2), Zombie.class);
    EntitySweeper.tagFurniture(region);
    assertEquals(0, EntitySweeper.sweep(region)); // stand tagged, zombie removed -> hmm
}
```

For the last test, assert the stand survives and the zombie does not after `tagFurniture` + `sweep`.

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.ArenaProtectionTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `ArenaProtection`: the reference listener with injected suppliers. Protect every captured **non-air** block (`!ArenaSnapshot.isAir(snapshot.stateAt(x, y, z))`), not only solid ones. Two independent gates:
  - normal protection: `arena.protection-enabled`, `battlegrounds.admin` bypass, player-placed overrides;
  - restore freeze: unconditional while `restoreInProgress`, no bypass, region pinned at start.
  Enumerated events: `BlockBreak`, `BlockPlace`, `BlockExplode`, `EntityExplode`, `BlockPistonExtend`, `BlockPistonRetract`, `BlockFromTo`, `BlockBurn`, `BlockIgnite`, `BlockGrow`, `BlockForm`, `BlockFade`, `BlockSpread`, `LeavesDecay`, `BlockPhysics`, `EntityChangeBlock`, `PlayerBucketEmpty`, `PlayerBucketFill`, `BlockDispense`, `EntityBlockForm`, `BlockFertilize`, `SpongeAbsorb`, `PlayerMove` and `PlayerTeleport` (entry into the region while frozen).
- `EntitySweeper`: bounding-box sweep skipping players and PDC-tagged furniture. `FURNITURE_TYPES = {ArmorStand, ItemFrame, GlowItemFrame, Painting, ItemDisplay, BlockDisplay, TextDisplay, Marker, Interaction}`; `tagFurniture(region)` marks those types with `battlegrounds:arena-furniture` so a capture blesses the map's decorations. Loose mobs, drops, projectiles and vehicles are removed.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.ArenaProtectionTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: protect arenas and sweep entities around regeneration"
```

---

### Task 10: Round model, clock, result and mode seam

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/round/RoundState.java`, `RoundClock.java`, `Round.java`, `RoundResult.java`, `EndReason.java`
- Create: `src/main/java/com/hizeric/battlegrounds/mode/GameMode.java`, `EliminationDecision.java`, `RespawnMode.java`
- Test: `src/test/java/com/hizeric/battlegrounds/round/RoundClockTest.java`, `RoundTest.java`

**Reference sources:** `battleground/RoundState.java`, `RoundClock.java`, `RoundGates.java`, `RoundReadiness.java`, `admin/AdminRoundGate.java`.

**Interfaces:**
- Produces: `RoundState { IDLE, RUNNING, RESTORING, LOCKED }`; `EndReason { TIME, ADMIN, MODE }`.
- Produces: `RoundClock` with `Phase {RUNNING, WARNING, ENDED}`, `reset(int durationSeconds)`, `tick(int deployed, boolean pauseWhenEmpty, int warningSeconds)`, `setRemaining(int seconds, int warningSeconds)`, `secondsRemaining()`, `phase()`, `isCounting()`, `roundSeconds()`.
- Produces: `RoundResult(int roundNumber, EndReason reason, Set<UUID> participants, long endedAtEpochMillis)`.
- Produces: `Round(RoundClock clock)` with `state()`, `number()`, `participants()`, `clock()`, `canJoin()`, `start(int durationSeconds)`, `join(UUID, int durationSeconds)`, `leave(UUID)`, `end(EndReason)` returning `RoundResult` or null, `recover()`, `retryRestore()`, `restoreSucceeded()`, `restoreFailed()`, `tick(boolean pauseWhenEmpty, int warningSeconds)`, `isParticipant(UUID)`.
- Produces: `GameMode` with `id()`, `onRoundStart(Round)`, `onJoin(Round, Player)`, `onQuit(Round, Player)`, `onElimination(Round, Player)`, `isRoundComplete(Round)`, `onRoundEnd(RoundResult)`; `EliminationDecision { RESPAWN, ELIMINATE }`; `RespawnMode`.

- [ ] **Step 1: Write the failing tests**

`RoundClockTest`:

```java
@Test void countsDownOnlyWhenNotPaused() {
    RoundClock clock = new RoundClock();
    clock.reset(10);
    clock.tick(0, true, 3);
    assertEquals(10, clock.secondsRemaining());
    assertFalse(clock.isCounting());
    clock.tick(1, true, 3);
    assertEquals(9, clock.secondsRemaining());
    assertTrue(clock.isCounting());
}

@Test void entersWarningAndEnds() {
    RoundClock clock = new RoundClock();
    clock.reset(5);
    for (int i = 0; i < 3; i++) clock.tick(1, true, 2);
    assertEquals(RoundClock.Phase.WARNING, clock.phase());
    clock.tick(1, true, 2);
    clock.tick(1, true, 2);
    assertEquals(RoundClock.Phase.ENDED, clock.phase());
}

@Test void warningIsClampedBelowTheDuration() {
    RoundClock clock = new RoundClock();
    clock.reset(60);
    clock.tick(1, true, 300);
    assertEquals(RoundClock.Phase.RUNNING, clock.phase()); // one tick elapsed, 59 > 59? clamped to 59 -> WARNING at 59
}

@Test void setRemainingClampsToCapturedDuration() {
    RoundClock clock = new RoundClock();
    clock.reset(30);
    clock.setRemaining(999, 5);
    assertEquals(30, clock.secondsRemaining());
    clock.setRemaining(-4, 5);
    assertEquals(0, clock.secondsRemaining());
    assertEquals(RoundClock.Phase.ENDED, clock.phase());
}
```

Correct the first warning assertion during implementation: with `warning = min(300, max(1, 60 - 1)) = 59`, after one tick `remaining = 59`, so the phase is `WARNING`. The test must assert `WARNING` (the point is that it cannot start in `WARNING` at second 60 and cannot exceed the round).

`RoundTest`:

```java
@Test void joinFromIdleStartsRoundAndIncrementsNumber() {
    Round round = new Round(new RoundClock());
    UUID player = UUID.randomUUID();
    assertTrue(round.join(player, 120));
    assertEquals(RoundState.RUNNING, round.state());
    assertEquals(1, round.number());
    assertTrue(round.isParticipant(player));
    assertTrue(round.leave(player));
    assertFalse(round.isParticipant(player));
}

@Test void joinRefusedWhileRestoringOrLocked() {
    Round round = new Round(new RoundClock());
    assertTrue(round.recover());
    assertFalse(round.join(UUID.randomUUID(), 120));
    assertTrue(round.restoreFailed());
    assertFalse(round.canJoin());
}

@Test void endReturnsOneImmutableResultAndClearsTheRoster() {
    Round round = new Round(new RoundClock());
    UUID player = UUID.randomUUID();
    round.join(player, 120);
    RoundResult result = round.end(EndReason.ADMIN);
    assertNotNull(result);
    assertEquals(Set.of(player), result.participants());
    assertEquals(1, result.roundNumber());
    assertTrue(round.participants().isEmpty());
    assertNull(round.end(EndReason.TIME));
}

@Test void restoreCompletionOpensExactlyOnce() {
    Round round = new Round(new RoundClock());
    round.recover();
    assertTrue(round.restoreSucceeded());
    assertFalse(round.restoreSucceeded());
    assertEquals(RoundState.IDLE, round.state());
}

@Test void restoreFailureLocksAndRetryReturnsToRestoring() {
    Round round = new Round(new RoundClock());
    round.recover();
    assertTrue(round.restoreFailed());
    assertEquals(RoundState.LOCKED, round.state());
    assertTrue(round.retryRestore());
    assertEquals(RoundState.RESTORING, round.state());
}

@Test void tickOnlyAdvancesWhileRunning() {
    Round round = new Round(new RoundClock());
    round.recover();
    round.tick(true, 5);
    assertEquals(120, round.clock().secondsRemaining());
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.round.*"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `RoundClock`: reference arithmetic with parameters. Clamp the effective warning to `Math.min(warningSeconds, Math.max(1, roundSeconds - 1))`. Document the shortcut: it counts scheduled one-second ticks, so lag shifts the round end later; acceptable for a round timer.
- `Round`: the transition table. Every invalid transition returns false/null and changes nothing. `start` resets the clock and increments the number. `join` starts from `IDLE` or adds in `RUNNING`. `end` copies the roster into `RoundResult` before clearing. `restoreSucceeded` also clears participants.
- `RoundResult`: defensive `Set.copyOf`, plus `endedAtEpochMillis`.
- `GameMode`/`EliminationDecision`/`RespawnMode`: exactly as designed; `RespawnMode.id()` returns `"respawn"`.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.round.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: add round state, clock, result and game mode seam"
```

---

### Task 11: Arena evacuation and restore progress display

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/arena/ArenaEvacuation.java`
- Create: `src/main/java/com/hizeric/battlegrounds/round/RestoreProgress.java`
- Test: `src/test/java/com/hizeric/battlegrounds/arena/ArenaEvacuationTest.java`

**Reference sources:** the evacuation helpers in `battleground/RoundController.java`; the boss bar in `arena/restore/RestoreAnimator.java`.

**Interfaces:**
- Produces: `ArenaEvacuation.evacuate(ArenaRegion region, Location hub, Logger logger)` -> true only when no online player remains horizontally inside; `safeDestination(ArenaRegion region, Location hub, World world)`.
- Produces: `RestoreProgress(JavaPlugin plugin)` with `start()`, `add(Player)`, `update(int percent)`, `finish()`.

- [ ] **Step 1: Write the failing tests**

```java
@Test void evacuatesAPlayerInsideTheRegionToAHubInAnotherWorld() {
    ArenaRegion region = region(world, 0, 0, 0, 10, 10, 10);
    WorldMock hubWorld = server.addSimpleWorld("hub");
    player.teleport(new Location(world, 5, 65, 5));
    assertTrue(ArenaEvacuation.evacuate(region, new Location(hubWorld, 0, 64, 0), Logger.getLogger("test")));
    assertEquals("hub", player.getWorld().getName());
}

@Test void refusesAHubInsideTheRegion() {
    ArenaRegion region = region(world, 0, 0, 0, 10, 10, 10);
    assertFalse(ArenaEvacuation.evacuate(region, new Location(world, 5, 65, 5), Logger.getLogger("test")));
}

@Test void safeDestinationFallsBackOutsideTheFootprint() {
    ArenaRegion region = region(world, 0, 0, 0, 10, 10, 10);
    Location destination = ArenaEvacuation.safeDestination(region, new Location(world, 5, 65, 5), world);
    assertNotNull(destination);
    assertFalse(region.containsHorizontal(destination));
}

@Test void safeDestinationFallsBackIntoTheArenaWorldWhenTheHubIsElsewhere() {
    ArenaRegion region = region(world, 0, 0, 0, 10, 10, 10);
    WorldMock hubWorld = server.addSimpleWorld("hub");
    Location destination = ArenaEvacuation.safeDestination(region, new Location(hubWorld, 0, 64, 0), world);
    assertNotNull(destination);
    assertEquals("arena", destination.getWorld().getName());
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.ArenaEvacuationTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `ArenaEvacuation`: the configured hub is used first when it is non-null, its world is loaded, it is inside the world border and build height, and (when it is in the arena world) horizontally outside the region. Otherwise try four corners 32 blocks outside the bounds at `maxY + 5`, clamped to the world; those fallbacks are always in the arena world. `evacuate` teleports every online player horizontally inside the region, verifies the result, and returns false if any player could not be moved.
- `RestoreProgress`: one boss bar (`Restoring arena <n>%`, blue, segmented 20), `add(Player)` for mid-restore joins, `finish()` removes it. No unit test: a handful of Bukkit calls covered by the live smoke test.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.arena.ArenaEvacuationTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: evacuate arena footprint and show restore progress"
```

---

### Task 12: Round service and player listener

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/round/RoundService.java`, `RoundListener.java`
- Test: `src/test/java/com/hizeric/battlegrounds/round/RoundServiceTest.java`
- Test support: `src/test/java/com/hizeric/battlegrounds/round/RoundTestHarness.java`, `FakeRestoreHandle.java`

**Reference sources:** lifecycle and evacuation concepts from `battleground/RoundController.java`; **not** the staging/deploy/inventory/shop systems.

**Interfaces:**
- Produces: `RoundService(JavaPlugin plugin, SettingsHolder settings, ArenaStore arenaStore, ArenaSnapshotStore snapshotStore, ArenaStatus arenaStatus, RestoreHandle restore, ArenaProtection protection, GameMode mode, RestoreProgress progress)` with `enable()`, `disable()`, `round()`, `join(Player)`, `leave(Player)`, `onQuit(Player)`, `onDeath(Player)`, `respawnLocation(Player)`, `endRound(EndReason)`, `retryRestore()`, `reload()`, package-private `tickClock()`, `tickRestore()`.
- Produces: `RoundListener(RoundService)`.
- Test support: `FakeRestoreHandle` with `beginCount()`, `finish(boolean failed)`; `RoundTestHarness` builds a MockBukkit world/store/snapshot/service.

- [ ] **Step 1: Write the failing tests**

```java
@Test void joinIsRefusedWhenSnapshotDoesNotMatchTheRegion() {
    harness.store().setRegion("default", harness.world(),
            new BlockPosition(0, 60, 0), new BlockPosition(16, 70, 16));
    assertFalse(harness.service().join(harness.player()));
    assertEquals(RoundState.IDLE, harness.service().round().state());
}

@Test void joinStartsRoundAndTeleportsToDeploySpawn() {
    assertTrue(harness.service().join(harness.player()));
    assertEquals(RoundState.RUNNING, harness.service().round().state());
    assertEquals(8.0, harness.player().getLocation().getX());
    assertEquals("arena", harness.player().getWorld().getName());
}

@Test void joinRollsBackWhenTeleportIsCancelled() {
    harness.server().getPluginManager().registerEvents(new Listener() {
        @EventHandler public void onTeleport(PlayerTeleportEvent event) { event.setCancelled(true); }
    }, harness.plugin());
    assertFalse(harness.service().join(harness.player()));
    assertFalse(harness.service().round().isParticipant(harness.player().getUniqueId()));
    assertEquals(RoundState.IDLE, harness.service().round().state());
}

@Test void joinRefusedWhenPlayerIsDead() {
    harness.player().setHealth(0);
    assertFalse(harness.service().join(harness.player()));
}

@Test void endRoundEvacuatesANonParticipantInsideTheArena() {
    PlayerMock bystander = harness.server().addPlayer();
    bystander.teleport(new Location(harness.world(), 3, 65, 3));
    harness.service().join(harness.player());
    harness.service().endRound(EndReason.ADMIN);
    assertEquals("hub", bystander.getWorld().getName());
    assertEquals(1, harness.restore().beginCount());
}

@Test void duplicateEndTriggersASingleRestore() {
    harness.service().join(harness.player());
    harness.service().endRound(EndReason.ADMIN);
    harness.service().endRound(EndReason.TIME);
    assertEquals(1, harness.restore().beginCount());
}

@Test void failedRestoreLocksAndRetryRunsAgain() {
    harness.service().join(harness.player());
    harness.service().endRound(EndReason.ADMIN);
    harness.restore().finish(true);
    harness.service().tickRestore();
    assertEquals(RoundState.LOCKED, harness.service().round().state());
    assertTrue(harness.service().retryRestore());
    assertEquals(2, harness.restore().beginCount());
}

@Test void startupWithNoMapStaysIdle() {
    RoundService empty = harness.emptyArenaService();
    empty.enable();
    assertEquals(RoundState.IDLE, empty.round().state());
    assertFalse(empty.join(harness.player()));
}

@Test void startupWithConfiguredMapButMissingSnapshotLocks() {
    RoundService broken = harness.serviceWithEmptySnapshotStore();
    broken.enable();
    assertEquals(RoundState.LOCKED, broken.round().state());
}

@Test void successfulRestoreReturnsToIdleAndSweepsEntities() {
    Zombie zombie = harness.world().spawn(new Location(harness.world(), 3, 65, 3), Zombie.class);
    harness.service().join(harness.player());
    harness.service().endRound(EndReason.ADMIN);
    harness.restore().finish(false);
    harness.service().tickRestore();
    assertEquals(RoundState.IDLE, harness.service().round().state());
    assertFalse(zombie.isValid());
}

@Test void leavingTheLastParticipantPausesButDoesNotEndTheRound() {
    harness.service().join(harness.player());
    harness.service().leave(harness.player());
    harness.service().tickClock();
    assertEquals(RoundState.RUNNING, harness.service().round().state());
    assertFalse(harness.service().round().clock().isCounting());
}

@Test void quittingTheLastParticipantDoesNotEndTheRound() {
    harness.service().join(harness.player());
    harness.service().onQuit(harness.player());
    harness.service().tickClock();
    assertEquals(RoundState.RUNNING, harness.service().round().state());
}

@Test void reloadReReadsConfig() {
    harness.plugin().getConfig().set("round.duration-seconds", 300);
    harness.service().reload();
    assertEquals(300, harness.settings().get().roundDurationSeconds());
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.round.RoundServiceTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

`RoundService` holds the `Round`, collaborators, `Map<UUID, Location> respawnTargets` and `warned` flag.

- **One restore workflow** used by round end, startup recovery and retry:

```java
private void beginRestoreWorkflow() {
    ArenaRegion region = arenaStore.region();
    String mapId = arenaStore.activeMapId();
    protection.setRestoreInProgress(true, region);          // always first
    if (region == null || !ArenaEvacuation.evacuate(region, hub(), plugin.getLogger())) {
        completeRestore(true);                                // cannot confirm empty
        return;
    }
    ArenaSnapshot snapshot = loadSnapshot(mapId);
    if (snapshot == null || !restore.beginRestore(region, mapId, snapshot)) {
        completeRestore(true);
        return;
    }
    progress.start();
    startRestoreTask();
}
```

- `endRound(reason)`: `RoundResult result = round.end(reason); if (result == null) return; mode.onRoundEnd(result); beginRestoreWorkflow();`
- `tickRestore()`: if the handle is no longer running, complete with its failure flag (stranded-state guard); otherwise `restore.restoreStep()`, update progress, and when it returns true `completeRestore(restore.restoreFailed())`.
- `completeRestore(boolean failed)`: `if (failed) { if (!round.restoreFailed()) return; keep freeze; } else { if (!round.restoreSucceeded()) return; EntitySweeper.sweep(region); protection.setRestoreInProgress(false, null); arenaStatus.refresh(); }` then `progress.finish()`, cancel the restore task, announce.
- `enable()`: `recoverOnEnable()` then the 1-second clock task. `recoverOnEnable()`: no map -> stay IDLE and log; otherwise `round.recover()` then `beginRestoreWorkflow()`.
- `retryRestore()`: only `LOCKED` and no restore running -> `round.retryRestore()` then `beginRestoreWorkflow()`.
- `tickClock()`: only in `RUNNING`; `Phase phase = round.tick(pauseWhenEmpty, warningSeconds)`; announce warning once; if `ENDED` -> `endRound(TIME)`; else if `mode.isRoundComplete(round)` -> `endRound(MODE)`.
- `onDeath(Player)`: only participants. `ELIMINATE` -> leave the roster, `mode.onQuit`, respawn target = hub; `RESPAWN` -> respawn target = deploy spawn. **Never call `endRound` here**; the clock task notices completion on its next tick.
- `join(Player)`: if participant return true; gate on `round.canJoin()`, `arenaStatus.readiness() == READY`, not dead, map spawn present; teleport first and return false on failure; then `round.join(uuid, duration)` (roll back to hub if it fails); `mode.onRoundStart` if the round just started; `mode.onJoin`.
- `leave(Player)`: `round.leave`, `mode.onQuit`, teleport to hub.
- `onQuit(Player)`: `round.leave`, `mode.onQuit`, clear the respawn target. No auto-end (documented `pause-when-empty` behavior).
- `respawnLocation(Player)`: consume and return the stored target, or null.
- `reload()`: `plugin.reloadConfig()`, parse, `settings.set(...)`, `arenaStore.load()`, `arenaStatus.refresh()`, `protection.reload(loadSnapshot(activeMapId))`. Command layer refuses while running/restoring.
- `disable()`: cancel tasks, `restore.cancel()`, `progress.finish()`, `protection.setRestoreInProgress(false, null)`.

`RoundListener`: quit -> `onQuit`; death -> `onDeath`; respawn -> `setRespawnLocation` when a target exists; join -> `progress.add(player)` while restoring.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.round.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: orchestrate round lifecycle and arena recovery"
```

---

### Task 13: `/bg` command surface (Paper Brigadier lifecycle)

**Files:**
- Create: `src/main/java/com/hizeric/battlegrounds/command/BgCommand.java`
- Modify: `src/main/java/com/hizeric/battlegrounds/BattlegroundsCore.java` (registration is wired in Task 14)
- Test: `src/test/java/com/hizeric/battlegrounds/command/BgCommandTest.java`

**Reference sources:** command concepts from `battleground/command/BattlegroundCommand.java`; registration follows Paper's documented `LifecycleEvents.COMMANDS` approach.

**Interfaces:**
- Produces: `BgCommand implements io.papermc.paper.command.brigadier.BasicCommand` (constructor: `JavaPlugin plugin, RoundService rounds, ArenaStore arenaStore, ArenaSnapshotStore snapshotStore, SettingsHolder settings, ArenaProtection protection, ArenaStatus arenaStatus`), with `execute(CommandSender, String, String[])`, `suggest(CommandSourceStack, String[])`, `canUse(CommandSender)`.
- Produces: registration helper `BgCommand.register(LifecycleEventManager<Plugin>, ...)` called from `BattlegroundsCore`:

```java
plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
        event.registrar().register("bg", "Battlegrounds command",
                List.of("battleground"), command));
```

- [ ] **Step 1: Write the failing tests**

Harness: the Task 12 `RoundTestHarness` plus a `BgCommand`, invoked through the Paper command registrar in MockBukkit if available; otherwise call `command.execute(sender, "bg", new String[]{"join"})` directly (BasicCommand is a plain interface). Use the direct call for determinism.

```java
@Test void joinRequiresUsePermission() {
    player.addAttachment(plugin, "battlegrounds.use", false);
    command.execute(player, "bg", new String[]{"join"});
    assertFalse(rounds.round().isParticipant(player.getUniqueId()));
}

@Test void adminSubcommandRequiresAdminPermission() {
    command.execute(player, "bg", new String[]{"round", "start"});
    assertEquals(RoundState.IDLE, rounds.round().state());
}

@Test void pos1AndPos2ThenSetregionPersistsBounds() {
    player.setOp(true);
    player.teleport(new Location(world, 0, 60, 0));
    command.execute(player, "bg", new String[]{"pos1"});
    player.teleport(new Location(world, 3, 62, 4));
    command.execute(player, "bg", new String[]{"pos2"});
    command.execute(player, "bg", new String[]{"setregion"});
    assertEquals(4, store.region().sizeX());
    assertEquals(5, store.region().sizeZ());
}

@Test void mapSwitchIsRefusedWhileRunning() {
    player.setOp(true);
    command.execute(player, "bg", new String[]{"map", "other"});
    assertEquals("default", store.activeMapId());
}

@Test void captureIsAllowedWhileLockedForRecovery() {
    player.setOp(true);
    rounds.round().recover();
    rounds.round().restoreFailed();
    command.execute(player, "bg", new String[]{"map", "capture"});
    assertTrue(snapshotStore.exists("default"));
}

@Test void captureIsRefusedWhileRunning() {
    player.setOp(true);
    rounds.round().join(player.getUniqueId(), 120);
    command.execute(player, "bg", new String[]{"map", "capture"});
    assertFalse(snapshotStore.exists("default"));
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.command.BgCommandTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

- `BgCommand` dispatches on `args[0]`: `help`, `join`, `leave`, `round`, `restore`, `map`, `pos1`, `pos2`, `setregion`, `setspawn`, `sethub`, `reload`.
- Permission checks per action (`battlegrounds.use` for join/leave/help, `battlegrounds.admin` for the rest); console denied for player-only actions with a message.
- `map capture`: allowed when the round is `IDLE` **or `LOCKED`**, no restore is running and no player is horizontally inside the region. Before capturing, `EntitySweeper.tagFurniture(region)` and `EntitySweeper.sweep(region)`; after a successful capture, `arenaStatus.refresh()` and tell the sender that `/bg restore` is required if the round is `LOCKED`.
- `setregion`, `setspawn`, `reload`, `map <id>`: refused while `RUNNING` or `RESTORING`; `map <id>` also refused while `LOCKED`. `sethub` always allowed.
- `pos1`/`pos2` are stored per sender UUID as `BlockPosition`.
- No `commands` section anywhere; registration is through the lifecycle in Task 14.

- [ ] **Step 4: Run and confirm pass**

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.command.BgCommandTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add src
git commit -m "feat: add /bg command surface on the Paper command lifecycle"
```

---

### Task 14: Plugin wiring, resources and final verification

**Files:**
- Modify: `src/main/java/com/hizeric/battlegrounds/BattlegroundsCore.java`
- Create: `src/main/resources/config.yml`
- Modify: `README.md`, `AGENTS.md`
- Modify: `.planning/.../progress.md`

**Reference sources:** wiring concepts only from `ShenanigansCore.java`; none of its origins/domains/menus/economy code.

**Interfaces:**
- Consumes: every service above.
- Produces: the running plugin.

- [ ] **Step 1: Write the failing test**

```java
@Test
void shippedConfigIsValid() throws Exception {
    try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
        assertNotNull(in);
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                new InputStreamReader(in, StandardCharsets.UTF_8));
        PluginSettings settings = PluginSettings.from(config, Logger.getLogger("test"));
        assertEquals(1200, settings.roundDurationSeconds());
        assertEquals(5, settings.restoreMsPerTick());
    }
}
```

Run: `.\gradlew.bat test --tests "com.hizeric.battlegrounds.config.ShippedConfigTest"`
Expected: fail (`config.yml` does not exist yet).

- [ ] **Step 2: Implement the composition root and `config.yml`**

`config.yml`:

```yaml
round:
  duration-seconds: 1200
  warning-seconds: 15
  pause-when-empty: true
arena:
  protection-enabled: true
  restore:
    ms-per-tick: 5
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

`BattlegroundsCore.onEnable` (exact wiring):

```java
saveDefaultConfig();
SettingsHolder settings = new SettingsHolder(PluginSettings.from(getConfig(), getLogger()));
ArenaStore arenaStore = new ArenaStore(this, new File(getDataFolder(), "battleground"));
arenaStore.load();
ArenaSnapshotStore snapshots = new ArenaSnapshotStore(
        new File(getDataFolder(), "battleground/arena").toPath(), getLogger());
ArenaStatus arenaStatus = new ArenaStatus(arenaStore, snapshots);
arenaStatus.refresh();
ArenaRestoreEngine engine = new ArenaRestoreEngine(this, getLogger());
ArenaProtection protection = new ArenaProtection(this, settings::get, arenaStore::region);
getServer().getPluginManager().registerEvents(protection, this);
RestoreProgress progress = new RestoreProgress(this);
RoundService rounds = new RoundService(this, settings, arenaStore, snapshots, arenaStatus,
        engine, protection, new RespawnMode(), progress);
getServer().getPluginManager().registerEvents(new RoundListener(rounds), this);
BgCommand command = new BgCommand(this, rounds, arenaStore, snapshots, settings, protection, arenaStatus);
getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
        event.registrar().register("bg", "Battlegrounds command", List.of("battleground"), command));
rounds.enable();
```

Keep the fields and add `onDisable` (`if (rounds != null) rounds.disable();`). Resolve the arena world at enable if a map is configured.

- [ ] **Step 3: Update README and AGENTS**

README: vision, requirements (Java 25, Paper 1.21.11+, PacketEvents), build/test, commands table, arena setup flow (`pos1`/`pos2`/`setregion`/`setspawn`/`sethub`/`map capture`), configuration, and the block-entity limitation. AGENTS: package, both lanes, snapshot-is-truth, main-thread world access, no extra dependencies, and the command-registration rule (no `commands` section in `paper-plugin.yml`).

- [ ] **Step 4: Full automated verification**

```powershell
.\gradlew.bat clean build
```

Expected: `BUILD SUCCESSFUL` for the 1.21.11 lane and the `paper26Test` lane (`check` depends on it); the jar contains `paper-plugin.yml`, `config.yml` and `BattlegroundsCore.class`.

- [ ] **Step 5: Live smoke test, staged (when the test server is available)**

On `C:\Tools\global-test-server-26.3`, deploy the jar and restart. Run the stages in order and stop at the first failure:
1. Setup: `pos1`/`pos2`/`setregion`/`setspawn`/`sethub`, then `map capture`.
2. Readiness: `join` works; change the region and confirm `join` is refused until a new capture.
3. Restore: join, end the round, watch progress, confirm deploy reopens only after verification.
4. Protection: confirm captured blocks (including torches) cannot be broken, while a player-placed block can.
5. Recovery: delete the snapshot, restart -> `LOCKED`; `map capture` while locked -> `/bg restore` -> `IDLE`.
6. Round: duplicate end requests produce one restore; a forced engine failure keeps `LOCKED`.

If the server is unavailable, mark this step blocked with the reason in `progress.md` - never claim it passed.

- [ ] **Step 6: Commit and update planning files**

```powershell
git add .
git commit -m "feat: wire the battlegrounds-core foundation"
```

Update `.planning/2026-12-07-2026-12-07-battlegrounds-core-foundation/progress.md` with every phase result.

---

## Self-Review

**Spec coverage:** round lifecycle (Tasks 10-12), arena regeneration (Tasks 4-8), readiness/recovery (Tasks 6, 13), protection/sweep (Task 9), evacuation/progress (Task 11), commands/config (Tasks 2, 13, 14), both Paper lanes (Tasks 1, 14), PacketEvents declaration (Task 1), no WorldEdit (Task 13), one mode seam (Task 10), fail-closed (Tasks 8, 12), no block entities (Tasks 4, 5, 14 docs), GPL and repo design (Task 1).

**Review Focus pinned:** non-roster evacuation (Task 12), cancelled/failed restore and ticket release (Task 8), restart/missing snapshot (Task 12), region/world changed after capture (Tasks 6, 12), duplicate round end (Task 12).

**Type consistency:** `RestoreHandle` method names match `ArenaRestoreEngine`; `Policy.from(PluginSettings)` is used by the production `PolicySource`; `SettingsHolder` is the one mutable settings path; `Round` never references `GameMode` (the service owns it); `Round.end` returns `RoundResult` and `GameMode.onRoundEnd` consumes it; `WorldInfo.maxYExclusive` is used consistently by the validator and its callers.
