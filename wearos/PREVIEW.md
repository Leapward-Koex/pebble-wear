# Pebble Preview builds

[Pebble Preview](../.github/workflows/preview.yml) runs on pushes to
`battery-optimizations` that change `wearos/`, `tools/wearos/`, the firmware
patch or the workflow itself. A newer push supersedes a running build.
Use **Re-run jobs** on a specific run to repeat it with the same version.

The workflow builds the phone and watch from the same commit in a temporary
checkout. Preview uses `org.pebbleos.full.preview`, ports 12348 and 12349,
and version code 33 plus the workflow run number. The upstream release
workflow stays separate.

## What runs

- Gradle builds both release APKs, runs the phone JVM tests and runs the
  watch motion sampling and diagnostic trial tests on the JVM. It also
  compiles the Android watch tests. Device behaviour still needs a watch.
- The runner checks the package IDs, versions, archive integrity and the
  eight native and firmware files. It uses a disposable signing key to test
  signing, bundling and extracting the watch APK byte for byte.
- The **Summary** tab reports the test counts and cache hits. The
  `preview-unsigned-<run number>` artifact holds the two unsigned APKs and
  `SHA256SUMS.txt` for one day. Anyone with read access can download it.

## Caches

The Gradle cache key uses the build scripts, Gradle properties and wrapper
properties. The workflow separately caches the upstream v0.10.1 watch APK
by SHA-256 and checks the digest even on a hit. Only QEMU, the frame reader
and the PebbleOS guest files come from that APK.

If the native build inputs change, [the build script](../tools/wearos/build_preview.sh)
stops. Rebuild the affected files from source and verify the replacement
package before updating the download URL, package digest and source
fingerprint together.

## Private signing

Verify the downloaded pair with `sha256sum -c SHA256SUMS.txt` in the extracted
artifact directory. Follow [the packaging steps](WATCH_UPDATES.md#packaging)
using a temporary copy of `tools/wearos/bundle_watch.py` with the expected
package changed to `org.pebbleos.full.preview`. Sign the watch first, embed
it in the phone APK, then align and sign the phone APK using the same
Preview key. Keep that key outside GitHub Actions.
