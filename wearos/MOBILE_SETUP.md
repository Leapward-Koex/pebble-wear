# Connect the official Pebble app

## From your phone with Shizuku

Before starting, pair your watch with the phone in Wear OS. Install the official
**Pebble** app on the phone and finish its welcome screens.

1. Open the companion on both devices. On the phone’s **Watch** tab, tap **Find my watch**.
   Choose your watch if several appear.
2. Tap **Turn on connection**. Keep the watch nearby with the companion open.
3. If Shizuku isn’t running, use **Get Shizuku** or **Open Shizuku** on the phone.
   Start Shizuku 13 or later, then return to the companion. On Android 11 or later,
   you can use [Wireless debugging](https://shizuku.rikka.app/guide/setup/#start-via-wireless-debugging).
4. Tap **Connect with Shizuku** and approve access if prompted. Once the request
   is sent, tap **Open Pebble** and select the new **QEMU 1** or **Pebble Wear**
   entry under **Devices**. If several entries have the same name, select the
   new one and use **Rename** to distinguish it.

Return to the companion. **Connected to** followed by your watch name means
the watch has responded through the phone connection. Tap **Done** to return
to the **Watch** tab. Shizuku is only used to add the entry. You can stop it
after setup.

## If setup stalls

On the **Watch** tab, tap **Continue setup** or **Reconnect Pebble**. You can
also open **Settings → Pebble app**. Your existing watch selection is saved.

- If access is blocked, allow the phone companion under **Authorized applications**
  in Shizuku. Return to setup and tap **Check Shizuku again** if needed.
- If the watch is already in **Devices**, select it there. If it still doesn't
  respond, open the companion on the watch and tap **Repair connection** on
  the phone. This checks the watch and retries the phone connection without
  sending another registration.
- If the entry is missing, tap **Watch missing from Devices?** to see ways
  to add it again.

## From a computer

On the **Add your watch to Pebble** screen, tap **Use a computer**. Enable USB
debugging on the phone and connect it to a computer with Android Platform Tools.
Allow debugging when prompted. Use **Copy setup command** and run that exact
command against the phone from the computer. Test builds can use a different port.
The test-bundle installer’s `--configure-pebble` option runs the same registration.

In the official Pebble app, select the virtual watch under **Devices**. Return
to the companion and tap **I’ve run the command** if the computer setup page is
still open. Once the watch connects, you can turn USB debugging off.

## Optional upstream integration

`mobile-setup.patch` adds a confirmation screen and the default name **Pebble Wear**
to the Pebble phone app. The companion offers **Connect in Pebble** when that
screen is present and the companion uses its supported port. After
confirmation, the screen requests a connection to `127.0.0.1:12344`. The patch
also recognizes that connection when it is registered through Shizuku or ADB
with the `pebble_wear` flag. The endpoint and any nickname you set stay the same.
The stock app labels the same endpoint **QEMU 1**.

Apply it against a Pebble mobile checkout:

```sh
git -C /path/to/mobileapp apply --check /absolute/path/to/mobile-setup.patch
git -C /path/to/mobileapp apply /absolute/path/to/mobile-setup.patch
```

Build the mobile app with its own signing and configuration instructions.

## How the watch connects

The official app's `QemuSetupReceiver` requires `android.permission.DUMP`.
Shizuku and computer-based ADB both send this shell-protected receiver a
registration request for the phone's loopback address. Pebble's
`QemuTransport` connects to the phone bridge there. The bridge forwards
Pebble protocol traffic over the existing Wear OS pairing. Once the request
has been delivered, the watch still needs to be reachable to complete the
connection. Keep Pebble open on the watch during first setup.

The Shizuku setup was checked on Android emulators with an upstream Pebble
debug build and a running PebbleOS guest. The lab used temporary TCP forwarding.
The official Pebble app also completed its handshake over Wear Data Layer on a
paired Galaxy S23 Ultra and Galaxy Watch 4 Classic.
