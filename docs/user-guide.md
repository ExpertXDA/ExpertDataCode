# Using ExpertDataCode

[Quick start](../README.md) · [Руководство на русском](user-guide.ru.md)

## Opening the editor

In singleplayer, Explorer opens editable copies in `<world>/expertdata/world-drafts/datapacks`. From the title screen or while connected to a remote server, it opens the game directory supplied by Fabric. Use **Open shared packs** to add the server's shared project.

| Action | Shortcut |
|---|---|
| Open the editor | `F8`, configurable in Minecraft controls |
| Return to Minecraft | `Esc`, the editor shortcut, or the gray close button |
| Open the Command Palette | `F1` |
| Save the current file | `Ctrl+S` |
| Apply the current pack | `Ctrl+Alt+R` |
| Zoom in, zoom out, or reset Workbench zoom | `Ctrl++`, `Ctrl+-`, `Ctrl+0` |

Auto Save is off by default. Workbench zoom is independent of Minecraft's GUI scale. You can also open the editor with `/expertide`.

## Where to edit a world pack

After opening a world for the first time, edit the files in `expertdata/world-drafts/datapacks`. Minecraft reads the published snapshot from `datapacks`. If you change files directly in `datapacks`, the editor keeps its existing draft. Copy those changes into the draft before applying it again. Older `working-*` copies remain available in the history directory.

## Working with packs

- Run **F1 → ExpertDataCode: Create Pack** to create a pack for the running game version. Minecraft 1.21.11 uses **94.1** for data packs and **75.0** for resource packs. Use the current world folder, the local drafts in `expertdata/local`, or an open shared folder.
- **Import Pack ZIP** accepts archives with `pack.mcmeta` at their root. **Import File into Pack** copies an image, model, sound, or other file into a pack. **Export Pack ZIP** saves the selected pack as a ZIP. Import a zipped pack as a folder before editing it.
- Open a pack file and choose **Apply Pack** or press **Ctrl+Alt+R**. Local data packs apply in your own world. Shared data packs require `APPLY` permission and reload on the server. Resource packs are previewed in your client.
- Apply validates and loads a snapshot. Changes saved during reload stay in the draft. **Restore Previous Pack** restores the previous files. The last successful snapshot and its predecessor live in `<world>/expertdata/world-pack-history`. See **Problems** and **Output → Minecraft** for reload errors.
- To apply local packs automatically after saving, enable `expertdata.autoApply`. It waits 1.2 seconds after a save and is off by default.

## Profiles and extensions

Run **ExpertDataCode: Import VS Code Profile** from **Minecraft Collaboration** or the Command Palette. The importer looks for VS Code, VS Code Insiders, and VSCodium profiles. You can also enter a path to a `User` directory or an individual profile. Select themes, editor settings, shortcuts, snippets, and extensions. Each game directory has its own Workbench profile in `ExpertDataCode/profiles`, alongside the runtime cache. The importer copies supported settings and merges keybindings and snippets into that profile.

The extension picker shows each source. **From this computer** installs the selected local copy. **Open VSX** downloads the selected extension. **ExpertDataCode: Install Local VSIX** installs an archive from disk. Use **Extensions** to install, disable, or uninstall packages.

For data pack support, search for `SPGoding.datapack-language-server` (Spyglass). If an extension asks for a trusted folder, check **Workspace Trust**. Compatibility depends on the extension's runtime and API requirements, including dependencies on Electron, native tools, or Microsoft Marketplace.

## Editing together

After accepting, press **F8**. **Minecraft · Shared** opens in Explorer. It imports editable copies of the world's data packs and the LAN host's resource packs, including supported ZIP packs. Reopening the workspace preserves changes to those copies. To make a pack, create a folder under `datapacks` or `resourcepacks`. For the standard Explorer action, right-click a folder inside a pack, choose **New File**, type the name, and press **Enter**. Save with **Ctrl+S**. You need **Create** and **Edit** access. Use **Minecraft Collaboration → New shared file** to pick a pack and enter a path inside it, such as `data/demo/function/hello.mcfunction`.

1. Join the same world with ExpertDataCode on both clients and the server. The owner presses **F8**, opens **Minecraft Collaboration → Invite a player** and chooses a name.
2. The invited player has two minutes to select **Accept** or **Decline** in Minecraft. Accepting grants `VIEW`, `EDIT` and `CREATE`. The sender sees the answer in chat. Players can also request access with `/expertdata request`. Use **Requests and permissions** to review requests, change rights or revoke access.
3. The host uses **Open shared packs**. Both players open the same function under **Minecraft · Shared**. The server keeps drafts in `<world>/expertdata/draft`. Edits appear as you type. In the same file you can see other players' colored carets, selections, and mouse pointers over text. Open **Players in the shared workspace** from the panel or the status bar to jump to a player's file and cursor. **Search shared packs** finds text.
4. Permissions are independent. Renaming requires `CREATE` and `DELETE`. `COMMAND` runs commands with the caller's in-game permissions. `APPLY` loads a data pack on the server with the server's function permissions. See the [permissions table](architecture.md#permissions-and-edit-conflicts) for the full list.

## Limitations

- Diagnostics report parse errors and Minecraft log messages. Breakpoints and step-through debugging for `.mcfunction` require a separate integration with Minecraft's function executor.
- Changes Minecraft reads only at world startup require a world restart. Resource packs use the standard full client reload.
- Local and shared drafts allow 4 MiB per file, 16 MiB per ZIP, and 64 MiB or 4,096 entries per extracted pack. The shared workspace limit is 128 MiB. Live text is limited to 256 KiB per file. World pack history has a separate limit of 192 MiB and 12,000 entries per snapshot. Use **Copy draft** and reopen the file after a conflict.
- Invitations grant VIEW, EDIT and CREATE only. APPLY, DELETE and COMMAND require separate grants. APPLY loads functions with server privileges. COMMAND runs with the calling player’s permissions. Restoring files cannot undo commands already executed in the world.
- Resource packs are not automatically distributed by the server. Step-by-step function debugging is unavailable. Editor extensions run with your local user privileges. Install only trusted extensions. Local diagnostics and completions stay on the client.
- Some extensions only support local packs. Shared resource packs can be downloaded for client preview. Automatic delivery as a server resource pack is outside the current release.
- The embedded Chromium window limits some native dialogs. Workbench commands use its own palette and forms.

## Troubleshooting

- **Fabric asks for MCEF Modern.** Install the MCEF release matching your version of Minecraft in the client's `mods` folder. Use the separate server JAR on a dedicated server.
- **Component installation was interrupted.** Reopen the editor and confirm the missing download. Verified components stay in the shared cache. A transfer with no data for one minute is stopped.
- **A player cannot see the shared folder.** Check that they joined the same world and have `VIEW` permission. Grant `EDIT` to edit files and `CREATE` to add them.
- **An extension does not work in a workspace.** Check its message in **Extensions** and review **Workspace Trust**.
