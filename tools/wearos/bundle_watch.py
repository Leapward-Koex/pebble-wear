"""Embed a signed watch APK in its matching unsigned phone APK before alignment and signing."""

import argparse
import hashlib
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ASSET = "assets/watch/pebble-watch.apk"
METADATA = "assets/watch/bundle.properties"


def identity(tools: Path, archive: Path, watch: bool):
    badging = subprocess.check_output(
        [tools / "aapt", "dump", "badging", archive], text=True
    )
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'", badging)
    if not match or match[1] != "org.pebbleos.full":
        raise ValueError(f"Unexpected package in {archive}")
    if ("uses-feature: name='android.hardware.type.watch'" in badging) != watch:
        raise ValueError(f"Incorrect APK form factor in {archive}")
    return match.groups()


def bundle(tools: Path, watch: Path, phone: Path, output: Path, *, allow_older_watch: bool = False):
    if output.resolve() in {watch.resolve(), phone.resolve()}:
        raise ValueError("Choose an output path separate from the input APKs")
    subprocess.run([tools / "apksigner", "verify", watch], check=True)
    watch_version = identity(tools, watch, True)
    phone_version = identity(tools, phone, False)
    older_watch = 0 < int(watch_version[1]) < int(phone_version[1])
    if watch_version != phone_version and not (allow_older_watch and older_watch):
        raise ValueError("The watch and phone versions must match")
    with zipfile.ZipFile(phone) as archive:
        if ASSET in archive.namelist() or METADATA in archive.namelist():
            raise ValueError("Watch APK already bundled")
    length = watch.stat().st_size
    if not 0 < length <= 80 * 1024 * 1024:
        raise ValueError("Invalid watch APK size")
    digest = hashlib.sha256()
    with watch.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    properties = f"versionCode={watch_version[1]}\nlength={length}\nsha256={digest.hexdigest()}\n"
    shutil.copyfile(phone, output)
    with zipfile.ZipFile(output, "a", compression=zipfile.ZIP_STORED) as archive:
        with watch.open("rb") as source, archive.open(ASSET, "w") as destination:
            shutil.copyfileobj(source, destination)
        archive.writestr(METADATA, properties.encode("ascii"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tools", type=Path, required=True, help="Android SDK build-tools directory")
    parser.add_argument("--watch", type=Path, required=True, help="Signed watch APK")
    parser.add_argument("--phone", type=Path, required=True, help="Unsigned phone APK")
    parser.add_argument("--output", type=Path, required=True, help="Phone APK to align and sign")
    parser.add_argument("--allow-older-watch", action="store_true",
                        help="Reuse a signed watch APK with a lower version code for a phone-only release")
    arguments = parser.parse_args()
    bundle(arguments.tools, arguments.watch, arguments.phone, arguments.output,
           allow_older_watch=arguments.allow_older_watch)
