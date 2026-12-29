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

As Home, turn the bezel or crown to scroll, press **Back** to go back, and tap the circle on the right to select. Swipe up from the bottom center for **All apps** in either launch mode. In the guide, check **Don’t show again** and tap **OK** to hide it on future launches.

In Pebble Full build 23, **hold the centre of the watch face for half a second** to open the Pebble menu in either control mode. Moving your finger or adding another finger cancels the hold. The watch checks the foreground app through its local guest console after launches. If it cannot identify the foreground, the shortcut remains available in the central half of the display diameter, including inside an unidentified app.

When Wear OS forwards the physical Back key, Pebble receives the press and release separately. Hold Back on the face to run the Pebble Quick Launch shortcut. This defaults to **Toggle Quiet Time** and can be reassigned. A system Back action without key timing can only produce a single tap. If the watch reserves a long press, turn off Touch only and hold the on-screen left arrow.

### Touch only

With Pebble Full build 22 or newer on both devices, open **Settings → Watch behavior → Touch only** on the phone. The watch saves this setting. It starts off to preserve controls for button-based apps and watches with a crown.

| Input | Touch only enabled |
| --- | --- |
| One finger, including the edges and bottom | PebbleOS receives the tap, drag or swipe. |
| Two fingers swiping up | Opens the Wear OS app list. |
| Short press of Back | Goes back in Pebble. |
| Short press of Home | Goes back if the watch forwards the button or relaunches Pebble Full as Home while it is already active. |
| Crown or touch bezel | Ignored in the Pebble display. |

The virtual buttons and their touch targets disappear. To use a Pebble app that needs Up, Select or Down, turn **Touch only** off on the phone. Wear OS can reserve hardware shortcuts, including Home.

## On the phone

1. Ensure the phone and watch are paired in Wear OS. Open Pebble Wear on both devices.
2. In the phone companion, choose your watch and turn on the connection.
3. Tap **Connect with Shizuku** or **Use a computer** and follow the [official app setup](MOBILE_SETUP.md) to install Pebble watchfaces and apps.

For bundled Pebble Full builds, see [updating the watch from the phone](WATCH_UPDATES.md).

For optional health history, choose **Health** and grant the Health Connect permissions you want. See [which health data is shared](HEALTH_MAPPING.md).

You can review watch access under **Settings → Watch behavior → Watch permissions**. The default mode returns to the watch face and parks PebbleOS during sleep. **Keep apps running with screen off** keeps the guest active for longer-running timers and demos. See [sleep and timers](SESSION_EXECUTION.md).
