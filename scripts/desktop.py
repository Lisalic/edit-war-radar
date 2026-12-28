#!/usr/bin/env python3
"""Build, check, run and package the Edit-War Radar desktop app.

  python3 scripts/desktop.py                     run it from source
  python3 scripts/desktop.py --test              run the tests
  python3 scripts/desktop.py --window-check DIR  drive the window with invented articles; pictures go to DIR
  python3 scripts/desktop.py --smoke             check it against the live feed, without touching saved data
  python3 scripts/desktop.py --screenshots       make the README's pictures again
  python3 scripts/desktop.py --package           make the app for this computer, with its own Java
  python3 scripts/desktop.py --download [VERSION]  the same as one file to give away, in dist/
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import platform
import plistlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

NAME = "Edit-War Radar"
ROOT = Path(__file__).resolve().parents[1]
SYSTEM = platform.system()
APP = ROOT / (f"{NAME}.app" if SYSTEM == "Darwin" else NAME)
DIST = ROOT / "dist"
DATA = ROOT / "data"
VERSION = re.search(r"<artifactId>wiki-editwar</artifactId>\s*<version>(.+?)</version>", (ROOT / "pom.xml").read_text(encoding="utf-8"))[1]

# Java separates the entries of a class path with this, so nothing it runs may lie in a folder with one in its name.
UNUSABLE_PATH = os.pathsep in str(ROOT)
BUILD = Path(os.environ.get("EW_DESKTOP_BUILD")
             or (Path(tempfile.gettempdir()) / "edit-war-radar-build" if UNUSABLE_PATH else ROOT / "target/desktop"))
LIB = BUILD / "lib"
ICONS = ROOT / "scripts/icons"

JVM_OPTIONS = [
    "-Xmx512m",
    "-XX:+UseSerialGC",
    "-XX:ActiveProcessorCount=2",
    "--enable-native-access=ALL-UNNAMED",  # MacWindow: the title bar
    "-Dorg.slf4j.simpleLogger.defaultLogLevel=error",
]

# Starts a copy in ~/Library/Caches when the app itself lies in a folder Java cannot run from.
STAGING_LAUNCHER = """#!/bin/bash
set -euo pipefail
umask 077
contents="$(cd "$(dirname "$0")/.." && pwd)"
base="$HOME/Library/Caches/{name}"
staged="$base/{build_id}"
binary="$staged/{name}.app/Contents/MacOS/{name}"
if [[ ! -f "$staged/ready" ]]; then
  mkdir -p "$base"
  find "$base" -mindepth 1 -maxdepth 1 -type d ! -name native -exec rm -rf {{}} +
  mkdir -p "$staged"
  # Copy-on-write where possible: instant and without extra disk space.
  /bin/cp -cR "$contents/.." "$staged/{name}.app" 2>/dev/null || /usr/bin/ditto "$contents/.." "$staged/{name}.app"
  /bin/mv -f "$binary.native" "$binary"
  touch "$staged/ready"
fi
exec "$binary" "$@"
"""


def java_home() -> Path:
    homebrew = Path("/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home")
    if "JAVA_HOME" in os.environ:
        return Path(os.environ["JAVA_HOME"])
    if homebrew.is_dir():
        return homebrew
    if SYSTEM == "Darwin":
        return Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "21"], text=True).strip())
    raise SystemExit("Set JAVA_HOME to a JDK 21.")


def tool(home: Path, name: str) -> Path:
    return home / "bin" / (f"{name}.exe" if SYSTEM == "Windows" else name)


def run(*command, env: dict[str, str] | None = None) -> None:
    subprocess.run([str(part) for part in command], cwd=ROOT, env=env, check=True)


def maven(home: Path, *arguments) -> None:
    env = os.environ | {"JAVA_HOME": str(home), "MAVEN_OPTS": "-Xmx768m -XX:ActiveProcessorCount=2"}
    offline = ["-o"] if os.environ.get("EW_OFFLINE") == "1" else []
    run(shutil.which("mvn") or "mvn", "-q", *offline, f"-Deditwar.buildDirectory={BUILD}", *arguments, env=env)


def build(home: Path) -> None:
    """The program and its libraries as separate jars: JavaFX has to stay a set of modules."""
    shutil.rmtree(LIB, ignore_errors=True)
    maven(home, "test-compile", "jar:jar", "dependency:copy-dependencies", "-DincludeScope=runtime", f"-DoutputDirectory={LIB}")
    shutil.copy2(BUILD / f"wiki-editwar-{VERSION}.jar", LIB / "wiki-editwar.jar")


def javafx_modules() -> list[str]:
    """JavaFX publishes an empty jar beside each platform's real one; only the latter are modules."""
    return sorted(jar.name for jar in LIB.glob("javafx-*-*-*.jar"))


