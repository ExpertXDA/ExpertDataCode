# Development and release packaging

[Quick start](../README.md) · [Разработка на русском](development.ru.md)

Builds require Git, JDK 21 for Minecraft 1.21.x and JDK 25 for 26.x. JavaScript tests use Node.js 24. The build matrix and release packager require Python 3.10 or later. The Gradle Wrapper verifies Gradle 9.9.4 with SHA-256.

## Builds and tests

Use `./gradlew` on Linux and `gradlew.bat` on Windows.

```sh
./gradlew build
node --test ide/collaboration.test.cjs ide/workspace.test.cjs
python -m unittest discover -s tools
```

The Gradle build produces client and server JARs in `build/libs`. It also runs `workspaceSmoke`, which covers access checks, merging edits, reconnecting, binary conflicts, ZIP path boundaries, and rollback. The extension VSIX is built in `build/ide` and packaged inside the client JAR.

The default build targets 1.21.11. Use `./gradlew -Pmc=26.4 build` for another game version. Set `JAVA21_HOME` and `JAVA25_HOME` to the two JDK directories and run `python tools/build-matrix.py` to build and check every version in [the target list](../gradle/versions.properties). Other versions write their JARs to `build/<game version>/libs`.

### Minecraft integration tests

```powershell
.\gradlew.bat smokeClient -PtwoPlayers -PprofileImport
.\gradlew.bat smokeClient -PtitleFirst -Ptour -PsmokeDirectory=run-smoke-tour
.\gradlew.bat smokeClient -PcoldRuntime
```

These tests start a separate Fabric client. Minecraft writes screenshots to the test instance's `screenshots` directory.

- `-PslowReload` delays Apply and Restore Previous Pack by 20 seconds each and saves a second draft during Apply.
- `-PtwoPlayers -PsharedExplorer` accepts a real invitation and mounts the host's data and resource packs. It uses Explorer's **New File** to create and save a file, checks the guest's caret and pointer in the host editor, and verifies that both clients receive each other's edits.
- `-PtwoPlayers` connects a second client to check access requests, grants, and live editing.
- `-PprofileImport` imports a test profile and runs a locally installed extension.
- `-PtitleFirst -Ptour` checks that onboarding appears, can be skipped, and reopens from the Command Palette. Start with a profile that has not seen the walkthrough.
- `-PcoldRuntime` checks download confirmation, installation, and reuse with a separate empty test directory.

Use `-Pworlds` in a separate disposable instance to test a stale request across two worlds and stop the server during reload. Use `-PtwoPlayers -Precovery` to revoke access while a read is queued. Use `-Prepair` only with a disposable copy of a verified cache in the instance's `runtime-cache` folder. This test removes one Code-OSS file, confirms repair and checks that Chromium is reused.

Use `tools/prepare-windows-runtime.ps1` to prepare verified components for a Windows test instance. The Gradle task `runProductionServer` starts a dedicated Fabric server from the server JAR in `run-server`.

## Release bundle

Commit the release sources, then run the packager from the repository root.

```sh
python tools/package-release.py
```

The packager requires a clean commit and both JDKs. It exports HEAD, builds all 18 versions with a separate Gradle home, checks Fabric metadata, VSIX, licenses and icons, and writes 36 JARs, source ZIP, LICENSE, LICENSE.ru.md, NOTICE, SHA256SUMS and commit.txt under `dist/<version>-<commit>`.

Before distribution, review the [changelog](../CHANGELOG.md), [installation requirements](../README.md#installation), and [third-party notices](third-party.md). Include [LICENSE](../LICENSE) or link to it when distributing the JARs.
