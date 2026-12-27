from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]


def git(*arguments):
    return subprocess.check_output(["git", *arguments], cwd=ROOT)


def read_version(commit):
    properties = git("show", f"{commit}:gradle.properties").decode()
    for line in properties.splitlines():
        key, _, value = line.partition("=")
        if key.strip() == "mod_version" and value.strip():
            return value.strip()
    raise ValueError("mod_version is missing from gradle.properties")


def check_jar(path, version, side):
    with ZipFile(path) as jar:
        if jar.testzip() is not None:
            raise ValueError(f"Invalid JAR: {path.name}")
        metadata = json.loads(jar.read("fabric.mod.json"))
        if (metadata["id"], metadata["version"], metadata["environment"]) != ("expertdata", version, side):
            raise ValueError(f"Unexpected Fabric metadata: {path.name}")
        if any("Smoke" in Path(name).stem for name in jar.namelist()):
            raise ValueError(f"Test classes found in {path.name}")

        vsix_path = "expertdata/ExpertDataCode.vsix"
        has_browser = "mcef-modern" in metadata["depends"]
        if side == "client":
            embedded = "org/cef/browser/EditorBrowser.class" in jar.namelist()
            if has_browser == embedded or vsix_path not in jar.namelist():
                raise ValueError("The client distribution is missing its Workbench dependency or VSIX")
            if embedded and not all(any(name.startswith("META-INF/jars/" + dependency) for name in jar.namelist())
                                    for dependency in ("jcef-api-", "jcefmaven-")):
                raise ValueError("The client is missing its embedded Chromium libraries")
            with ZipFile(BytesIO(jar.read(vsix_path))) as vsix:
                package = json.loads(vsix.read("extension/package.json"))
                if vsix.testzip() is not None or package["version"] != version:
                    raise ValueError("The Workbench extension is invalid or has a mismatched version")
        elif has_browser or any(name.startswith(("ru/expertdatacode/client/", "expertdata/", "org/cef/", "META-INF/jars/")) for name in jar.namelist()):
            raise ValueError("The dedicated server distribution contains client components")


def create_source_archive(commit, destination):
    with destination.open("wb") as output:
        subprocess.run(["git", "archive", "--format=zip", "--prefix=ExpertDataCode/", commit],
                       cwd=ROOT, stdout=output, check=True)
    with ZipFile(destination) as archive:
        if archive.testzip() is not None:
            raise ValueError("The source ZIP is invalid")


def build_release(source, temporary):
    source_directory = temporary / "source"
    source_directory.mkdir()
    with ZipFile(source) as archive:
        archive.extractall(source_directory)

    checkout = source_directory / "ExpertDataCode"
    environment = os.environ.copy()
    environment["GRADLE_USER_HOME"] = str(temporary / "gradle-home")
    subprocess.run([os.sys.executable, "tools/build-matrix.py"], cwd=checkout, env=environment, check=True)
    return [directory for directory in (checkout / "build").glob("**/libs")
            if directory.parent == checkout / "build" or directory.parent.parent == checkout / "build"]


def package():
    if git("status", "--porcelain"):
        raise ValueError("Commit the release sources before packaging")
    commit = git("rev-parse", "HEAD").decode().strip()
    version = read_version(commit)
    filename = f"ExpertDataCode-{version}"
    destination = ROOT / "dist" / f"{version}-{commit[:8]}"
    destination.parent.mkdir(exist_ok=True)
    if destination.exists():
        raise FileExistsError(f"Release package already exists at {destination}")

    with TemporaryDirectory(dir=destination.parent, prefix="packaging-") as temporary:
        staging = Path(temporary) / "release"
        staging.mkdir()
        source = staging / (filename + "-source.zip")
        create_source_archive(commit, source)

        files = []
        with TemporaryDirectory(prefix="expertdata-release-build-") as build_temporary:
            directories = build_release(source, Path(build_temporary))
            for directory in directories:
                for jar in sorted(directory.glob(f"ExpertDataCode*-{version}*.jar")):
                    if not jar.name.endswith((f"-{version}.jar", f"-{version}-server.jar")):
                        continue
                    side = "server" if jar.name.endswith("-server.jar") else "client"
                    check_jar(jar, version, side)
                    files.append(Path(shutil.copyfile(jar, staging / jar.name)))
            if len(files) != 36 or len({file.name for file in files}) != 36:
                raise ValueError("Expected 18 distinct client/server pairs")

        files.append(source)
        for name in ("LICENSE", "LICENSE.ru.md", "NOTICE"):
            license_file = staging / name
            license_file.write_bytes(git("show", f"{commit}:{name}"))
            files.append(license_file)

        checksums = "".join(f"{sha256(path.read_bytes()).hexdigest()}  {path.name}\n" for path in files)
        (staging / "SHA256SUMS").write_text(checksums, encoding="ascii", newline="\n")
        (staging / "commit.txt").write_text(commit + "\n", encoding="ascii", newline="\n")
        staging.rename(destination)
    print(destination)


if __name__ == "__main__":
    try:
        package()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        raise SystemExit(str(error)) from error
