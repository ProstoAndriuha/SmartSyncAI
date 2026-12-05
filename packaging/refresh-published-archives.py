#!/usr/bin/env python3
"""Refresh the existing SmartSync AI desktop packages with the signed-release JAR."""

import argparse
import copy
import hashlib
import io
import os
import plistlib
import re
import shutil
import stat
import tarfile
import tempfile
import zipfile
from pathlib import Path, PurePosixPath
from zlib import crc32


VERSION = "2.0.1"
BUILD = "201"
LINUX = "SmartSyncAI-Linux-x64.tar.gz"
WINDOWS = "SmartSyncAI-Windows-x64.zip"
MACOS = "SmartSyncAI-macOS.zip"


def sha256(file):
    digest = hashlib.sha256()
    for block in iter(lambda: file.read(1024 * 1024), b""):
        digest.update(block)
    return digest.hexdigest()


def main_jar(names, directory):
    candidates = [
        name for name in names
        if PurePosixPath(name).parent == PurePosixPath(directory)
        and PurePosixPath(name).match("SmartSyncAI*.jar")
    ]
    if len(candidates) != 1:
        raise ValueError(f"Expected one SmartSyncAI application JAR in {directory}, found {len(candidates)}")
    return candidates[0]


def launcher_config(data, jar, metadata):
    if PurePosixPath(jar).name.encode("ascii") not in data:
        raise ValueError(f"{metadata} does not reference {jar}")
    version = f"java-options=-Djpackage.app-version={VERSION}".encode("ascii")
    updated, count = re.subn(rb"(?m)^java-options=-Djpackage\.app-version=[^\r\n]+", version, data)
    if count != 1:
        raise ValueError(f"Expected one app version in {metadata}")
    return updated


def macos_plist(data):
    info = plistlib.loads(data)
    if info.get("CFBundleExecutable") != "SmartSyncAI":
        raise ValueError("Unexpected macOS Info.plist")
    if info.get("CFBundleShortVersionString") == VERSION and info.get("CFBundleVersion") == BUILD:
        return data
    info["CFBundleShortVersionString"] = VERSION
    info["CFBundleVersion"] = BUILD
    format = plistlib.FMT_BINARY if data.startswith(b"bplist00") else plistlib.FMT_XML
    return plistlib.dumps(info, fmt=format, sort_keys=False)


def refresh_zip(source, staged, application, directory, metadata):
    with zipfile.ZipFile(source) as original:
        members = original.infolist()
        if len(set(original.namelist())) != len(members):
            raise ValueError(f"{source.name} contains duplicate members")
        jar = main_jar(original.namelist(), directory)
        config = original.read(metadata)
        config = macos_plist(config) if source.name == MACOS else launcher_config(config, jar, metadata)
        replacements = {jar: application, metadata: config}

        with zipfile.ZipFile(staged, "w") as output:
            output.comment = original.comment
            for member in members:
                entry = copy.copy(member)
                if member.filename in replacements:
                    output.writestr(entry, replacements[member.filename])
                else:
                    with original.open(member) as reader, output.open(entry, "w") as writer:
                        shutil.copyfileobj(reader, writer)

        with zipfile.ZipFile(staged) as verified:
            bad_member = verified.testzip()
            if bad_member is not None:
                raise ValueError(f"CRC verification failed for {source.name}: {bad_member}")
            if verified.namelist() != original.namelist() or verified.comment != original.comment:
                raise ValueError(f"Member list or archive comment changed in {source.name}")
            for member in members:
                entry = verified.getinfo(member.filename)
                attributes = ("compress_type", "external_attr", "internal_attr", "date_time", "comment", "extra")
                if any(getattr(member, key) != getattr(entry, key) for key in attributes):
                    raise ValueError(f"ZIP metadata changed for {member.filename}")
                if member.filename in replacements:
                    if verified.read(member.filename) != replacements[member.filename]:
                        raise ValueError(f"Replacement verification failed for {member.filename}")
                elif (entry.CRC, entry.file_size) != (member.CRC, member.file_size):
                    raise ValueError(f"ZIP content changed for {member.filename}")
    return f"ZIP CRC verified for {len(members)} members; application JAR CRC32={crc32(application):08x}"


def regular_member(archive, name):
    member = archive.getmember(name)
    if not member.isfile() or member.issparse():
        raise ValueError(f"Expected a regular tar member at {name}")
    return member


