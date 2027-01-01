# Install and use Pebble Wear

Download the matching watch and phone APKs from the [latest release](https://github.com/sidevesh/pebble-wear/releases/latest), or [build both from source](../docs/BUILD.md). The watch runs on supported ARM Wear OS devices based on Android 11 or later. The companion requires Android 9 or later, and Shizuku setup uses Android 11 or later.

If you have a bundled phone APK, including a [Pebble Preview build](PREVIEW.md),
install it on the phone first. Open **Watch → Install the watch app** to save
the matching watch APK. See [watch installation and updates](WATCH_UPDATES.md).

If you use a computer to install the apps, enable wireless debugging on the watch and USB or wireless debugging on the phone. Connect both devices with ADB and run these commands from the download folder. Get each serial from `adb devices`. For a local build, substitute the APK paths shown in the build guide.

```sh
adb -s WATCH_SERIAL install -r pebble-wear-watch.apk
adb -s PHONE_SERIAL install -r pebble-wear-phone.apk
```

Release APKs share a dedicated signing key. Switching from a development APK signed with a different key requires reinstalling the app on each device. Reinstalling clears local app data.

## On the watch

Open **Pebble Full** or **Pebble Preview**, depending on the build you installed. On watches with a **Default Home app** picker, you can make it your Home app.

The first time you open Pebble, **Face controls** shows the gestures for
your current control mode. Tap **Got it** to dismiss the guide or **More**
to see the full list. You can reopen it in **Quick controls → Gesture guide**.
If you previously hid the guide, it stays hidden.

Choose **Continue** on **Daily steps** to give Pebble access to physical
activity, or **Not now** to skip it. To review this later, open
**Quick controls → Watch access**. Tap **Steps** to manage activity access.
For heart rate, grant sensor access first. Then allow background readings if
the watch asks for a second permission.

With virtual buttons enabled, tap the bottom edge to show or hide them.
The left arrow goes back. The three right buttons are Up, Select and Down.
You can also turn the bezel or crown to scroll and press **Back** to go back.

**Briefly hold the centre of the watch face** to open the Pebble menu in either control mode. Build 31 normally recognises the hold 300 ms after you first touch the screen. It uses a shorter system delay if set and keeps extended touch-and-hold delays above 500 ms. The watch gives one system haptic when the menu shortcut fires if touch vibration is enabled. You can lift your finger without selecting an item.

Dragging or adding another finger cancels the hold. The watch checks the foreground app through its local guest console after launches. If it cannot identify the foreground, the shortcut remains available in the central half of the display diameter, including inside an unidentified app.

When Wear OS forwards the physical Back key, Pebble receives the press and release separately. Hold Back on the face to run the Pebble Quick Launch shortcut. This defaults to **Toggle Quiet Time** and can be reassigned. A system Back action without key timing can only produce a single tap. If your watch reserves a long press, use the two-finger shortcut in Touch only or hold the on-screen left arrow with virtual buttons enabled.

### Wear OS apps

Swipe up from the bottom centre with virtual buttons, or swipe up with two
fingers in **Touch only** if you use the default gestures. The launcher opens
a three-column grid by default. Scroll with a finger, crown or bezel.

- Tap the sliders at the top of the grid or list for **Quick controls**.
  On supported Samsung watches, tap the circles next to the sliders for
  **Recent apps**. Holding the circles also opens **Quick controls**.
- Hold an app icon to pin or unpin it. A pin marks favourites. The
  grid keeps your existing Pebble pins and adds new ones in the order you pin
  them. The complete alphabetical grid stays below the featured area.
- The first six featured positions fill with pins, then apps you often launch
  here. If you pin more than six apps, all pins remain visible. An unpinned app
  may still be suggested. New installations start learning after the first
  successful launch. The watch stores scores locally and gives more weight to
  recent launches. It does not import Samsung’s history, folders or app order.
- On the phone, open **Watch → Controls & launcher**. Under **Wear OS apps**,
  choose **List** to return to the labelled list. With **Grid** selected, turn
  off **Show frequently used apps** to keep only pins above the full grid. Both choices pause learning.
  Backups include these settings. Pins and launch scores stay on the watch.

In **Quick controls**, choose **Back shortcut** to run your Pebble shortcut
from a watch face. You can also review watch permissions, open a pending
update, replay the gesture guide or reset suggestions while keeping your pins.
**Restart Pebble** asks for confirmation before starting without the last
app and its background worker.

If Pebble stops repeatedly, tap **Recovery → Safe restart** on the watch.
The restart keeps your installed faces, apps and settings.

### Touch only

With Pebble Full build 22 or newer on both devices, open **Watch → Controls & launcher → Touch only** on the phone. The watch saves this setting. It starts off to preserve controls for button-based apps and watches with a crown.

| Input | Touch only enabled |
| --- | --- |
| One finger, including the edges and bottom | PebbleOS receives the tap, drag or swipe. |
| Two fingers swiping up | Opens **Wear OS apps** by default. |
| Two fingers swiping down on a watchface | Holds Pebble Back by default, usually toggling Quiet Time. |
| Short press of Back | Goes back in Pebble. |
| Short press of Home | Goes back if the watch forwards the button or relaunches Pebble Full as Home while it is already active. |
| Crown or touch bezel | Ignored in the Pebble display. |

On build 27 or newer, select **Touch only** to see **Two-finger gestures**. Tap **Swipe up** or **Swipe down** to assign a shortcut. Choose the Wear OS app list, Pebble menu, a hold of any Pebble button or no action. Pebble actions require a recognised watchface. The app list also opens inside Pebble apps. Keep it assigned to one swipe if you want access to **Quick controls** in Touch only.

The virtual buttons and their touch targets disappear. To use a Pebble app that needs Up, Select or Down, select **Virtual buttons** on the phone. Wear OS can reserve hardware shortcuts, including Home.

## On the phone

1. Pair the phone and watch in Wear OS. Open the companion on both devices.
2. On the phone’s **Watch** tab, tap **Find my watch**. Choose your watch if several appear, then tap **Turn on connection**.
3. Follow the [official app setup](MOBILE_SETUP.md) to install Pebble watchfaces and apps. You can add the watch with **Connect with Shizuku** or **Use a computer**.

For bundled Pebble Full builds, see [installing or updating the watch from the phone](WATCH_UPDATES.md).

For optional health history, choose **Health → Allow health access**. Grant the Health Connect permissions you want, then choose one source if prompted. Use **Health → Data & privacy** to review access or clear shared data. See [which health data is shared](HEALTH_MAPPING.md).

To review watch permissions, choose **Settings → Permissions & recovery → Review on watch**. The default mode returns to the watch face and parks PebbleOS during sleep. In **Settings → Battery**, use **Keep selected apps running** for individual timers or **Keep all apps running** for a continuous session. See [sleep and timers](SESSION_EXECUTION.md).

## Notifications

After updating both apps, open **Watch → Notifications** in the phone companion.
**PebbleOS only** is the default. To get one watch alert for each message, start with one app.

| Delivery | Pebble open or showing its AOD | Pebble hidden or screen off |
| --- | --- | --- |
| PebbleOS only | PebbleOS | PebbleOS, with optional wrist raise |
| Hybrid | PebbleOS | A watch-only Wear OS card from Pebble |
| Wear OS only | Normal watch mirroring | Normal watch mirroring |

For **PebbleOS only** or **Hybrid**, keep the Pebble connection active. In Hybrid, first allow
notifications for Pebble on the watch. Leave Pebble for the Wear OS watch face and tap **Send demo
notification** on the phone to check the **Hybrid messages** channel. If the channel or permission
is blocked, the bridge sends real messages to PebbleOS quietly instead.

1. Leave its phone notifications on. Enable forwarding for that app in the official Pebble app.
2. Turn off mirroring for the same app once, using the [Galaxy Watch7 helper](#galaxy-watch7-mirroring-with-shizuku-experimental)
   or **Galaxy Wearable → Watch settings → Notifications → App notifications**
   or **Google Pixel Watch → Notifications**. Menu names vary. A separate app installed on the watch
   may also have its own notification settings.
3. Tap **Send demo notification** with Pebble open on the watch. With the Pebble connection active
   and **Vibration** set to **PebbleOS**, try again when the always-on display dims. Keep your
   wrist down and check for one buzz, the Pebble card, then a return to the dim display after
   the watch's screen timeout.
4. Send a real message through your chosen app to confirm that only one alert appears. The demo
   tests the watch route and skips app exceptions. It cannot verify another app’s forwarding or mirroring.

In **Hybrid**, the watch chooses the destination when a message arrives. Test a real message
with Pebble open, in AOD and outside Pebble. The local Wear OS card shows the message text.
It has no original app actions or quick replies. Swiping it away leaves the phone alert alone.
Both modes need forwarding and a working connection even when the Pebble screen is hidden.
Independent mirroring can still put a second card on top of Pebble.

When switching to **Wear OS only**, the Galaxy Watch7 helper automatically restores the
mirroring switches it previously turned off. If you turned off mirroring yourself, turn it
back on for any apps you want. The bridge skips recognised Pebble notifications.
The Wear OS demo uses a local test channel.

To keep individual apps on Wear OS, disable their forwarding in the official Pebble app and leave their
mirroring on. If a sender includes an explicit app name, you can also select it in **Wear OS only for
selected apps**. This picker appears for recent names or saved exceptions. The official Android app
usually omits the name. The bridge never guesses it from message text.

- **Show on wrist raise** holds up to 12 alerts for about a minute when the screen is off.
  Raising your wrist into Pebble releases them without a second buzz. Older alerts go to PebbleOS
  quietly when the timer can run or the queue fills. Disconnecting discards pending alerts.
  In [Pebble’s always-on display](ALWAYS_ON_OPTIONS.md#notifications), PebbleOS alerts can wake
  the screen immediately even with this setting on.
- **Vibration** lets PebbleOS handle the usual buzz or uses a **Wear OS** pulse directly.
  Held alerts and AOD alerts use a watch pulse on arrival with either setting. No mirroring
  is needed. This pulse can happen during Pebble Quiet Time. Use Do Not Disturb on the
  watch to silence it. **Off** also silences local Hybrid cards.
- **Respect Do Not Disturb** skips new Pebble alerts while the watch reports Do Not Disturb.
  **Follow phone dismissals** forwards withdrawals sent by the official app. Disabling it
  leaves the watch’s own Dismiss action and full history clears unchanged.

The companion does not request notification-listener access. It removes only its own Hybrid cards.
Wear OS controls other apps’ native alerts. Calls, alarms and other Pebble traffic keep their existing paths.

### Galaxy Watch7 mirroring with Shizuku (experimental)

This optional phone helper uses the English menus in Galaxy Wearable and Galaxy Watch7 Manager.
It works on the **active watch in Galaxy Wearable**. Check that the Watch7 is selected there
before every run. Keep phone notifications and official Pebble forwarding enabled.
Leave mirroring on for Wear OS only delivery and per-app exceptions.

1. On Android 11 or newer, start Shizuku 13 or later with wireless debugging on the phone.
   This feature requires shell mode and refuses root mode. It is separate from watch registration.
2. In **Watch → Notifications**, switch to **PebbleOS only** or **Hybrid**.
   Once the watch saves the change, the phone opens the helper. If the mode is already
   selected, open **Galaxy Watch7 mirroring** on that page. Leave **Phone connection** on.
   For Hybrid, update both apps and enable watch notifications before switching.
3. Allow Shizuku access if prompted. Choose the apps that already forward to Pebble.
   Review their names and packages under **Turn off mirroring**. To reuse this list, check
   **Automatically turn off mirroring for this list in PebbleOS only and Hybrid**.
   Tap **Start**. You can use **Check switches** separately for a read-only check.
4. Keep your phone unlocked. The helper opens Galaxy Wearable and looks for **Watch settings
   → Notifications → App notifications**. Open this page yourself if it pauses. Return to the
   companion to see which switches changed and send a real message to test.
5. Switching to **Wear OS only** automatically restores switches the helper verified it turned off
   on this watch. Apps already off before setup stay off. If Shizuku was unavailable, reconnect
   it and choose **Restore mirroring**. **Forget automatic selection** clears the list used to
   turn off mirroring. It preserves the record of changes needed for restoration.

With Shizuku running and authorised, each switch to **PebbleOS only** or **Hybrid** runs the
helper once for the same saved list on that watch. Opening settings, reselecting the current
mode, raising your wrist and entering AOD do not run it. If an app changed or became a Wear OS
exception, review your selection. Restoring mirroring keeps the saved list for the next switch.

Select up to eight apps at a time. Automatic restoration checks verified changes from all previous
selections in one pass. Each run takes up to a minute. Leaving Galaxy Wearable stops the run
when the helper sees another app. For best results, start at the top of the full app list with
search closed. Different layouts, ambiguous names, device policies or Samsung updates can prevent
automation. You can always manage the same switches manually. You can stop Shizuku after setup.

The helper reads visible Samsung controls through a temporary shell UI automation session.
It acts only on recognised links, app lists and switches. It does not request notification access
or store screenshots. Verified changes are remembered on this phone for the selected watch.
It cannot automatically detect later changes to Pebble forwarding or which watch Samsung has active.

## Adaptive motion

In **Settings → Battery**, **Adaptive motion** is on by default from build 33.
When a Pebble app only requests shake or double-tap gestures, the watch detects them locally and forwards each
gesture immediately. It also sends about two samples per second to keep
the last reading available to PebbleOS. Apps that request a raw stream or
an on-demand reading still receive full-rate samples for those requests.

If a watchface responds slowly to movement, turn **Adaptive motion** off
to send every reading again. The change takes effect on the connected
watch without restarting Pebble.

## Get a crash report from the phone

Install matching builds with crash reporting on both devices. Once you've selected your paired watch, you can retrieve reports without a computer, ADB, Shizuku or the official Pebble app.

1. After PebbleOS crashes, open **Settings → Crash reports** in the companion on the phone. The newest report appears first. Use **Refresh reports** to check again.
2. Tap a report to review it. If the watch froze or an app closed without a report, tap **Get current log** before restarting Pebble Full. This reads the running session without replacing any saved reports.
3. Tap **Save text file** to attach the file to a bug report, or **Share text** to choose a recipient. Include what you were doing just before the failure.

The watch keeps the last three detected firmware failures and app faults in private storage. Reports include the time, build, watch model, failure reason and up to 16 KiB of recent PebbleOS and emulator output. They may contain private text such as song titles or notifications. Review before sharing. **Clear reports on watch** removes the saved reports from the watch. Any files you saved separately remain on your phone.

These are diagnostic logs. They don't contain a full memory dump. Crashes before installation and simultaneous loss of both watch app processes may leave no report.

## Battery diagnostics

### Everyday use

Open **Settings → Battery diagnostics** on the phone after using the watch
normally. Under **Usage**, tap **Refresh usage** to get a new reading. The hourly estimate
needs at least 30 minutes of observed time off the charger and includes
everything running on the watch. Short windows are sensitive to rounding
because Wear OS reports whole battery percentages.

**Usage breakdown** shows time in each display mode, QEMU running and parked
time, confirmed resumes by trigger and the average time for an interactive
resume from parked. Frame rate counts distinct frames drawn during active
use, including time spent on static screens. **Copy** saves the report to the
clipboard. **Reset** starts a new measurement on the watch and keeps timed
tests on the phone.

The watch uses existing display, battery and emulator events, without a
polling timer or a wake lock. Counters survive restarts at the last saved
reading. Time between that reading and the next session is left out.

### Automatic motion test

With build 32 or later on both devices, open the Pebble watchface you want
to measure. On the phone, open **Settings → Battery diagnostics → Tests**.
Tap **Start A/B/C motion test**. Leave the phone on this page and keep the watch face
up and still for about a minute. The watch requests that the screen stay
awake and times three 15-second intervals, with a short pause between them.

| Phase | Watch app accelerometer | Motion sent to PebbleOS |
| --- | --- | --- |
| A | Normal sampling and gesture detection | Uses the current Adaptive motion setting |
| B | Normal sampling and gesture detection | No |
| C | Sampling paused | No |

The watch automatically restores motion input and its previous screen policy
on completion, cancellation, leaving the face or a connection timeout. If
the phone disappears, the watch stops the test after 13 seconds without a
status request. No motion settings are saved.

To compare forwarding modes, run the test once with **Adaptive motion**
on and once with it off. Under **Results**, choose **Compare with another test**
and compare phase A across the two reports. Changing the setting during a test cancels it.

**View report → Copy report** includes all three phases. A → B shows the CPU change when
forwarding stops. B → C shows the additional change when sampling stops.
Check the callback and forwarded sample counts before interpreting either
change. The Android figure covers the watch app and its firmware service.
QEMU runs in a separate process. Each percentage uses one CPU core as 100%.
These short measurements cannot predict hours of battery life.

### Single timed tests

With build 26 or later on both devices, open the Pebble face on your watch.
On the phone, open **Settings → Battery diagnostics → Tests**. Under
**Test duration**, choose 10, 30 or 60 seconds and tap **Start timed test**. Leave the watch awake and the phone on the
test screen. Run once with the watchface untouched, then again while scrolling
through menus. Build 27 saves the last ten successful reports per watch on the
phone. Under **Results**, use **Saved tests** to select a run and **Compare
with another test** to select a second run. Open **View comparison** to see
both reports side by side. Tap **Copy both** to put them on the clipboard.
Cancelling a new test or losing the watch connection leaves earlier reports intact.

The phone reads watch counters at the start and end. It does not wake a parked
emulator, hold a watch wake lock or request updates throughout the test.
The elapsed interval comes from the watch and includes transport delays.

| Reading | Interpretation |
| --- | --- |
| QEMU CPU | The emulator process's user and kernel CPU time divided by elapsed time. One fully occupied core is 100%. This excludes Android rendering and display power. |
| PebbleOS running and waiting | Guest execution and wait-for-interrupt time from the guest console. These percentages describe the virtual CPU while running. A guest analytics reset may leave them unavailable. |
| Translation cache flushes | Number of full QEMU translation block cache flushes during the test. |
| Frames | Guest refresh notifications, frames delivered to the Android UI and distinct frame versions drawn by the watch app. Repeats and frame pacing can separate these counts. |
| Emulator traffic | Packets and bytes in each direction on the private UART3 bridge, including headers. Motion counts accelerometer messages. |
| Watch conditions | Battery level, charging, power saver, thermal status, display mode and continuous session at the endpoints. |

Check the running duration and pause count before comparing runs. If the watch
sleeps, the host CPU percentage and rates include that time. Optional readings
can be unavailable on some devices. A short sample cannot predict battery life.
The report contains aggregate measurements and settings, without log contents,
raw motion data or device identifiers.
