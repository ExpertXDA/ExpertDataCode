# Development and release packaging

[Quick start](../README.md) · [Разработка на русском](development.ru.md)

Builds require JDK 21 and Git. JavaScript tests use Node.js 24. The release packager requires Python 3.10 or later. The Gradle Wrapper pins Gradle 9.2.1 and verifies its download with SHA-256.

## Builds and tests

Use `./gradlew` on Linux and `gradlew.bat` on Windows.

```sh
./gradlew build
node --test ide/collaboration.test.cjs
python -m unittest discover -s tools
```

The Gradle build produces client and server JARs in `build/libs`. It also runs `workspaceSmoke`, which covers access checks, merging edits, reconnecting, binary conflicts, ZIP path boundaries, and rollback. The extension VSIX is built in `build/ide` and packaged inside the client JAR.

### Minecraft integration tests

```powershell
.\gradlew.bat smokeClient -PtwoPlayers -PprofileImport
.\gradlew.bat smokeClient -PtitleFirst -Ptour -PsmokeDirectory=run-smoke-tour
.\gradlew.bat smokeClient -PcoldRuntime
```

These tests start a separate Fabric client. Minecraft writes screenshots to the test instance's `screenshots` directory.

- `-PtwoPlayers` connects a second client to check access requests, grants, and live editing.
- `-PprofileImport` imports a test profile and runs a locally installed extension.
- `-PtitleFirst -Ptour` checks that onboarding appears, can be skipped, and reopens from the Command Palette. Start with a profile that has not seen the walkthrough.
- `-PcoldRuntime` checks download confirmation, installation, and reuse with a separate empty test directory.

Use `tools/prepare-windows-runtime.ps1` to prepare verified components for a Windows test instance. The Gradle task `runProductionServer` starts a dedicated Fabric server from the server JAR in `run-server`.

## Release bundle

Commit the release sources, then run the packager from the repository root.

```sh
python tools/package-release.py
```

The packager rejects uncommitted changes, exports `HEAD` into a fresh temporary directory, and builds the JARs from that export with an isolated Gradle home. The output goes to `dist/1.2.0-<commit>` and contains both JARs, the source ZIP, both license files, `SHA256SUMS`, and the commit ID. The packager checks the archives, version numbers, Fabric metadata, MCEF dependency, and VSIX. Each commit gets a separate release folder.

Before distribution, review the [changelog](../CHANGELOG.md), [installation requirements](../README.md#installation), and [third-party notices](third-party.md). Include [LICENSE](../LICENSE) or link to it when distributing the JARs.