def refresh_tar(source, staged, application):
    directory = "SmartSyncAI/lib/app"
    metadata = f"{directory}/SmartSyncAI.cfg"
    with tarfile.open(source, "r:gz") as original:
        members = original.getmembers()
        names = [member.name for member in members]
        if len(set(names)) != len(names):
            raise ValueError(f"{source.name} contains duplicate members")
        jar = main_jar(names, directory)
        regular_member(original, jar)
        with original.extractfile(regular_member(original, metadata)) as file:
            config = launcher_config(file.read(), jar, metadata)
        replacements = {jar: application, metadata: config}

        with tarfile.open(staged, "w:gz", format=tarfile.PAX_FORMAT, compresslevel=5,
                          pax_headers=original.pax_headers) as output:
            for member in members:
                if member.name in replacements:
                    entry = copy.copy(member)
                    entry.pax_headers = member.pax_headers.copy()
                    payload = replacements[member.name]
                    entry.size = len(payload)
                    if "size" in entry.pax_headers:
                        entry.pax_headers["size"] = str(entry.size)
                    output.addfile(entry, io.BytesIO(payload))
                elif member.isfile():
                    if member.issparse():
                        raise ValueError(f"Cannot preserve sparse tar member {member.name}")
                    with original.extractfile(member) as file:
                        output.addfile(member, file)
                else:
                    output.addfile(member)

        with tarfile.open(staged, "r:gz") as verified:
            if verified.getnames() != names or verified.pax_headers != original.pax_headers:
                raise ValueError(f"Member list or global tar metadata changed in {source.name}")
            for member, entry in zip(members, verified.getmembers()):
                expected_metadata = member.get_info()
                actual_metadata = entry.get_info()
                # The tar writer recalculates the checksum for its header encoding.
                expected_metadata.pop("chksum")
                actual_metadata.pop("chksum")
                expected_pax = member.pax_headers.copy()
                if member.name in replacements:
                    payload = replacements[member.name]
                    expected_metadata["size"] = len(payload)
                    if "size" in expected_pax:
                        expected_pax["size"] = str(len(payload))
                    with verified.extractfile(entry) as file:
                        if file.read() != payload:
                            raise ValueError(f"Replacement verification failed for {member.name}")
                elif member.isfile():
                    with original.extractfile(member) as before, verified.extractfile(entry) as after:
                        if sha256(before) != sha256(after):
                            raise ValueError(f"Tar content changed for {member.name}")
                if actual_metadata != expected_metadata or entry.pax_headers != expected_pax:
                    raise ValueError(f"Tar metadata changed for {member.name}")
    return f"tar verified for {len(members)} members"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path, help="Signed desktop release client-200.jar")
    parser.add_argument("download_root", type=Path, help="Directory containing the three published archives")
    args = parser.parse_args()
    try:
        application = args.jar.read_bytes()
        with zipfile.ZipFile(io.BytesIO(application)) as jar:
            if jar.testzip() or "smartsync/MainKt.class" not in jar.namelist():
                raise ValueError("Input JAR is not a valid SmartSync AI desktop application")
        root = args.download_root.resolve(strict=True)
        with tempfile.TemporaryDirectory(prefix=".smartsync-refresh-", dir=root) as directory:
            stage = Path(directory)
            results = []
            for name in (LINUX, WINDOWS, MACOS):
                original = root / name
                permissions = original.lstat()
                if not stat.S_ISREG(permissions.st_mode):
                    raise ValueError(f"{original} must be a regular archive")
                staged = stage / name
                if name == LINUX:
                    checked = refresh_tar(original, staged, application)
                elif name == WINDOWS:
                    app = "SmartSyncAI/app"
                    checked = refresh_zip(original, staged, application, app, f"{app}/SmartSyncAI.cfg")
                else:
                    contents = "SmartSync AI.app/Contents"
                    checked = refresh_zip(original, staged, application, f"{contents}/app", f"{contents}/Info.plist")
                staged_owner = staged.stat()
                if (permissions.st_uid, permissions.st_gid) != (staged_owner.st_uid, staged_owner.st_gid):
                    os.chown(staged, permissions.st_uid, permissions.st_gid)
                staged.chmod(stat.S_IMODE(permissions.st_mode))
                with staged.open("rb") as file:
                    digest = sha256(file)
                results.append((staged, original, digest))
                print(f"Verified {name}: {checked}", flush=True)
            for staged, original, digest in results:
                os.replace(staged, original)
                print(f"{digest}  {original}", flush=True)
    except (OSError, ValueError, tarfile.TarError, zipfile.BadZipFile, KeyError) as error:
        parser.exit(1, f"Archive refresh failed: {error}\n")


if __name__ == "__main__":
    main()