def run_from_source(home: Path, main_class: str, *arguments, class_path: str = "", options: tuple[str, ...] = (),
                    recordings: Path = DATA) -> None:
    run(tool(home, "java"), *JVM_OPTIONS, *options,
        f"-Deditwar.recordings={recordings}",
        "--module-path", os.pathsep.join(str(LIB / name) for name in javafx_modules()),
        "--add-modules", "javafx.controls",
        "-cp", class_path + str(LIB / "*"),
        main_class, *arguments)


def screenshots(home: Path) -> None:
    with tempfile.TemporaryDirectory(dir=BUILD) as temp:
        run(sys.executable, ROOT / "scripts/make_example_day.py", Path(temp) / "demo.jsonl")
        run_from_source(home, "editwar.desktop.Launcher", "--screenshots", ROOT / "docs/screenshots", recordings=Path(temp))


def only_this_system(jar: Path) -> None:
    """RocksDB brings its library for every system in one jar; the others would double the size of the download."""
    mine = {"Darwin": "librocksdbjni-osx", "Windows": "librocksdbjni-win"}.get(SYSTEM, "librocksdbjni-linux")
    smaller = jar.with_suffix(".tmp")
    with zipfile.ZipFile(jar) as old, zipfile.ZipFile(smaller, "w", zipfile.ZIP_DEFLATED) as new:
        for entry in old.infolist():
            if not entry.filename.startswith("librocksdbjni-") or entry.filename.startswith(mine):
                new.writestr(entry, old.read(entry))
    smaller.replace(jar)


def package(home: Path, work: Path, version: str) -> Path:
    contents = work / "input"
    shutil.copytree(LIB, contents)
    for jar in contents.glob("rocksdbjni-*.jar"):
        only_this_system(jar)
    (contents / "recordings").mkdir()
    for recording in DATA.glob("*.jsonl*"):
        shutil.copy2(recording, contents / "recordings")
    options = JVM_OPTIONS + [
        "--module-path=" + os.pathsep.join(f"$APPDIR/{name}" for name in javafx_modules()),
        "--add-modules=javafx.controls",
        "-Deditwar.recordings=$APPDIR/recordings",
        "-Deditwar.installed=true",
    ]
    icon = {"Darwin": ICONS / "app.icns", "Windows": ICONS / "app.ico"}.get(SYSTEM, ROOT / "src/main/resources/app.png")
    run(tool(home, "jpackage"),
        "--type", "app-image", "--name", NAME, "--copyright", "MIT License", "--icon", icon,
        "--app-version", "1.0" if SYSTEM == "Darwin" else version,  # jpackage refuses 0.x on macOS; see finish_mac_app
        "--description", "Shows edit wars on Wikipedia as they happen",
        "--input", contents, "--main-jar", "wiki-editwar.jar", "--main-class", "editwar.desktop.Launcher",
        "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files --compress=zip-6",
        "--dest", work,
        *(part for option in options for part in ("--java-options", option)),
        *(("--mac-package-identifier", "editwar.desktop") if SYSTEM == "Darwin" else ()))
    app = work / APP.name
    if SYSTEM == "Darwin":
        finish_mac_app(app, version)
    return app


def finish_mac_app(app: Path, version: str) -> None:
    file = app / "Contents/Info.plist"
    info = plistlib.loads(file.read_bytes())
    info["CFBundleShortVersionString"] = info["CFBundleVersion"] = version
    info["LSAppNapIsDisabled"] = True  # keep receiving edits while the window is hidden behind others
    info.pop("NSMicrophoneUsageDescription", None)
    file.write_bytes(plistlib.dumps(info))
    run("codesign", "--force", "--deep", "--sign", "-", app)


