# Install and use Pebble Wear

Download the matching watch and phone APKs from the [latest release](https://github.com/sidevesh/pebble-wear/releases/latest), or [build both from source](../docs/BUILD.md). The watch runs on supported ARM Wear OS devices based on Android 11 or later. The companion requires Android 9 or later, and Shizuku setup uses Android 11 or later.

If you use a computer to install the apps, enable wireless debugging on the watch and USB or wireless debugging on the phone. Connect both devices with ADB and run these commands from the download folder. Get each serial from `adb devices`. For a local build, substitute the APK paths shown in the build guide.

```sh
adb -s WATCH_SERIAL install -r pebble-wear-watch.apk
adb -s PHONE_SERIAL install -r pebble-wear-phone.apk
```

Release APKs share a dedicated signing key. Switching from a development APK signed with a different key requires reinstalling the app on each device. Reinstalling clears local app data.

## On the watch

Open **Pebble Wear**. On watches with a **Default Home app** picker, you can make Pebble Wear your Home app.

With virtual buttons enabled, turn the bezel or crown to scroll, press **Back** to go back, and tap the circle on the right to select. Swipe up from the bottom centre for **All apps** in either launch mode. In the guide, check **Don’t show again** and tap **OK** to hide it on future launches.

**Briefly hold the centre of the watch face** to open the Pebble menu in either control mode. Build 31 normally recognises the hold 300 ms after you first touch the screen. It uses a shorter system delay if set and keeps extended touch-and-hold delays above 500 ms. The watch gives one system haptic when the menu shortcut fires if touch vibration is enabled. You can lift your finger without selecting an item.

Dragging or adding another finger cancels the hold. The watch checks the foreground app through its local guest console after launches. If it cannot identify the foreground, the shortcut remains available in the central half of the display diameter, including inside an unidentified app.

When Wear OS forwards the physical Back key, Pebble receives the press and release separately. Hold Back on the face to run the Pebble Quick Launch shortcut. This defaults to **Toggle Quiet Time** and can be reassigned. A system Back action without key timing can only produce a single tap. If your watch reserves a long press, use the two-finger shortcut in Touch only or hold the on-screen left arrow with virtual buttons enabled.

### All apps

Build 29 opens a three-column grid by default. From the watchface, swipe up
with two fingers in Touch only mode or swipe up from the bottom centre with
virtual buttons. A crown or bezel can also scroll the grid.

- Tap the overlapping circles at the top to open Samsung’s **Recent apps**.
  When the watch does not expose that shortcut, the sliders for **Quick
  controls** take its place.
- Hold an app icon to pin or unpin it. A small mint pin marks favourites. The
  grid keeps your existing Pebble pins and adds new ones in the order you pin
  them. The complete alphabetical grid stays below the featured area.
- The first six featured positions fill with pins, then apps you often launch
  here. If you pin more than six apps, all pins remain visible. An unpinned app
  may still be suggested. New installations start learning after the first
  successful launch. The watch stores scores locally and gives more weight to
  recent launches. It does not import Samsung’s history, folders or app order.
- On the phone, open **Settings → Watch behavior → Wear OS apps**. Choose
  **Classic list** to return to the labelled list or disable **Show frequently
  used apps** to keep only pins above the full grid. Both choices pause learning.
  Backups include these settings. Pins and launch scores stay on the watch.

With Samsung Recents available, hold the circles or tap the sliders at the start
of the full grid to open **Quick controls**. You can reset suggestions without
losing your pins, run the Pebble Back shortcut from a watchface or restart
Pebble. Restarting asks for confirmation and skips reopening the last app and
its background worker.

### Touch only

With Pebble Full build 22 or newer on both devices, open **Settings → Watch behavior → Touch only** on the phone. The watch saves this setting. It starts off to preserve controls for button-based apps and watches with a crown.

| Input | Touch only enabled |
| --- | --- |
| One finger, including the edges and bottom | PebbleOS receives the tap, drag or swipe. |
| Two fingers swiping up | Opens **All apps** by default. |
| Two fingers swiping down on a watchface | Holds Pebble Back by default, usually toggling Quiet Time. |
| Short press of Back | Goes back in Pebble. |
| Short press of Home | Goes back if the watch forwards the button or relaunches Pebble Full as Home while it is already active. |
| Crown or touch bezel | Ignored in the Pebble display. |

In build 27, assign each two-finger swipe in **Settings → Watch behavior**. Choose the Wear OS app list, Pebble menu, a hold of any Pebble button or no action. Pebble actions require a recognised watchface. The app list also opens inside Pebble apps. Keep it assigned to one swipe if you want access to **Quick controls** in Touch only.

The virtual buttons and their touch targets disappear. To use a Pebble app that needs Up, Select or Down, turn **Touch only** off on the phone. Wear OS can reserve hardware shortcuts, including Home.

## On the phone

1. Ensure the phone and watch are paired in Wear OS. Open Pebble Wear on both devices.
2. In the phone companion, choose your watch and turn on the connection.
3. Tap **Connect with Shizuku** or **Use a computer** and follow the [official app setup](MOBILE_SETUP.md) to install Pebble watchfaces and apps.

For bundled Pebble Full builds, see [updating the watch from the phone](WATCH_UPDATES.md).

For optional health history, choose **Health** and grant the Health Connect permissions you want. See [which health data is shared](HEALTH_MAPPING.md).

You can review watch access under **Settings → Watch behavior → Watch permissions**. The default mode returns to the watch face and parks PebbleOS during sleep. **Keep apps running with screen off** keeps the guest active for longer-running timers and demos. See [sleep and timers](SESSION_EXECUTION.md).

## Notifications

After updating both apps, open **Settings → Notifications** in the phone companion.
**PebbleOS** is the default. To get one watch alert for each message, start with one app.

1. Leave its phone notifications on. Enable forwarding for that app in the official Pebble app.
2. Turn off mirroring for the same app in **Galaxy Wearable → Watch settings → Notifications → App notifications**
   or **Google Pixel Watch → Notifications**. Menu names vary. A separate app installed on the watch
   may also have its own notification settings.
3. Tap **Send demo notification** with Pebble open on the watch. With the Pebble connection active,
   try again with the display asleep and raise your wrist within a minute.
4. Send a real message through your chosen app to confirm that only one alert appears. The demo
   tests the watch route and skips app exceptions. It cannot verify another app’s forwarding or mirroring.

For **Wear OS only**, enable native mirroring. The bridge skips recognised Pebble notification inserts.
In **Hybrid**, PebbleOS also shows alerts while it is open and awake. Mirroring can produce a second
alert then. A demo routed to Wear OS uses a local test channel on the watch.

To keep individual apps on Wear OS, disable their forwarding in the official Pebble app and leave their
mirroring on. If a sender includes an explicit app name, you can also select it in **Wear OS only for
selected apps**. This picker appears for recent names or saved exceptions. The official Android app
usually omits the name. The bridge never guesses it from message text.

- **Show on wrist raise** holds up to 12 alerts in watch memory for about a minute while asleep.
  Raising your wrist into Pebble releases them without a second buzz. Older alerts go to PebbleOS
  quietly when the timer can run or the queue fills. Disconnecting discards pending alerts.
- **Vibration** controls the Pebble copy. Choosing Wear OS for vibration needs native mirroring,
  which can display a second card. While holding alerts, the arrival buzz uses Wear OS and can
  still sound during Pebble Quiet Time. Use watch Do Not Disturb to silence it, or disable
  **Show on wrist raise** to leave delivery and vibration timing to the firmware.
- **Respect Do Not Disturb** skips new Pebble alerts while the watch reports Do Not Disturb.
  **Follow phone dismissals** forwards withdrawals sent by the official app. Disabling it
  leaves the watch’s own Dismiss action and full history clears unchanged.

The companion does not request notification-listener access or cancel Android notifications.
Wear OS controls other apps’ native alerts. Calls, alarms and other Pebble traffic keep their existing paths.

### Galaxy Watch7 mirroring with Shizuku (experimental)

This optional phone helper uses the English menus in Galaxy Wearable and Galaxy Watch7 Manager.
It works on the **active watch in Galaxy Wearable**. Check that the Watch7 is selected there
before every run. Keep phone notifications and official Pebble forwarding enabled.

1. On Android 11 or newer, start Shizuku 13 or later with wireless debugging on the phone.
   This feature requires shell mode and refuses root mode. It is separate from watch registration.
2. In the phone companion, open **Settings → Notifications → Phone setup → Galaxy Watch7 mirroring**.
   Allow Shizuku access if prompted. **Choose apps** lists unique names from your phone launcher.
   Choose one app already forwarding to PebbleOS for your first test.
3. Select **Check switches** and review the app name and package. Tap **Start**. The helper opens
   Galaxy Wearable, looks for **Watch settings → Notifications → App notifications**, and scrolls
   through the visible list. Open this page yourself if the helper pauses. Keep the phone unlocked.
   Return to Pebble to see the result. This check leaves switches unchanged.
4. If the app shows **On**, use **Turn off mirroring** and confirm the selection. Send a real message
   to test. The demo button tests Pebble delivery independently of Samsung mirroring.
5. Use **Restore mirroring** to re-enable switches that the helper verified it turned off.
   Previously disabled switches stay off. If a change is unconfirmed, inspect the switch manually.

Each run handles at most eight apps and takes up to a minute. Leaving Galaxy Wearable stops the run
when the helper sees another app. For best results, start at the top of the full app list with
search closed. Different layouts, ambiguous names, device policies or Samsung updates can prevent
automation. You can always manage the same switches manually. You can stop Shizuku after setup.

The helper reads visible Samsung controls through a temporary shell UI automation session.
It acts only on recognised links, app lists and switches. It does not request notification access
or store screenshots. Verified changes are remembered on this phone for the selected watch.
The helper runs only after confirmation. It cannot automatically detect later changes to Pebble forwarding.

## Adaptive motion

Build 33 turns on **Settings → Watch behavior → Battery & performance →
Adaptive motion** by default. When a Pebble app only requests shake or
double-tap gestures, the watch detects them locally and forwards each
gesture immediately. It also sends about two samples per second to keep
the last reading available to PebbleOS. Apps that request a raw stream or
an on-demand reading still receive full-rate samples for those requests.

If a watchface responds slowly to movement, turn **Adaptive motion** off
to send every reading again. The change takes effect on the connected
watch without restarting Pebble.

## Battery diagnostics

### Everyday use

Open **Settings → Battery diagnostics** on the phone after using the watch
normally. Choose **Refresh usage** to get a new reading. The hourly estimate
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
to measure. On the phone, choose **Settings → Battery diagnostics → Start
A/B/C motion test**. Leave the phone on this page and keep the watch face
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
on and once with it off. Compare phase A across the two reports using
**Saved tests → Compare with**. Changing the setting during a test cancels it.

**Copy report** includes all three phases. A → B shows the CPU change when
forwarding stops. B → C shows the additional change when sampling stops.
Check the callback and forwarded sample counts before interpreting either
change. The Android figure covers the watch app and its firmware service.
QEMU runs in a separate process. Each percentage uses one CPU core as 100%.
These short measurements cannot predict hours of battery life.

### Single timed tests

With build 26 or later on both devices, open the Pebble face on your watch.
On the phone, open **Settings → Battery diagnostics**. Choose 10, 30 or 60
seconds and tap **Start timed test**. Leave the watch awake and the phone on the
test screen. Run once with the watchface untouched, then again while scrolling
through menus. Build 27 saves the last ten successful reports per watch on the
phone. Use **Saved tests** to select a run and **Compare with** to view two
runs side by side. **Copy both reports** puts both on the clipboard.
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
