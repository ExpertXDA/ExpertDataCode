from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]


def git(*arguments):
    return subprocess.check_output(["git", *arguments], cwd=ROOT)


def read_version():
    properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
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
            if not has_browser or vsix_path not in jar.namelist():
                raise ValueError("The client distribution is missing its Workbench dependency or VSIX")
            with ZipFile(BytesIO(jar.read(vsix_path))) as vsix:
                package = json.loads(vsix.read("extension/package.json"))
                if vsix.testzip() is not None or package["version"] != version:
                    raise ValueError("The Workbench extension is invalid or has a mismatched version")
        elif has_browser or any(name.startswith(("ru/expertdatacode/client/", "expertdata/")) for name in jar.namelist()):
            raise ValueError("The dedicated server distribution contains client components")


def package():
    if git("status", "--porcelain"):
        raise ValueError("Commit the release sources before packaging")
    version = read_version()
    commit = git("rev-parse", "HEAD").decode().strip()
    filename = f"ExpertDataCode-{version}"
    destination = ROOT / "dist" / f"{version}-{commit[:8]}"
    destination.parent.mkdir(exist_ok=True)
    if destination.exists():
        raise FileExistsError(f"Release package already exists at {destination}")

    with TemporaryDirectory(dir=destination.parent, prefix="packaging-") as temporary:
        staging = Path(temporary) / "release"
        staging.mkdir()
        files = []
        for side, suffix in (("client", ".jar"), ("server", "-server.jar")):
            jar = ROOT / "build" / "libs" / (filename + suffix)
            check_jar(jar, version, side)
            files.append(Path(shutil.copyfile(jar, staging / jar.name)))

        source = staging / (filename + "-source.zip")
        with source.open("wb") as output:
            subprocess.run(["git", "archive", "--format=zip", "--prefix=ExpertDataCode/", commit],
                           cwd=ROOT, stdout=output, check=True)
        with ZipFile(source) as archive:
            if archive.testzip() is not None:
                raise ValueError("The source ZIP is invalid")
        files.append(source)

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
