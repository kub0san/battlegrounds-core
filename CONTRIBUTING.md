# Contributing

Thanks for your interest in battlegrounds-core!

## Building & testing

- Local JDK 25 under `C:\Tools\Java` (Zulu 25 on this machine); CI installs Temurin 25. The Gradle tool chain in `build.gradle.kts` targets Java 25.
- Build: `.\gradlew.bat build` (Windows) or `./gradlew build`.
- `build` runs both test lanes: `test` (Paper 1.21.11) and `paper26Test` (Paper 26.3).
- Iterate with one lane: `.\gradlew.bat test` or `.\gradlew.bat paper26Test`.

## Dependencies

Dependabot proposes updates weekly (every Monday) for the `gradle` and `github-actions` ecosystems (`.github/dependabot.yml`): minor and patch updates are grouped, at most 5 open pull requests per ecosystem, committed as `chore(deps): ...`. Run both test lanes after any bump.

Snapshot-coordinate limitation: the compile floor depends on the Paper SNAPSHOT coordinate `io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT` (see `build.gradle.kts`), so a clean build needs network access to the Paper Maven repository and the resolved API can drift until a stable coordinate replaces it. The plugin's own version is also a `-SNAPSHOT` (`0.1.0-SNAPSHOT` in `build.gradle.kts`), which the release workflow's gate rejects.

## CI scope

- CI runs `./gradlew build` exactly once (plus Gradle wrapper validation), which covers both test lanes and the shaded jar. There is no `runServer*` task in `build.gradle.kts` today, and `runServer*` tasks are not run by CI in any case — they would be local-only development aids.
- CodeQL uses a manual build: `./gradlew compileJava compileTestJava compilePaper26TestJava` (see `.github/workflows/codeql.yml`).
