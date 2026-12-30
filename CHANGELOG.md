# Changelog

[История версий на русском](CHANGELOG.ru.md)

## 1.3.2

- After accepting an invitation, guests can open the world's shared data packs and the LAN host's resource packs. Existing shared drafts are kept.
- Guests can type a name in Explorer's **New File** field and save inside a shared pack when granted **Create** and **Edit**.
- Shared text editors show named carets, selections, and mouse pointers over visible text. The player list opens a collaborator's file and jumps to their cursor when the revision matches.
- Remote edits apply to the affected ranges. Edits typed while a revision is in flight are carried forward when the server can supply the intervening changes.

## 1.3.1

- Local function checks and completions stay on the client. Shared functions use the command parser of the server that owns the workspace.
- Separate edits now preserve concurrent deletions. Hidden tabs receive updates by URI. When the file changes externally or its history expires, use **Copy draft** before reopening.
- **Apply Pack** loads the checked snapshot. Later saves stay in the world draft. Interrupted deployments restore the previous files. A failed backup stops the editor from opening the world.
- Access requests expire after five minutes. Queued actions recheck permissions. Players without VIEW have separate request limits.
- **Repair cache** checks component files and downloads only damaged components. Profile import keeps the Minecraft version selected by the build.
- Added the original icon, license files and notices to both distributions. The release build verifies all 18 client and server pairs.

## 1.3.0

- Invite an online player from Minecraft Collaboration. The recipient can accept or decline in Minecraft. An accepted invitation grants read, edit and create permissions.
- Added Fabric builds for 1.21 through 1.21.11 and 26.1 through 26.4. Pack templates use the running game's data and resource formats.

## 1.2.0

- Added a Getting Started walkthrough on first launch, including upgrades from 1.1.0. It covers navigation, pack editing, diagnostics, inviting players, and profile import.
- Separated editor startup, network transport, pack publication, Minecraft commands, and Workbench extension features. Workspace formats, permissions, and the network protocol are unchanged.
- Added development instructions and packaging for the client JAR, server JAR, and source archive with SHA-256 checksums.
- Enforced storage quotas for shared drafts and bounded pending workspace requests across reconnects. Players with workspace access get admission priority for multi-part uploads.
- Shared pack apply and rollback report the outcome without disclosing server-wide diagnostics. Reading diagnostics requires the **Logs** permission.
- The release packager builds both JARs from the same commit as the source archive, using an isolated Gradle home.

## 1.1.0

- Added download confirmation, progress indicators, and a shared cache for Workbench components.
- The editor opens the current world's `datapacks` folder or the launcher's game directory. Added a dark default theme, a horizontal menu, and independent editor zoom.
- Fixed input handling, Explorer context menus, and image previews. Added a collaboration panel and local VS Code extension import.
- Split the dedicated-server component into a separate JAR. Fabric checks the MCEF dependency before starting the client.

## 1.0.0

- Embedded Code-OSS Workbench for data packs and resource packs in Minecraft 1.21.11.
- Pack application, diagnostics, rollback, shared workspaces, granular access, and live editing.
