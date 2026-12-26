"""Build and validate the client and dedicated-server distributions for each game version."""

import argparse
import importlib.util
from io import BytesIO
import json
import os
from pathlib import Path
import subprocess
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
PACKAGER = importlib.util.spec_from_file_location("packager", ROOT / "tools/package-release.py")
packager = importlib.util.module_from_spec(PACKAGER)
PACKAGER.loader.exec_module(packager)


def properties(path):
    return dict(line.split("=", 1) for line in path.read_text().splitlines() if line and not line.startswith("#"))


def verify(directory, game, version, browser):
    name = "ExpertDataCode" if game == "1.21.11" else f"ExpertDataCode-mc{game}"
    for side, suffix in (("client", ".jar"), ("server", "-server.jar")):
        path = directory / f"{name}-{version}{suffix}"
        packager.check_jar(path, version, side)
        with ZipFile(path) as archive:
            metadata = json.loads(archive.read("fabric.mod.json"))
            expected_java = ">=25" if game.startswith("26.") else ">=21"
            depends = metadata["depends"]
            if depends["minecraft"] != game or depends["java"] != expected_java:
                raise ValueError(f"{path.name} targets a different game or Java version")
            if ("mcef-modern" in depends) != (side == "client" and browser):
                raise ValueError(f"Incorrect Chromium dependency in {path.name}")
            if "ru/expertdatacode/WorkspaceWire$Invitation.class" not in archive.namelist():
                raise ValueError(f"Missing invitation protocol in {path.name}")
            if side == "client":
                with ZipFile(BytesIO(archive.read("expertdata/ExpertDataCode.vsix"))) as extension:
                    package = json.loads(extension.read("extension/package.json"))
                    defaults = package["contributes"]["configurationDefaults"]
                    if defaults["spyglassmc.env.gameVersion"] != game:
                        raise ValueError(f"Incorrect editor target in {path.name}")
        print(path)


def main():
    settings = properties(ROOT / "gradle.properties")
    targets = properties(ROOT / "gradle/versions.properties")
    parser = argparse.ArgumentParser()
    parser.add_argument("versions", nargs="*", help="Minecraft versions to build. Defaults to all targets.")
    args = parser.parse_args()
    for game in args.versions or targets:
        if game not in targets:
            parser.error(f"Unsupported game version {game}")
        java = "25" if game.startswith("26.") else "21"
        environment = os.environ.copy()
        if home := environment.get(f"JAVA{java}_HOME"):
            environment["JAVA_HOME"] = home
        wrapper = ["gradlew.bat"] if os.name == "nt" else ["sh", "./gradlew"]
        subprocess.run([*wrapper, f"-Pmc={game}", "build", "--no-daemon"], cwd=ROOT, env=environment, check=True)
        build = ROOT / "build"
        if game != settings["minecraft_version"]:
            build /= game
        verify(build / "libs", game, settings["mod_version"], "," in targets[game])


if __name__ == "__main__":
    main()
