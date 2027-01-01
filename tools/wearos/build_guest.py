#!/usr/bin/env python3
"""Build the patched Cortex-M33 firmware and package it for the Android app."""

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PREVIEW_43_KERNEL = "de8da1ea2a157f3a5da98852b5f1bf59d2c38fd11bd2be774201dccd33319171"
PREVIEW_55_KERNEL = "cb373410e501feaa73780f6796bfab5fce044072243e8ad3732c37bc00d56938"
PREVIEW_63_KERNEL = "035f64f0ddd83c3d4b135dcb3c77847792606d766daad970f70ddfe103423ce9"
PREVIEW_65_KERNEL = "5456d5d8319d7a6fe342840d679fcb69851d1de668aecfec5725dd17f64b2bae"
HEALTH_SYNC_KERNEL = "3f189a0e4f449b86f1e0a9ee9a84b1ca4fe13777b629a6b2fcf9f2c6e001e8bd"
PREVIEW_FLASH = "1ec7f60be669323db5e0a69ca19183116a85cb5fd5ecbb47deb8e29451a1ffc8"
# Only reviewed patches can opt into restoring older flash images.
BACKUP_KERNELS_BY_PATCH = {
    "705b06c039055b571391a1c5262b49298040ac055a4860fcc10aff902b119c3f": [PREVIEW_43_KERNEL],
    "a5d818c85cb97ac43eb5046f1f84d86a4ca8e5838df6149c4cc5e34feefb1c9d": [PREVIEW_43_KERNEL, PREVIEW_55_KERNEL],
    "0d5eedb07bb219f8ca0f46848e6bb78680315c70146a605a8a901e2620e01729": [
        PREVIEW_43_KERNEL, PREVIEW_55_KERNEL, PREVIEW_63_KERNEL,
    ],
    "db22a31c2f5233dbe5a5dd2efdacc8ac58bf2a3a4cafbf887f061fdfda92eced": [
        PREVIEW_43_KERNEL, PREVIEW_55_KERNEL, PREVIEW_63_KERNEL, PREVIEW_65_KERNEL, HEALTH_SYNC_KERNEL,
    ],
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--firmware-source", required=True, type=Path)
    keymap_input = parser.add_mutually_exclusive_group(required=True)
    keymap_input.add_argument("--qemu-source", type=Path)
    keymap_input.add_argument("--keymap", type=Path)
    parser.add_argument("--sdk-root", type=Path, default=os.environ.get("PEBBLEOS_SDK_ROOT"))
    parser.add_argument("--output", type=Path, default=ROOT / "wearos/app/src/main/assets/guest")
    parser.add_argument("--jobs", type=int, default=4)
    args = parser.parse_args()

    firmware = args.firmware_source.resolve()
    sdk = (args.sdk_root or firmware / ".toolchains/sdk").resolve()
    strip = sdk / "arm-none-eabi/bin/arm-none-eabi-strip"
    keymap = (args.keymap or args.qemu_source / "pc-bios/keymaps/en-us").resolve()
    env = os.environ.copy()
    env["PATH"] = str(Path(sys.executable).parent) + os.pathsep + env["PATH"]
    ninja = shutil.which("ninja", path=env["PATH"])
    if not (firmware / "soc/qemu/wear_host.c").is_file():
        parser.error("apply firmware/pebbleos.patch to the pinned PebbleOS checkout first")
    if not strip.is_file():
        parser.error("set PEBBLEOS_SDK_ROOT or --sdk-root to the installed PebbleOS SDK")
    if not keymap.is_file():
        parser.error("provide the QEMU source checkout or an existing en-us keymap")
    if ninja is None:
        parser.error("ninja is required")

    def run(*command):
        subprocess.run([str(arg) for arg in command], cwd=firmware, env=env, check=True)

    # Refuse to stamp a stale checkout with a newer patch fingerprint.
    patch = ROOT / "firmware/pebbleos.patch"
    run("git", "apply", "--reverse", "--check", patch)
    patch_hash = hashlib.sha256(patch.read_bytes()).hexdigest()

    moddable = firmware / "third_party/moddable/moddable"
    if not (moddable / "build/devices/pebble/host/manifest.json").is_file():
        parser.error("initialize the Moddable submodule in the PebbleOS checkout")
    revision = subprocess.check_output(["git", "-C", str(moddable), "rev-parse", "HEAD"], text=True).strip()
    identity = hashlib.sha256(os.fsencode(firmware)).hexdigest()[:12]
    tools = Path(tempfile.gettempdir()) / f"pebble-xs-{identity}-{revision[:12]}"
    manifest_path = tools / "build/devices/pebble/host/manifest.json"
    if not manifest_path.is_file():
        if not tools.exists():
            run("git", "clone", "--shared", "--no-checkout", moddable, tools)
        run("git", "-C", tools, "checkout", "--detach", revision)
    manifest = json.loads(manifest_path.read_text())
    if manifest.get("strip") != []:
        manifest["strip"] = []
        manifest_path.write_text(json.dumps(manifest, indent=2) + "\n")

    build = firmware / "build-android/guest-gabbro"
    run("cmake", "-S", firmware, "-B", build, "-GNinja",
        f"-DCMAKE_MAKE_PROGRAM={ninja}", "-DBOARD=qemu_gabbro",
        f"-DPEBBLEOS_SDK_ROOT={sdk}", f"-DPython3_EXECUTABLE={sys.executable}",
        f"-DPBL_MODDABLE_TOOLS_SOURCE={tools}", "-DCONFIG_WEAR_GUEST=y",
        "-DCONFIG_MODDABLE_XS=y", "-DCONFIG_SPEAKER=y", "-DCONFIG_SPEAKER_ANDROID=y",
        "-DCONFIG_SERVICE_SPEAKER=y", "-DCONFIG_APP_RAM_4X_SEGMENT_SIZE=524288",
        "-DCONFIG_PULSE_EVERYWHERE=n")
    run("cmake", "--build", build, "--target", "all", "qemu_image_spi", "--parallel", args.jobs)

    output = args.output.resolve()
    (output / "keymaps").mkdir(parents=True, exist_ok=True)
    run(strip, "--strip-debug", "-o", output / "pebbleos.elf", build / "pebbleos.elf")
    shutil.copy2(build / "qemu_spi_flash.bin", output / "flash.bin")
    shutil.copy2(keymap, output / "keymaps/en-us")
    files = ["pebbleos.elf", "flash.bin", "keymaps/en-us"]
    hashes = {name: hashlib.sha256((output / name).read_bytes()).hexdigest() for name in files}
    hashes["patchSha256"] = patch_hash
    if patch_hash in BACKUP_KERNELS_BY_PATCH and hashes["flash.bin"] == PREVIEW_FLASH:
        hashes["compatibleBackupKernels"] = BACKUP_KERNELS_BY_PATCH[patch_hash]
    (output / "sha256.json").write_text(json.dumps(hashes, indent=2) + "\n")
    print(f"Packaged PebbleOS guest in {output}")


if __name__ == "__main__":
    main()
