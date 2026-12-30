#!/usr/bin/env bash
# Build the same guest on a cache miss for Preview and release APKs.
set -euo pipefail

sdk_archive=pebbleos-sdk-0.1.11-linux-x86_64.tar.gz
curl --fail --silent --show-error --location --retry 3 \
  "https://github.com/coredevices/PebbleOS-SDK/releases/download/v0.1.11/$sdk_archive" \
  --output "$PEBBLE_BUILD/$sdk_archive"
echo "27e605f9a4801866f04a35f7d29a71a3e7ee1ff82e18ac12837b991f69137e45  $PEBBLE_BUILD/$sdk_archive" | sha256sum --check
sdk_bundle="$PEBBLE_BUILD/${sdk_archive%.tar.gz}"
sdk_root="$PEBBLE_BUILD/sdk"
tar -xzf "$PEBBLE_BUILD/$sdk_archive" -C "$PEBBLE_BUILD"
bash "$sdk_bundle/install.sh" --prefix "$sdk_root" --defaults
qemu_revision=$(jq -r .qemu.revision tools/wearos/emulation-sources.json)
curl --fail --silent --show-error --location --retry 3 \
  "https://raw.githubusercontent.com/coredevices/qemu/$qemu_revision/pc-bios/keymaps/en-us" \
  --output "$PEBBLE_BUILD/en-us"
echo "52cf4c523e686078699ed58761c7e1443080305237a5f67a3716832570c5c8e5  $PEBBLE_BUILD/en-us" | sha256sum --check
bash tools/wearos/prepare_firmware.sh "$PEBBLE_BUILD/firmware"
python="$PWD/.venv/bin/python"
(cd "$PEBBLE_BUILD/firmware" && "$python" -m pip install -r requirements.txt)
"$python" tools/wearos/build_guest.py \
  --firmware-source "$PEBBLE_BUILD/firmware" \
  --keymap "$PEBBLE_BUILD/en-us" \
  --sdk-root "$sdk_root"
