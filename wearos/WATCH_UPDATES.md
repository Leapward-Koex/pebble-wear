# Updating Pebble Full from a paired phone

For a first installation, open **Watch → Install the watch app** on the phone.
Tap **Save watch APK** with the included build number, then use a Wear OS
sideloading app to install the saved file. Open the companion on both devices
and tap **Find my watch** on the phone. The phone and watch must use the same
package and signing certificate.

If you already selected a watch running a build older than 21, open
**Settings → Watch update**. Expand **Manual installation** if needed, then
tap **Save watch APK** and sideload the file once.

1. Install a newer bundled phone APK over the current phone app.
2. On the **Watch** tab, tap **Update available** under **Watch status**. You can also open **Settings → Watch update**. Check the installed and bundled versions and tap **Update watch**. Keep the devices nearby. You can switch to other phone apps during the automatic backup and transfer. Tap the ongoing notification or the in-app progress banner to return. Use **Cancel transfer** to stop.
3. Open the watch app or tap its update notification. If you chose **Later**, open **Wear OS apps → Quick controls → Watch update** on the watch. **Show on watch** on the phone also requests the prompt again.
4. If prompted, allow installations from Pebble Full or Pebble Preview on the watch, then return to the app. Tap **Install update** and confirm in the system installer.
5. The **Watch** tab shows the installed build, available update, Wear OS connection and emulator status. The phone checks for installation for up to two minutes while open. Tap **Check again** on the update page if needed. If the watch firmware does not provide the permission screen or installer, sideload the matching standalone watch APK.

On Android 13 or later, allow notifications when prompted to see progress in
the notification panel. If you decline, the transfer still runs and you can
check progress in the companion. The phone's foreground service stops when
the watch confirms receipt, the transfer fails, or you cancel. If the devices
disconnect or Android stops the app, reopen **Watch update** and tap **Resume
update** or **Update watch**. The watch can resume a matching partial download.

The transfer uses the Wear Data Layer independently of the phone relay. The watch checks the length, SHA-256, package name, watch feature, activity, current signing certificates and strictly increasing version before installation. A successful transfer means the update is waiting for approval. Installation is confirmed by checking the running watch version.

Phone and watch versions can differ after a phone-only release. The update screen compares the installed watch build with the watch APK included in the phone. For example, phone build 25 can carry watch build 24. A watch running build 24 is already up to date, and a watch running build 23 can update to build 24.

## Backup and restore

The phone saves a verified backup before sending an update to a watch that
supports backups. The first upgrade from build 27 cannot do this. On build 28
or later, use **Settings → Backup & restore → Back up now** to take the first
copy. If an automatic backup fails, the update stops. You can retry, or turn
off **Back up before updating** for that watch.

The watch pauses QEMU only for the local copy of its persistent flash.
A backup includes installed Pebble apps, watchfaces, their persistent data,
appearance profiles, gestures, sleep preferences and the **Minimal clock** style.
It excludes live RAM, Android permissions, phone pairing and the separate
Android health history database. Timers or unsaved changes in RAM may be lost.

The phone keeps one manual, one pre-update and one imported copy for each
watch. Each successful save replaces the copy in that slot. To keep more
versions or save a copy before uninstalling, select a backup under **On this
phone** and choose **Export to Files or Drive**.
Drive is available when its document provider is enabled. The .pwb files are
compressed and checksummed but unencrypted. Keep them private and restore
only files you trust.

Choose **Import from Files or Drive** to verify and save a .pwb file on the
phone. Importing leaves the watch unchanged.

Before restoring, save a separate copy of your current state. If you plan to
restore a **Manual backup**, export it first. Then tap **Back up now** to save
the current state and reimport the exported file as **Imported backup**.

Select the backup you want under **On this phone**, choose **Restore to**
followed by your watch name, then verify the file and watch before tapping **Replace and restart**.
This replaces the current flash and settings, then restarts Pebble. A restore
requires a working emulator and compatible Pebble firmware. The battery and
health sync update accepts backups made with the firmware used in Preview 43
or Preview 55 when the flash template matches. Restoring a backup keeps the
installed firmware. Keep the devices together until completion. If the
connection drops during final confirmation, check the watch before retrying.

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
