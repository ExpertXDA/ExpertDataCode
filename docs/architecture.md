# ExpertDataCode architecture

[Quick start](../README.md) · [Архитектура на русском](architecture.ru.md)

## Components

| Area | Entry points and state owner |
|---|---|
| Fabric client | `ExpertDataClient` registers the editor shortcut, game events, and network handlers. `WorkbenchScreen` forwards input and draws the browser texture. |
| Editor runtime | `WorkbenchSession` owns the browser, local bridge, and startup task. `WorkbenchRuntime` starts and manages the local Web Host. `RuntimeAssets` verifies and installs shared components. |
| Workbench extension | `ide/extension.cjs` registers pack commands, collaboration, Minecraft completion, profile import, and onboarding. `workspace.cjs` implements the virtual file system and synchronizes open documents. |
| Fabric server | `ExpertDataCode` registers lifecycle events and chat commands. `WorkspaceSession` assembles network messages, applies request limits, and owns the file work queue. |
| World operations | `WorkspaceRequests` checks permissions and routes operations to `SharedWorkspace`, `MinecraftCommandService`, or `DatapackPublisher`. |
| Files and revisions | `PackWorkspace` validates paths and formats. `PackDeployment` tracks staged publication. `WorldPackHistory` retains revisions of folders edited directly in a singleplayer world. |

```mermaid
flowchart LR
    W[Workbench and extension] -->|Loopback HTTP| B[LocalBridge]
    B -->|Resource preview| P[ResourcePreview]
    B -->|Fabric PLAY| S[WorkspaceSession]
    S --> R[WorkspaceRequests]
    R --> D[SharedWorkspace]
    R --> M[MinecraftCommandService]
    R --> A[DatapackPublisher]
```

The editor uses VSCodium Web Host 1.143.17232 with a Node Extension Host. MCEF Modern renders the Chromium window inside Minecraft. Resource previews use the standard Workbench webview. Spyglass is available through Open VSX for local packs. [VSCodium Web Host](https://github.com/VSCodium/vscodium/releases/tag/1.143.17232) · [Spyglass](https://open-vsx.org/extension/SPGoding/datapack-language-server)

## Threads and shutdown

The Minecraft client owns input, zoom, and browser texture rendering. Archive preparation, Web Host startup, and settings writes use a separate queue. The local HTTP bridge serves requests on virtual threads and limits concurrent requests.

On the server, Fabric message assembly and reply delivery are tied to the player's connection. Permission checks, file operations, and pack publication use a single workspace queue. Player commands and resource reloads run through Minecraft's server thread. Disconnecting discards unfinished messages and removes the player's editor presence.

Closing the editor hides the browser and retains its open tabs for the session. Exiting Minecraft closes the browser, bridge, and Web Host. A parent-process check shuts down the Web Host after an unexpected Minecraft exit.

## Profiles, cache, and workspaces

- Workbench and JCEF share a per-user cache partitioned by component version and platform. Download size and SHA-256 are verified. An installation lock serializes concurrent setup.
- The Workbench profile is keyed by the game directory and stored outside it. This lets Code-OSS load the built-in extension even when the whole launcher instance is open. Older profiles can be moved with their settings and extensions.
- Local drafts live in `<game directory>/expertdata/local`. Existing singleplayer packs open from `<world>/datapacks`. Server drafts live in `<world>/expertdata/draft` and are exposed through the `expertdata:` virtual scheme.
- Publishing a draft uses a staged copy. For direct singleplayer edits, snapshots are saved under `<world>/expertdata/world-pack-history`. Reloads retain a previous good revision. If validation rejects an edit, the last known good version is restored when available and the rejected files are kept for inspection.

## Permissions and edit conflicts

Local HTTP services bind to `127.0.0.1` and the bridge checks a request token. The Minecraft server derives the player's UUID from their connection and checks permissions on each operation. Server drafts are confined to the declared pack folders. Connecting to a server does not install local extensions.

| Permission | Access |
|---|---|
| `VIEW` | Open, read, and search shared files |
| `EDIT` | Change existing shared files |
| `CREATE` | Create files, folders, and packs |
| `DELETE` | Delete files. Renaming requires both `DELETE` and `CREATE` |
| `APPLY` | Apply and roll back shared data packs |
| `COMMAND` | Run commands with the player's own in-game permissions |
| `LOGS` | Read the server's pack-related log |
| `MANAGE` | Review requests and grant permissions within the caller's rights |

Text operations use UTF-16 offsets. The server checks the document epoch, transforms edits against the current revision, and keeps a bounded history for brief disconnects. Binary writes carry the expected SHA-256 and reject conflicting revisions. If the edit history is lost, the client retains the conflicting draft so the user can copy it.

## Function debugging

The current interface reports Minecraft diagnostics, command output, and file locations. Step-through debugging would require a DAP adapter integrated with Minecraft's function executor. It would need stack inspection, safe breakpoints, synchronization with the game thread, and tests for `execute`, `return`, `schedule`, macros, and recursion. [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/)
