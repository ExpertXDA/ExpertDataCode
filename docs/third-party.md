# Third-party components

[Quick start](../README.md) · [Сторонние компоненты на русском](third-party.ru.md)

The original ExpertDataCode material is covered by the [project license](../LICENSE). The components below retain their own terms.

| Component | How it is used | License or terms |
|---|---|---|
| Gradle Wrapper 9.2.1 | The source archive includes the wrapper scripts and JAR. The wrapper downloads Gradle to build the project | [Apache-2.0, copy from the Wrapper JAR](../gradle/wrapper/LICENSE.txt) |
| Fabric Loader and Fabric API | Build and runtime dependencies, installed separately | [Fabric Loader](https://github.com/FabricMC/fabric-loader/blob/master/LICENSE), [Fabric API](https://github.com/FabricMC/fabric/blob/1.21.11/LICENSE) |
| Minecraft Java Edition 1.21.11 | Target platform. The game and its assets are installed separately | [Minecraft EULA](https://www.minecraft.net/en-us/eula), [Minecraft Usage Guidelines](https://www.minecraft.net/en-us/usage-guidelines) |
| VSCodium Web Host 1.143.17232 | Downloaded by the client after confirmation. Its distribution includes its notices | [VSCodium license](https://github.com/VSCodium/vscodium/blob/1.143.17232/LICENSE) |
| MCEF Modern 0.3.3 for 1.21.11 | Separate client dependency | [Release page](https://modrinth.com/mod/mcef-modern/version/NfheQM6w) |
| JCEF 146.0.10 | Native files are downloaded from Maven Central after confirmation. Their licenses are in the download | [JCEF Maven](https://github.com/jcefmaven/jcefmaven) |

The client JAR contains the ExpertDataCode Workbench extension. Workbench, Minecraft, Fabric API, MCEF Modern, and JCEF are distributed separately. User-installed extensions live in the local profile and remain subject to their authors' terms.
