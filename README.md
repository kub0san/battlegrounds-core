# battlegrounds-core

A modular Minecraft battleground platform: rounds, arena management and map regeneration.

**battlegrounds-core** is a Paper plugin built around one idea: a battleground is a set of
arenas, played in rounds, where the map is put back exactly the way it started after every
round. It is a fresh project, designed to grow into multiple game modes and custom content
without turning into a pile of unrelated systems.

## Current foundation

- Round lifecycle: join, deploy, countdown, warning, round end, restore, reopen.
- Snapshot-based arena regeneration: capture an arena once, then reconcile it back to the
  snapshot at every round end (and at startup) with a verified, budgeted restore.
- Fail closed: if the arena cannot be verified, deployment stays locked until an admin
  retries.
- One thin game-mode seam, with one mode implemented (respawn).

## Requirements

- Java 25
- Paper 1.21.11+ (the `paper26Test` lane compiles and tests against Paper 26.3)
- PacketEvents (required plugin dependency)
- Paper/Leaf only; not Folia

## Building and testing

```powershell
.\gradlew.bat build        # both test lanes plus the plugin jar
.\gradlew.bat test         # Paper 1.21.11 lane only
.\gradlew.bat paper26Test  # Paper 26.3 lane only
```

The plugin jar is written to `build/libs/`.

## Arena setup

1. `/bg pos1` and `/bg pos2` at two opposite corners of the arena.
2. `/bg setregion` to save the selection to the active map.
3. `/bg setspawn` for the deploy point and `/bg sethub` for the return point.
4. `/bg map capture` to save the arena snapshot.

Then `/bg join` to enter a round. Admin commands: `/bg round start|end|settime`,
`/bg restore`, `/bg map [id]`, `/bg reload`.

## Known limitation

Arena regeneration restores **block states only**. Container contents and other
block-entity data (chest inventories, sign text, spawner data) are not captured or
restored.

## License

Licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
