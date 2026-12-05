#!/usr/bin/env python3
import argparse
import plistlib
import shutil
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


BASE = Path(__file__).resolve().parent.parent
VERSION = "2.0.0"
BUILD = "200"


def extract(archive, target):
    target.mkdir(parents=True)
    subprocess.run(["bsdtar", "-xf", str(archive), "--strip-components", "1", "-C", str(target)], check=True)


def application(source, destination, platform_runtime):
    destination.mkdir(parents=True)
    for jar in source.glob("*.jar"):
        if not jar.name.startswith("skiko-awt-runtime-"):
            shutil.copy2(jar, destination)
    shutil.copy2(platform_runtime, destination)


def archive(folder, output):
    temporary = output.with_suffix(".tmp")
    try:
        with ZipFile(temporary, "w", compression=ZIP_DEFLATED, compresslevel=5) as zipped:
            for item in sorted(folder.rglob("*")):
                if item.is_file():
                    zipped.write(item, item.relative_to(folder.parent))
        with ZipFile(temporary) as zipped:
            if zipped.testzip() is not None:
                raise ValueError(f"Invalid archive {output.name}")
        temporary.replace(output)
    finally:
        temporary.unlink(missing_ok=True)


def windows(source, inputs, launcher, stage, out):
    bundle = stage / "SmartSyncAI"
    app = bundle / "app"
    application(source, app, next(inputs.glob("skiko-awt-runtime-windows-x64-*.jar")))
    extract(inputs / "windows-x64.zip", bundle / "runtime")
    shutil.copy2(launcher, bundle / "SmartSyncAI.exe")
    main = next(app.glob("SmartSyncAI-*.jar"))
    classpath = [main, *sorted(set(app.glob("*.jar")) - {main})]
    config = ["[Application]", "app.mainclass=smartsync.MainKt"]
    config.extend(f"app.classpath=$APPDIR\\{jar.name}" for jar in classpath)
    config.extend(["", "[JavaOptions]", f"java-options=-Djpackage.app-version={VERSION}",
                   "java-options=-Dcompose.application.configure.swing.globals=true"])
    (app / "SmartSyncAI.cfg").write_bytes(("\r\n".join(config) + "\r\n").encode("ascii"))
    archive(bundle, out / "SmartSyncAI-Windows-x64.zip")


def macos(source, inputs, stage, out):
    bundle = stage / "SmartSync AI.app"
    contents = bundle / "Contents"
    application(source, contents / "app", next(inputs.glob("skiko-awt-runtime-macos-arm64-*.jar")))
    for arch in ("aarch64", "x64"):
        extract(inputs / f"mac-{arch}.tar.gz", contents / f"runtime-{arch}")
    bin_dir = contents / "MacOS"
    bin_dir.mkdir()
    shutil.copy2(BASE / "packaging/macos-launcher", bin_dir / "SmartSyncAI").chmod(0o755)
    with (contents / "Info.plist").open("wb") as config:
        plistlib.dump({
            "CFBundleDevelopmentRegion": "en",
            "CFBundleExecutable": "SmartSyncAI",
            "CFBundleIdentifier": "ai.smartsync.desktop",
            "CFBundleInfoDictionaryVersion": "6.0",
            "CFBundleName": "SmartSync AI",
            "CFBundleDisplayName": "SmartSync AI",
            "CFBundlePackageType": "APPL",
            "CFBundleShortVersionString": VERSION,
            "CFBundleVersion": BUILD,
            "LSMinimumSystemVersion": "13.0",
            "LSArchitecturePriority": ["arm64", "x86_64"],
            "NSHighResolutionCapable": True,
        }, config)
    (contents / "PkgInfo").write_bytes(b"APPL????")
    archive(bundle, out / "SmartSyncAI-macOS.zip")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path, help="Compose Linux distribution's lib/app directory")
    parser.add_argument("inputs", type=Path, help="Temurin Java 21 archives and matching Skiko runtime jars")
    parser.add_argument("windows_launcher", type=Path, help="SmartSyncAI.exe from a Windows jpackage app image")
    args = parser.parse_args()
    output = BASE / "release"
    output.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="smartsync-distributions-") as directory:
        stage = Path(directory)
        windows(args.source.resolve(), args.inputs.resolve(), args.windows_launcher.resolve(), stage, output)
        macos(args.source.resolve(), args.inputs.resolve(), stage, output)


if __name__ == "__main__":
    main()
