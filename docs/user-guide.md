# Using ExpertDataCode

[Quick start](../README.md) · [Руководство на русском](user-guide.ru.md)

## Opening the editor

In singleplayer, Explorer opens the current world's `datapacks` folder. From the title screen or while connected to a remote server, it opens the game directory supplied by Fabric. Use **Open shared packs** to add the server's shared project.

| Action | Shortcut |
|---|---|
| Open the editor | `F8`, configurable in Minecraft controls |
| Return to Minecraft | `Esc`, the editor shortcut, or the gray close button |
| Open the Command Palette | `F1` |
| Save the current file | `Ctrl+S` |
| Apply the current pack | `Ctrl+Alt+R` |
| Zoom in, zoom out, or reset Workbench zoom | `Ctrl++`, `Ctrl+-`, `Ctrl+0` |

Auto Save is off by default. Workbench zoom is independent of Minecraft's GUI scale. You can also open the editor with `/expertide`.

## Working with packs

- Run **F1 → ExpertDataCode: Create Pack** to create a data pack with format **94.1** or a resource pack with format **75.0**. Use the current world folder, the local drafts in `expertdata/local`, or an open shared folder.
- **Import Pack ZIP** accepts archives with `pack.mcmeta` at their root. **Import File into Pack** copies an image, model, sound, or other file into a pack. **Export Pack ZIP** saves the selected pack as a ZIP. Import a zipped pack as a folder before editing it.
- Open a pack file and choose **Apply Pack** or press **Ctrl+Alt+R**. Local data packs apply in your own world. Shared data packs require `APPLY` permission and reload on the server. Resource packs are previewed in your client.
- Applying validates JSON and compiles functions before Minecraft reloads the pack. For direct edits under the current world's `datapacks`, snapshots are stored in `<world>/expertdata/world-pack-history`. A rejected version is kept in a `working-*` directory when rollback is needed. Use **Restore Previous Pack** to return to the previous applied version. See **Problems** for file diagnostics and **Open Game Diagnostics** for reload messages in **Output → Minecraft**.
- To apply local packs automatically after saving, enable `expertdata.autoApply`. It waits 1.2 seconds after a save and is off by default.

## Profiles and extensions

Run **ExpertDataCode: Import VS Code Profile** from **Minecraft Collaboration** or the Command Palette. The importer looks for VS Code, VS Code Insiders, and VSCodium profiles. You can also enter a path to a `User` directory or an individual profile. Select themes, editor settings, shortcuts, snippets, and extensions. Each game directory has its own Workbench profile in `ExpertDataCode/profiles`, alongside the runtime cache. The importer copies supported settings and merges keybindings and snippets into that profile.

The extension picker shows each source. **From this computer** installs the selected local copy. **Open VSX** downloads the selected extension. **ExpertDataCode: Install Local VSIX** installs an archive from disk. Use **Extensions** to install, disable, or uninstall packages.

For data pack support, search for `SPGoding.datapack-language-server` (Spyglass). If an extension asks for a trusted folder, check **Workspace Trust**. Compatibility depends on the extension's runtime and API requirements, including dependencies on Electron, native tools, or Microsoft Marketplace.

## Editing together

1. Join a world running ExpertDataCode and choose **Minecraft Collaboration → Request edit access**. You can also run `/expertdata request` in chat.
2. The world owner uses **Add developer** to select an online player and grant permissions. Use **Requests and permissions** to review requests or revoke rights. The equivalent chat commands are `/expertdata requests`, `/expertdata grant Alice VIEW,EDIT,CREATE`, `/expertdata revoke Alice`, and `/expertdata deny Alice`. The commands accept online player names and UUIDs.
3. Both players use **Open shared packs** and open the same function under **Minecraft · Shared**. The server keeps drafts in `<world>/expertdata/draft`. Edits are sent as you type, and the open file shows other players' cursors and selections. Use **Search shared packs** to find text and **Active developers** to see participants and their open files.
4. Permissions are independent. Renaming requires `CREATE` and `DELETE`. `COMMAND` runs commands with the caller's in-game permissions. `APPLY` loads a data pack on the server with the server's function permissions. See the [permissions table](architecture.md#permissions-and-edit-conflicts) for the full list.

## Limitations

- Diagnostics report parse errors and Minecraft log messages. Breakpoints and step-through debugging for `.mcfunction` require a separate integration with Minecraft's function executor.
- Changes Minecraft reads only at world startup require a world restart. Resource packs use the standard full client reload.
- Shared files are limited to 4 MiB, ZIP archives to 16 MiB, and text in live sessions to 256 KiB. If a file is replaced or its revision history is lost, the conflicting draft stays in the editor so you can copy it. Binary writes use SHA-256 to detect conflicts.
- Some extensions only support local packs. Shared resource packs can be downloaded for client preview. Automatic delivery as a server resource pack is outside the current release.
- The embedded Chromium window limits some native dialogs. Workbench commands use its own palette and forms.

## Troubleshooting

- **Fabric asks for MCEF Modern.** Install the MCEF release for Minecraft 1.21.11 in the client's `mods` folder. Use the separate server JAR on a dedicated server.
- **Component installation was interrupted.** Reopen the editor and confirm the missing download. Verified components stay in the shared cache. A transfer with no data for one minute is stopped.
- **A player cannot see the shared folder.** Check that they joined the same world and have `VIEW` permission. Grant `EDIT` to edit files and `CREATE` to add them.
- **An extension does not work in a workspace.** Check its message in **Extensions** and review **Workspace Trust**.
