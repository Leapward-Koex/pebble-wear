# Always-on display in Pebble Full

On the phone, open **Settings → Watch behavior → Always-on display → Display mode**.
The selected watch stores its own preferences. Install the matching watch APK to
enable these controls. The watch uses Minimal until you choose a different mode.

| Mode | While the screen is dim | Firmware work for the display |
| --- | --- | --- |
| Minimal | A dim clock on black, with an optional date and battery percentage | Android draws the clock without requesting Pebble frames |
| Pebble | The full Pebble image, dimmed and shifted | Requests a fresh image on ambient entry and each minute |
| Off | A black screen | No clock updates or Pebble frame requests |

Minimal follows the watch's locale, time zone and 12/24-hour setting. The date
starts on and the watch battery percentage starts off. When enabled, the battery
reading comes from Android. If the reading is unavailable, the clock omits it.
The clock updates on system minute events and moves slightly to reduce burn-in.
It uses white text without antialiasing on low-bit displays.

Wear OS controls screen power and wrist wake. Enable Always On Display and
Raise wrist to wake on the watch to use both. Off blanks Pebble Full's ambient
view and leaves those system settings unchanged. When Pebble Full becomes
interactive, it restores the [selected appearance](DISPLAY_OPTIONS.md) and frame rate.
If you use Pebble Full as Home, its existing 60-second idle timer also uses the
selected ambient mode while waiting for the system timeout.

## Power and background activity

Minimal and Off can start in ambient mode without booting the emulator. Leaving
the interactive display can still trigger the usual one-time return to the
watch face. Alarm delivery, phone messages and background workers retain their
own execution windows. Leave **Keep apps running with screen off** disabled if
you want the emulator to sleep between events. Enabling that option keeps an
ongoing session running independently of the display mode.

In Pebble mode the watch requests at most one capture per minute during an
ambient session. The guest processes its clock and timers, then acknowledges the
frame request. Frame delivery is capped at 10 fps during a capture. The watch
ends the capture after the image settles or after a 600 ms timeout. When the
device is too hot, the last available image stays on screen. A delayed app may
leave the image out of date. Switching to Minimal or Off cancels any pending
ambient capture.

## Checking a build on a watch

1. Start Pebble Full, choose the face you want and turn on system AOD.
2. In Minimal, lower your wrist for several minutes. Check the time and change
   the date and battery switches from the phone. Raise your wrist and check
   the full face and controls.
3. Switch to Pebble while the screen is dim. Confirm that the face appears
   and updates. Switch to Off and check that the display goes black.
4. With a connected watch, inspect `adb shell dumpsys activity top` while the
   activity is visible. Look for the `aod` mode and `ambientCaptures` counter.
   The counter should remain flat in Minimal and Off. Repeat the same test in
   Pebble mode to confirm captures still work.
