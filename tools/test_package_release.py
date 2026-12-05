import importlib.util
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile


SCRIPT = Path(__file__).with_name("package-release.py")
SPEC = importlib.util.spec_from_file_location("package_release", SCRIPT)
package_release = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(package_release)


class ReleasePackagingTest(unittest.TestCase):
    def test_read_version_uses_recorded_commit(self):
        with patch.object(
            package_release,
            "git",
            return_value=b"minecraft_version=1.21.11\nmod_version=1.2.0\n",
        ) as git:
            self.assertEqual(package_release.read_version("01234567"), "1.2.0")

        git.assert_called_once_with("show", "01234567:gradle.properties")

    def test_build_release_uses_archived_source_and_isolated_gradle_home(self):
        with TemporaryDirectory() as directory:
            temporary = Path(directory)
            source = temporary / "source.zip"
            with ZipFile(source, "w") as archive:
                archive.writestr("ExpertDataCode/gradlew", "#!/bin/sh\n")
                archive.writestr("ExpertDataCode/gradlew.bat", "@echo off\r\n")

            build_directory = temporary / "build"
            build_directory.mkdir()
            with patch.object(package_release.subprocess, "run") as run:
                libs = package_release.build_release(source, build_directory)

            checkout = build_directory / "source" / "ExpertDataCode"
            wrapper = checkout / ("gradlew.bat" if os.name == "nt" else "gradlew")
            expected_command = [str(wrapper)] if os.name == "nt" else ["sh", str(wrapper)]
            run.assert_called_once_with(
                [
                    *expected_command,
                    "--gradle-user-home",
                    str(build_directory / "gradle-home"),
                    "build",
                    "--no-daemon",
                    "--no-build-cache",
                ],
                cwd=checkout,
                env=run.call_args.kwargs["env"],
                check=True,
            )
            self.assertEqual(
                Path(run.call_args.kwargs["env"]["GRADLE_USER_HOME"]),
                build_directory / "gradle-home",
            )
            self.assertEqual(libs, checkout / "build" / "libs")

    def test_package_ignores_workspace_build_outputs(self):
        with TemporaryDirectory() as directory:
            temporary = Path(directory)
            root = temporary / "repository"
            stale_libs = root / "build" / "libs"
            fresh_libs = temporary / "isolated" / "libs"
            stale_libs.mkdir(parents=True)
            fresh_libs.mkdir(parents=True)

            filename = "ExpertDataCode-1.2.0"
            for suffix in (".jar", "-server.jar"):
                (stale_libs / (filename + suffix)).write_bytes(b"stale workspace artifact")
                (fresh_libs / (filename + suffix)).write_bytes(b"fresh isolated artifact")

            def git(*arguments):
                if arguments == ("status", "--porcelain"):
                    return b""
                if arguments == ("rev-parse", "HEAD"):
                    return b"0123456789abcdef0123456789abcdef01234567\n"
                if arguments[0] == "show" and arguments[1].partition(":")[2] in {"LICENSE", "LICENSE.ru.md"}:
                    return b"release license\n"
                raise AssertionError(arguments)

            def create_source_archive(_commit, destination):
                with ZipFile(destination, "w") as archive:
                    archive.writestr("ExpertDataCode/gradle.properties", "mod_version=1.2.0\n")

            with (
                patch.object(package_release, "ROOT", root),
                patch.object(package_release, "git", side_effect=git),
                patch.object(package_release, "read_version", return_value="1.2.0"),
                patch.object(package_release, "create_source_archive", side_effect=create_source_archive),
                patch.object(package_release, "build_release", return_value=fresh_libs) as build_release,
                patch.object(package_release, "check_jar"),
                patch("builtins.print"),
            ):
                package_release.package()

            build_release.assert_called_once()
            release = root / "dist" / "1.2.0-01234567"
            for suffix in (".jar", "-server.jar"):
                self.assertEqual((release / (filename + suffix)).read_bytes(), b"fresh isolated artifact")
            for name in ("LICENSE", "LICENSE.ru.md"):
                self.assertEqual((release / name).read_bytes(), b"release license\n")


if __name__ == "__main__":
    unittest.main()
