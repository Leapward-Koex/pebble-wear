# Always-on display in Pebble Full

On the phone, open **Watch → Display** and scroll to **Always-on display**.
The selected watch stores its own preferences. Install the matching watch APK to
enable these controls. The watch uses **Minimal clock** until you choose a different mode.

| Mode | While the screen is dim | Firmware work for the display |
| --- | --- | --- |
| Minimal clock | A customisable clock on black, with optional date, battery and second time zone | Android draws the clock without requesting Pebble frames |
| Dimmed face | The full Pebble image with reduced pixel intensity | Requests a fresh image on ambient entry and each minute |
| Blank | A black screen | No clock updates or Pebble frame requests |

## Customising Minimal

Choose **Minimal clock → Customise clock** on the phone. Tap a layout or colour
to preview it, then choose a font. Tap **Monochrome** or the preview to simulate
a low-bit display. Tap **Show colour** to switch back. The preview
uses phone time and a sample battery level of 78%. Choose **Apply** to save all
changes to the selected watch. **Restore defaults** returns the preview to the
original white Classic clock with light digits and the day and date below.
On older watch builds, the phone still offers the date and battery switches.

| Setting | Choices |
| --- | --- |
| Layout | Classic, Compact, Split (details above and below) or Stacked (hours above minutes) |
| Font | Light, Medium, Mono, Serif or Pixel |
| Colour | White, Mist, Mint, Ice, Amber or Coral |
| Date | Off, day and date, month and day, day of the week or numeric date |
| Watch battery | Off by default. Uses the Android battery percentage when available |
| Second time zone | Off by default. Search for a city or choose UTC |

The minimal clock follows the watch's locale, time zone and 12/24-hour setting. The
second clock follows the selected location's daylight saving rules. Both
clocks and the battery reading use the same system minute events. Changing
the date, time, locale or time zone also refreshes the display. The extra
details add no alarms, background work or firmware captures.

Low-bit displays use white text without antialiasing regardless of the
selected colour. When Wear OS reports system burn-in protection, all layouts let the system
move the content and leave at least ten pixels around the edge. Otherwise,
Pebble Full shifts the content slightly each minute.

Wear OS controls brightness, screen timeout, wrist wake and touch wake. On a
Galaxy Watch, open **Settings → Display** on the watch. Choosing **Blank** in
the companion hides Pebble Full’s ambient view and leaves system settings unchanged. The 60-second idle timer
can return the guest to its watch face but no longer dims or blanks the panel.
Wear OS can still switch away from a foreground app under its own timeout policy.

## Notifications

With [PebbleOS only or Hybrid delivery](SETUP.md#notifications), a new alert while Pebble is open in
always-on mode goes straight to PebbleOS, even with **Show on wrist raise** enabled.
Pebble asks Wear OS to wake the display and, with vibration enabled,
buzz once on arrival. The card itself is muted to avoid a second buzz. Pebble skips
the wake and buzz if the phone marks the alert silent or the watch is in Do Not Disturb.

Wear OS decides whether to wake the screen. Leave the watch untouched and the usual
screen timeout returns it to your selected always-on display. Pebble closes the popup
without dismissing the message on your phone. If you interact with it, PebbleOS
keeps control of the popup. **Dimmed face** shows the clock while a message is still
on screen so the dim snapshot does not retain the text.

## Raising your wrist

The panel, Android's interactive state and Wear OS ambient callbacks can
change in different orders. When the panel and power state both indicate
that the watch is awake, Pebble Full restores the face immediately.

After an ambient exit or screen-on signal, the app allows 100 ms for the
readings to agree. If one still lags, it can restore the face with the
panel on, or with the panel in doze and Android reporting interactive.
An off or suspended panel stays inactive. Returning to the foreground
also prompts a check, but cannot trigger this fallback on its own.

A wake based on only one reading is provisional. If the app saw the watch
dozing in AOD before the panel or power reading changed, it uses the watch's
screen timeout for this fallback (15 seconds if unavailable, bounded to
2–60 seconds). Other wake signals still expire after two seconds. Repeated
signals do not extend the deadline. If the readings still disagree at the
deadline, the app returns to ambient or hidden mode. A delayed check after
suspend uses the same elapsed time limit.

Wear OS can send a late ambient entry after the face has already returned.
Pebble Full keeps the face visible while it checks for doze over a 300 ms
grace period. A new drop in panel or power state takes effect immediately.
If the readings remain split after an AOD raise, a subsequent Wear OS
ambient update after the grace period confirms sleep unless a new wake
has arrived. If the app starts in ambient mode, it shows the clock while
the readings settle.

Conflicting signals trigger up to five UI thread checks over 1.89 seconds.
Progress toward waking restarts the checks. They stop
when the transition settles or the activity pauses. A provisional wake
replaces the remaining checks with the single expiry check. The existing
minute tick also checks for a missed wake or screen-off transition before
requesting an interactive clock update. This adds no alarms or wake locks.
The app redraws the latest complete frame on wake even if the watch face
has not changed, then resumes the [selected appearance](DISPLAY_OPTIONS.md)
and frame rate. If the guest is ready before its first frame arrives,
the clock fills the gap.

## Power and background activity

**Minimal clock** and **Blank** can start in ambient mode without booting the emulator. Leaving
the interactive display can still trigger the usual one-time return to the
watch face. Alarm delivery, phone messages and background workers retain their
own execution windows. In **Settings → Battery** on the phone, leave **Keep all
apps running** off and **Keep selected apps running** empty to let the emulator
sleep between events. Continuous sessions run independently of the display mode.

With **Dimmed face**, the watch requests one capture on entry, on each new minute
and when the system clock or locale changes. The guest processes its clock and timers, then acknowledges the
frame request. Frame delivery is capped at 10 fps during a capture. The watch
ends the capture after the image settles or after a 600 ms timeout. When the
device is too hot, the last available image stays on screen. A delayed app may
leave the image out of date. Switching to **Minimal clock** or **Blank** cancels any pending
ambient capture.

## Checking a build on a watch

1. Start Pebble Full, choose the face you want and turn on system AOD.
2. With **Minimal clock** selected, lower your wrist for several minutes. Check the time and change
   the layout, date and battery from the phone. Try a second time zone and
   check that both clocks advance together. Raise your wrist without
   touching the watch. Hold your wrist up for at least five seconds.
   Check that the clock never replaces the face while the screen stays
   bright. Lower your wrist and check that the clock returns as the screen
   dims. Repeat using touch to wake and with a static watch face.
   Check that the face returns in each case and follows the watch's brightness
   settings under indoor and outdoor lighting.
3. Switch to **Dimmed face** while the screen is dim. Confirm that the face appears
   and updates. Raise your wrist without touching the watch and check that
   the face returns to normal brightness. In both clock modes, try
   raising just after dimming and again after several minutes. Lower your
   wrist each time and check that the selected ambient view returns.
   Switch to **Blank** and check that the display goes black.
4. Set a system timeout longer than 60 seconds if supported. Leave the watch
   awake on the launcher for over a minute. The display should stay interactive
   until the system changes state. Repeat with system AOD disabled.
5. With a connected watch, inspect `adb shell dumpsys activity top` while the
   activity is visible. Look for the `aod` mode and `ambientCaptures` counter.
   The counter should remain flat in **Minimal clock** and **Blank**. Repeat the same test
   with **Dimmed face** to confirm captures still work. The `Pebble display` line
   includes panel state, interactive status and frame generation.

See [Wear OS ambient guidance](https://developer.android.com/training/wearables/always-on)
and [Samsung display settings](https://www.samsung.com/us/support/answer/ANS10002901/).
