# ExpertDataCode

[Русский README](README.ru.md)

Edit data packs and resource packs inside Minecraft. Press **F8** to open a Code-OSS Workbench, validate functions with Minecraft's own command parser, apply changes in game, and edit shared files with other players.

## Requirements

| Component | Version |
|---|---|
| Minecraft Java Edition | **1.21.11** |
| Java | **21** |
| Fabric Loader | 0.18.6 or later. Tested with 0.20.1 |
| Fabric API | 0.141.6 or later for 1.21.11 |
| MCEF Modern | [0.3.3 for 1.21.11](https://modrinth.com/mod/mcef-modern/version/NfheQM6w), client only |
| Editor platforms | Windows and Linux x86-64. The component installer requires `tar` |

## Installation

1. Put `ExpertDataCode-1.2.0.jar`, Fabric API, and MCEF Modern in the client's `mods` folder. For a dedicated Fabric server, install `ExpertDataCode-1.2.0-server.jar` and Fabric API in the server's `mods` folder.
2. Start Minecraft and press **F8**. If Workbench or Chromium is missing, confirm the download. The installer shows per-file and overall progress.
3. Follow or skip **Getting Started**. It appears once per profile, including after an upgrade from 1.1.0. To reopen it, use **Explorer → Minecraft Collaboration** or `F1 → ExpertDataCode: Getting Started`.

The shared runtime cache is `%LOCALAPPDATA%/ExpertDataCode/runtime` on Windows. On Linux it is `$XDG_DATA_HOME/ExpertDataCode/runtime` or `~/.local/share/ExpertDataCode/runtime`. Each launcher instance has a separate Workbench profile for settings and extensions alongside the cache.

## Your first data pack

In a singleplayer world, press **F8**, run **F1 → ExpertDataCode: Create Pack**, and select **Current world · datapacks**. Open the generated `hello.mcfunction`, change the `say` command, save the file, and press **Ctrl+Alt+R**. For a pack named `demo`, run `/function demo:hello` in Minecraft with the required in-game permissions.

To edit together, use **Explorer → Minecraft Collaboration → Add developer**, grant the permissions the other player needs, and open the same file under **Open shared packs**.

## Documentation

- [Packs, extensions, and collaborative editing](docs/user-guide.md)
- [Architecture and access control](docs/architecture.md)
- [Builds, tests, and release packaging](docs/development.md)
- [Changelog](CHANGELOG.md)
- [Third-party components and licenses](docs/third-party.md)

## License

You may use the official JARs commercially and redistribute them unchanged, including in modpacks, subject to the applicable Minecraft and platform terms. Modifying the project's source code or JARs requires prior written permission from ExpertXDA. [License](LICENSE) · [Лицензия на русском](LICENSE.ru.md)
