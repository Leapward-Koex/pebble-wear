# Pebble Preview builds

**[Download Pebble Preview](https://github.com/Leapward-Koex/pebble-wear/releases/download/preview/Pebble-Preview.apk)** from the
[rolling prerelease](https://github.com/Leapward-Koex/pebble-wear/releases/tag/preview).
Install the APK on your phone, then open **Settings → Watch update** to
install the bundled watch app. The download link stays the same across
updates and works without a GitHub account.

[Pebble Preview](../.github/workflows/preview.yml) runs on pushes to any
branch that change `wearos/`, `tools/wearos/`, the firmware patch or the
workflow itself. On `main`, the current run finishes before the next starts.
On other branches, a newer push supersedes a running build on the same branch.
Signing runs only for branch pushes in `Leapward-Koex/pebble-wear`.
Tags, pull request events and branch deletions do not produce updates.
Use **Re-run jobs** on a specific run to repeat it with the same version.

The workflow builds the phone and watch from the same commit in a temporary
checkout. Preview uses `org.pebbleos.full.preview`, ports 12348 and 12349,
and version code 33 plus the workflow run number. All branches share this
sequence. To switch branches on a device, install a newer build from the
target branch. The upstream release workflow stays separate.

## What runs

- Gradle builds both release APKs, runs the phone JVM tests and runs the
  watch pixel scaling, display policy, motion sampling and diagnostic trial tests on the JVM.
  It also compiles the Android watch tests. Device behaviour still needs a watch.
- The build checks the package IDs, versions, archive integrity and the
  eight native and firmware files. A separate runner downloads the unsigned
  pair from the same run and verifies the checksums. It signs the watch,
  embeds it in the phone app, signs the phone, verifies both certificates
  against Preview 33 and checks the embedded watch APK byte for byte.
- The **Summary** tab reports test counts and cache hits. After signing,
  download `Pebble-Preview-<version>-phone.apk` directly from the summary.
  The signed and unsigned Actions artifacts expire after one day and
  require GitHub sign-in.
- Only `main` publishes the signed APK to the `preview` prerelease.
  A separate job with release permissions updates the tag and checks
  that the public download matches the signed artifact byte for byte.
  Re-running an older build leaves newer published versions in place.

## Caches

The Gradle cache key uses the build scripts, Gradle properties and wrapper
properties. The workflow separately caches the upstream v0.10.1 watch APK
by SHA-256 and checks the digest even on a hit. Only QEMU and the frame
reader come from that APK.

The PebbleOS guest has a separate cache keyed by the firmware patch and
build scripts. On a miss, [the guest build](../tools/wearos/build_ci_guest.sh)
applies the patch to the pinned PebbleOS revision and builds it from source.
Preview checks the patch fingerprint and guest file hashes before packaging,
then compares the packaged files against the build output.

If QEMU or frame reader inputs change, [the build script](../tools/wearos/build_preview.sh)
stops. Rebuild the affected files from source and verify the replacement
package before updating the download URL, package digest and source
fingerprint together.

## Configure signing once

1. Under **Settings → Environments**, open or create `preview-signing`.
   In **Deployment branches and tags**, select **Selected branches and tags**
   and add a branch rule for `**/*` with no tag rules. Restrict write access
   to trusted maintainers. Anyone who can push workflow changes to a branch
   in this repository can change how the workflow uses these secrets.
2. Add two **environment secrets**. Use the existing Preview PKCS#12 file
   encoded as Base64 for `PREVIEW_KEYSTORE_BASE64` and its password for
   `PREVIEW_KEYSTORE_PASSWORD`. Keep the private backup. Avoid committing
   these files or using the upstream release secret names.
3. Re-run the latest **Pebble Preview** workflow with **Re-run all jobs**,
   or push a change to a monitored path. No new release or tag is needed.

With an authenticated GitHub CLI, the following commands perform step 2
from the private backup directory without printing either value.

```sh
base64 < Pebble-Preview-signing.p12 | tr -d '\r\n' | gh secret set PREVIEW_KEYSTORE_BASE64 --env preview-signing --repo Leapward-Koex/pebble-wear
gh secret set PREVIEW_KEYSTORE_PASSWORD --env preview-signing --repo Leapward-Koex/pebble-wear < Pebble-Preview-keystore-password.txt
```

Only the signing step receives the secrets. It has no Gradle build or
dependency cache. With both secrets absent the job exercises the same
packaging checks with a disposable key and skips publication. A partial
configuration or an unexpected certificate fails the job.