def executable(app: Path) -> Path:
    return {"Darwin": app / "Contents/MacOS" / NAME, "Windows": app / f"{NAME}.exe"}.get(SYSTEM, app / "bin" / NAME)


def pack(app: Path, work: Path) -> Path:
    """One file to download, named after the system it is for."""
    DIST.mkdir(exist_ok=True)
    if SYSTEM == "Darwin":
        file = DIST / f"Edit-War-Radar-macOS-{'Apple-Silicon' if platform.machine() == 'arm64' else 'Intel'}.dmg"
        disk = work / "disk"
        disk.mkdir()
        app.rename(disk / app.name)
        (disk / "Applications").symlink_to("/Applications")
        run("hdiutil", "create", "-quiet", "-ov", "-volname", NAME, "-srcfolder", disk, "-format", "UDZO", file)
        return file
    shutil.copy2(ROOT / "LICENSE", app / "LICENSE.txt")
    return Path(shutil.make_archive(str(DIST / f"Edit-War-Radar-{SYSTEM}"), "zip" if SYSTEM == "Windows" else "gztar",
                                    app.parent, app.name))


def download(home: Path, version: str) -> None:
    with tempfile.TemporaryDirectory(dir=BUILD) as temp:
        work = Path(temp)
        app = package(home, work, version)
        run(executable(app), "--screenshots", work / "check")  # opens the window; fails if anything is missing
        print("Ready:", pack(app, work))


def install_locally(home: Path) -> None:
    with tempfile.TemporaryDirectory(dir=BUILD) as temp:
        app = package(home, Path(temp), VERSION)
        if UNUSABLE_PATH:
            add_staging_launcher(app)
        shutil.rmtree(APP, ignore_errors=True)
        shutil.move(app, APP)
    print("Ready:", APP)


def version_number(text: str) -> str:
    """1.2.3 from a version or a release tag such as v1.2.3."""
    found = re.fullmatch(r"v?(\d+(?:\.\d+){0,2})", text or VERSION)
    if not found:
        raise argparse.ArgumentTypeError(f"{text!r} is not a version such as 1.2.3")
    return found[1]


def add_staging_launcher(app: Path) -> None:
    launcher = app / "Contents/MacOS" / NAME
    build_id = f"{VERSION}-{int((LIB / 'wiki-editwar.jar').stat().st_mtime)}"
    launcher.rename(launcher.with_name(NAME + ".native"))
    launcher.write_text(STAGING_LAUNCHER.format(name=NAME, build_id=build_id))
    launcher.chmod(0o755)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--test", action="store_true")
    parser.add_argument("--window-check", metavar="DIR", type=Path)
    parser.add_argument("--smoke", action="store_true")
    parser.add_argument("--screenshots", action="store_true")
    parser.add_argument("--package", action="store_true")
    parser.add_argument("--download", metavar="VERSION", nargs="?", const="", type=version_number)
    args = parser.parse_args()
    if os.pathsep in str(BUILD):
        parser.error(f"EW_DESKTOP_BUILD must not contain {os.pathsep!r}")

    home = java_home()
    if args.test:
        maven(home, "test")
        if not (args.window_check or args.smoke or args.screenshots or args.package or args.download):
            return
    build(home)
    if args.window_check:
        run_from_source(home, "editwar.desktop.WindowCheck", args.window_check.absolute(),
                        class_path=f"{BUILD / 'test-classes'}{os.pathsep}",
                        options=("--add-opens", "javafx.graphics/javafx.scene=ALL-UNNAMED"))
    if args.smoke:
        run_from_source(home, "editwar.desktop.Launcher", "--smoke")
    if args.screenshots:
        screenshots(home)
    if args.package:
        install_locally(home)
    if args.download:
        download(home, args.download)
    if not (args.window_check or args.smoke or args.screenshots or args.package or args.download):
        run_from_source(home, "editwar.desktop.Launcher")


if __name__ == "__main__":
    main()
