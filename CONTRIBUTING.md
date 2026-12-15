# Contributing – battlegrounds-core
Thanks for wanting to help out!

## Building & testing
- Local JDK 25 under `C:\\Tools\\Java` (Zulu 25 on this machine); CI installs Temurin 25. Gradle targets Java 25.
- Build: `.\\gradlew.bat build` (Windows) or `./gradlew build`.
- The `build` task runs both test lanes: `test` (Paper 1.21.11) and `paper26Test` (Paper 26.3).
- Want to iterate on just one lane? Run `.\\gradlew.bat test` or `.\\gradlew.bat paper26Test`.

## Dependencies
- Dependabot proposes updates weekly (every Monday) for the `gradle` and `github-actions` ecosystems (`.github/dependabot.yml`). Minor and patch updates are grouped, at most 5 open pull requests per ecosystem, committed as `chore(deps): ...`. Run both test lanes after any bump.

## CI scope
- CI runs `./gradlew build` exactly once (plus Gradle wrapper validation). This covers both test lanes and the shaded jar. There's no `runServer*` task in `build.gradle.kts` today, and those tasks aren't run by CI anyway — they'd be local-only development aids.
- CodeQL uses a manual build: `./gradlew compileJava compileTestJava compilePaper26TestJava` (see `.github/workflows/codeql.yml`).