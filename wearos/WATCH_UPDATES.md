# Updating Pebble Full from a paired phone

Install the watch APK manually once on a watch running a build older than 21. Open Pebble Full on both devices and select the watch in the phone app. The phone and watch must use the same package and signing certificate.

1. Install a newer bundled phone APK over the current phone app.
2. Open **Settings → Watch update**. Check the installed and bundled versions and tap **Update watch**. Keep the devices nearby and the app open. If interrupted, retry to resume.
3. Open Pebble Full on the watch or tap its update notification. **Show on watch** requests the prompt again.
4. If prompted, allow installations from Pebble Full on the watch, then return to the app. Tap **Install update** and confirm in the system installer.
5. Tap **Refresh** on the phone to check the installed build. If the watch firmware does not provide the permission screen or installer, sideload the matching standalone watch APK.

The transfer uses the Wear Data Layer independently of the phone relay. The watch checks the length, SHA-256, package name, watch feature, activity, current signing certificates and strictly increasing version before installation. A successful transfer means the update is waiting for approval. Installation is confirmed by checking the running watch version.

Phone and watch versions can differ after a phone-only release. The update screen compares the installed watch build with the watch APK included in the phone. For example, phone build 25 can carry watch build 24. A watch running build 24 is already up to date, and a watch running build 23 can update to build 24.

## Packaging

Build both release variants with the same version name and increasing version code. Align and sign the watch APK first. Run this from the repository root before aligning and signing the phone APK.

```sh
python3 tools/wearos/bundle_watch.py \
  --tools "$ANDROID_HOME/build-tools/36.0.0" \
  --watch signed/pebble-wear-watch.apk \
  --phone unsigned/phone.apk \
  --output phone-bundled.apk
```

Align and sign the resulting phone APK using the watch signing key. Verify both signatures with `apksigner verify --print-certs`. The release workflow handles this packaging step. Plain Gradle builds without this step can check the installed version but cannot send an APK.

For a phone-only release, build only `:phone:assembleRelease`. Supply the previously signed watch APK with `--watch` and add `--allow-older-watch` to the packaging command above. This permits a lower watch version code while keeping the package and device checks. The default still requires identical versions. Sign the phone with the same key as the reused watch APK.
