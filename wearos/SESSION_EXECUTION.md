# Continuous Pebble sessions — 0.9

By default, the guest returns to its watch face on display sleep or after 60
seconds without interaction. Once the screen sleeps, the guest parks between
ambient snapshots. When the display is off, Android stops requesting snapshots.
When the current foreground is a confirmed watchface, the host skips the
return request and its wake lock. For other apps and unknown foregrounds,
Pebble releases the idle wake lock when the firmware confirms the face or
draws the first face frame. An ambient capture can take over
that wake lock immediately. If the watch wakes before then, it cancels the
idle capture and resumes the same ARM guest. The view can show its retained
frame while live updates resume. Starting and recovery messages are for a
firmware boot or restart.

On the phone, open **Settings → Battery**. Turn on **Keep all apps running**
to start a continuous session when opening Pebble. Its foreground service and partial CPU
wake lock keep callbacks ticking while the Android activity is hidden or
ambient. Android skips deferred worker jobs during that session.

## Keeping individual apps running

In **Settings → Battery**, leave **Keep all apps running** off. Open the desired
Pebble app on the watch, then tap **Refresh last opened app** on the phone.
Open **Keep selected apps running**, tick the last app you opened and tap **Save**.
Repeat for other apps. The list holds up to 24 names. Apps with identical
display names share a choice.

The watch starts a session when a selected app is identified while you are
using Pebble. It ends the session on exit, loss of app identity or removal from
the list. The last name shown on the phone helps you choose an app. Only the
live foreground can start a session. Enabling the global switch overrides the
list without deleting it.

## Session controls

The session notification offers Pause and registers the running watch screen as
an Ongoing Activity. On supported Wear OS versions, this can keep Pebble visible
past the system's inactivity timeout when notifications are allowed. The phone
companion also offers **Settings → Permissions & recovery → Pause Pebble session**.
The guest parks after its event leases expire. With continuous execution
enabled, reopening Pebble starts another session. A visible interactive Pebble
display always executes, even after Pause.
The session does not restart automatically after reboot or Android process death.
It remains independent of the phone connection toggle.

The service uses Android's specialUse foreground type on API 34+ (a generic
foreground service on older versions). Its declared use is the user-started
virtual watch session, not a simulated phone connection. A partial wake lock
keeps the CPU available without holding the display on. It is intentionally held
for the whole session and released when its service stops. A firmware crash loop
stops the session at the existing recovery threshold to avoid an idle wake lock.

Android Doze ignores ordinary wake locks. On the phone, choose
**Settings → Permissions & recovery → Review on watch**. Open **Background
battery access** on the watch to grant the battery optimization
exemption. Without it, the foreground
session alone cannot promise continued execution through deep idle. OEM power
management, force-stop and process death can still interrupt the app; this is not
a hard real-time execution guarantee. Battery consumption is higher than parked
mode and must be measured on actual hardware.

Hidden frame delivery remains off. Ambient still shows bounded Pebble snapshots,
not full-rate animation. Raw sensors and audio retain the existing visibility,
permission and thermal policy. Health statistics remain Android/provider-owned.
Continuous CPU execution does not grant background microphone or sensor access.

When explicitly paused, the previous policy remains: user alarms, snoozes and
wakeup_schedule use Android alarms; workers use best-effort WorkManager delivery;
ordinary app timers that remain active catch up on resume without replaying
every missed tick. The default return to the watch face closes the foreground
Pebble app. Continuous sessions keep its timers running.

References:
- https://developer.android.com/training/monitoring-device-state/doze-standby
- https://developer.android.com/develop/background-work/services/fgs/service-types

## Short background events

Under **Settings → Battery**, **Sleep sooner after phone activity** is
experimental and off by default. With it on, an awake guest starts with 900 ms
after an incoming phone frame and 500 ms after an outgoing reply. Startup,
reconnects and wakes from sleep begin with the usual 1,500 ms. Turn it off
to keep the full window after every frame and disable batching.

Across watchfaces, the relay delivers the first background AppMessage
immediately. If more arrive before PebbleOS acknowledges delivery, it queues
up to three more and sends them in order during the same wake. PebbleOS
acknowledges each successful delivery after the inbox callback returns. The
relay forwards that reply to the phone before sending the next message.
This preserves the watchface's own automatic location settings and data.

Only complete AppMessage pushes up to 2,048 bytes qualify. The queue has a
fixed 600 ms timeout from the first push. Reaching that timeout, a full queue,
a repeated transaction ID, other incoming traffic, an unexpected AppMessage
reply or returning to interactive use restores ordinary forwarding. A closed
connection never replays messages on the next connection.

Once the watch has forwarded a matching positive reply, it can shorten the
phone deadline to 350 ms after the first reply and 200 ms after each follow-up.
This also works when the phone waits for a reply before sending the next
update. Earlier grace periods still apply. A failed write or an ambiguous
reply keeps the normal deadline. Other work has independent deadlines.

Music updates on SPP 32 have no delivery acknowledgement. When a track,
playback state, volume or player update wakes an idle watchface, the relay
forwards it immediately and starts with the usual 1,500 ms. The watch can
shorten the remaining wait to 350 ms once the socket write succeeds and
QEMU reports that it is running. Further music updates on the same connection
get 350 ms from the last successful write while QEMU is running. An incomplete
write, unknown message, playback control or other phone traffic keeps the
ordinary timing. The relay does not filter or delay music updates.

Alarms and snoozes retain a 30-second window until Pebble confirms dismissal
or snooze. Acknowledgement leaves up to one second to finish. Overlapping
alerts, worker deadlines, transfers and interactive sessions keep their own
wake time. These changes leave the guest firmware and the interactive frame
rate target unchanged.

## Testing phone wakes during always-on display

On an unplugged watch, leave Pebble on the watchface with **Minimal clock**
selected. Keep the phone connected. In the phone app, open **Settings →
Battery diagnostics → Tests** and tap **Start phone wake test**. Let the
watch dim normally. You can lock the phone or leave the page.

After 10 minutes, open **Results → Phone wakes → Copy report**. The phone
saves the latest report for each watch. If the phone app closed or lost
contact, reopen Battery diagnostics with the watch nearby. Restarting the
watch app process loses an uncollected test. Cancelling keeps the last
completed report. Everyday usage counters continue independently.

The test counts relay setup, disconnects, installs and traffic by direction
and protocol endpoint. It retains no message bodies. A wake counts when
QEMU goes from parked to running. The first trigger is recorded separately
from replies and later frames. The 9–11 second gap counts help identify
periodic traffic. Time until QEMU parks includes any work that extends a wake.
For AppMessage traffic, **Batches** counts groups where at least one more
push arrived while a reply was pending. **Queued follow-ups** counts those
extra pushes. **Shortened waits** shows how often a reply reduced the phone
deadline, including a separate count for follow-ups. A phone that waits for
each reply may show zero batches and still benefit from shorter waits.
Compare **mean … ms running per confirmed wake** on the incoming AppMessage
line, total time running outside active use and QEMU CPU time. Keep the face,
location mode and phone connection the same. The wake count may stay the same.

When the relay sees music traffic, **Music · Shortened waits** counts how
often the watch reduced the phone deadline. Several updates can share one
wake. Compare the mean running time on **Incoming SPP 32 (Music)** with
similar playback activity between tests.

The test does not poll the watch, hold a wake lock or change sleep settings.
The watch limits events to the 10-minute window even if retrieval is late.
CPU time and whole-watch charge use separate readings at start and retrieval
when available. They are omitted if retrieval is over five seconds late.
Battery percentage covers all apps and may stay unchanged during a short test.
