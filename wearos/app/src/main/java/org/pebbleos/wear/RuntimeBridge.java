package org.pebbleos.wear;

import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.widget.Toast;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.*;
import org.pebbleos.bridge.DiagnosticWire;
import org.pebbleos.bridge.Wire;
import org.pebbleos.bridge.UsageTotals.Metric;
import org.pebbleos.bridge.WatchOptions;

/** Android-side owner. No native library is loaded in the UI/health/phone process. */
final class RuntimeBridge {
    static final RuntimeBridge INSTANCE = new RuntimeBridge();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Object historyLock = new Object();
    private long[] heartHistory = new long[0], stepHistory = new long[0];
    private final Object installLock = new Object();
    private CompletableFuture<Boolean> pendingInstall;
    private volatile boolean backupActive;
    private final Object frameLock = new Object();
    private final DisplayFrames frames = new DisplayFrames();
    private final java.util.concurrent.atomic.AtomicBoolean redrawPosted = new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable deliverFrame = () -> {
        redrawPosted.set(false);
        ambientFrame();
        redraw();
    };
    private final Canvas copyCanvas = new Canvas();
    private volatile IFirmware remote;
    private volatile boolean ready, parked = true;
    private volatile int pid;
    private volatile int qemuPid;
    private volatile long generation;
    private volatile long deliveredFrames, drawnFrames;
    private long lastDrawnVersion;
    private volatile String status = "Starting Pebble…";
    private Context context;
    private SharedMemory shared;
    private ByteBuffer pixels;
    private HardwareBroker hardware;
    private Vibrator vibrator;
    private volatile long mutedNotificationUntil;
    private Runnable pendingPulse;
    private boolean guestVibrating;
    private PowerManager.WakeLock wake;
    private long scheduledExpiry, wakeThrough;
    private Runnable frameListener;
    private ServiceConnection connection;
    private volatile boolean requested, blocked;
    private volatile boolean uiActive;
    private boolean bound;
    private String activeFace = "";
    private volatile boolean desiredActive;
    private volatile boolean continuous;
    private volatile int epoch;
    private volatile int foregroundType = -1;
    private String currentApp = "";
    private boolean appSession;
    private volatile boolean adaptiveSleep;
    private final SleepPolicy sleepPolicy = new SleepPolicy();
    private final NotificationWake notificationWake = new NotificationWake();
    private final PhoneLease phoneLease = new PhoneLease();
    private boolean builtInApp;
    private long foregroundRevision;
    private int capabilities, pendingSnooze = -1;
    private int[] battery;
    private long[] values, timestamps, sleep, workouts;
    private int offset;
    private boolean clock24;
    private long leaseUntil, installUntil, bootUntil;
    private EventLease idleWatchfaceLease;
    private Runnable idleWatchfaceFinished;
    private int idleWatchfaceToken;
    private long idleWatchfaceStarted, lastIdleWatchfaceMs;
    private int idleWatchfaceCompleted, idleWatchfaceTimeouts;
    private long warmResumeStarted = -1, lastWarmResumeMs;
    private final Runnable timeoutIdleWatchface = () -> finishIdleWatchface(false, true);
    private EventLease ambientLease;
    private int ambientToken;
    private boolean ambientFenceSeen;
    private long savedAmbientGeneration;
    private long ambientStarted, ambientBaseline, ambientCompleted, ambientCaptures, lastAmbientMs;
    private AmbientFrameStore ambientStore;
    private final Runnable finishAmbient=this::finishAmbient;
    private final Runnable timeoutAmbient=()->endAmbient(false);
    private void finishAmbient() { endAmbient(true); }
    private void endAmbient(boolean completed) {
        main.removeCallbacks(finishAmbient);main.removeCallbacks(timeoutAmbient);
        if(ambientLease==null)return;
        lastAmbientMs=SystemClock.elapsedRealtime()-ambientStarted;
        if(completed) {
            ambientCompleted++;
            long now = SystemClock.elapsedRealtime();
            if (canShowAmbientFrame() && generation != savedAmbientGeneration && ambientStore.reserveSave(now)) {
                Bitmap image;
                synchronized (frameLock) {
                    image = frames.latestImage().copy(Bitmap.Config.ARGB_8888, false);
                    savedAmbientGeneration = generation;
                }
                io.execute(() -> ambientStore.save(image));
            }
        }
        EventLease previous=ambientLease;ambientLease=null;previous.close();updateFrames();
    }
    void cancelAmbient() { onMain(()->endAmbient(false)); }
    boolean canShowAmbientFrame() { return notificationWake.canShowAmbient(generation); }
    void notificationWakeRequested() {
        onMain(() -> notificationWake.request(SystemClock.elapsedRealtime()));
    }
    void cancelNotificationWake() { notificationWake.cancel(); }
    void finishNotificationWake() {
        int token = notificationWake.timeout();
        if (token != 0) {
            // Queue popup removal before the first dim snapshot and give the guest time to redraw.
            lease(500);
            command(service -> service.notificationTimeout(token));
        }
    }
    void refreshInteractiveClock() {
        if (uiActive && ready) command(service -> service.refresh(0));
    }
    boolean captureAmbient() {
        if (context == null || !ready || ambientLease != null) return false;
        PowerManager power = context.getSystemService(PowerManager.class);
        if (power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) return false;
        ambientCaptures++;
        ambientStarted = SystemClock.elapsedRealtime();
        ambientBaseline = generation;
        ambientFenceSeen = false;
        if (ambientToken == Integer.MAX_VALUE) {
            ambientToken = 0;
        }
        command(service -> service.frameInterval(100));
        ambientLease = scopedLease(600, ++ambientToken);
        updateFrames();
        main.postDelayed(timeoutAmbient,600);
        return true;
    }
    private void ambientFrame() {
        if (ambientLease == null || !ambientFenceSeen || generation == ambientBaseline) {
            return;
        }
        main.removeCallbacks(finishAmbient);
        main.postDelayed(finishAmbient, 40);
    }
    private volatile long backgroundDeadline;
    private int backgroundJobs;
    private final java.util.Map<Object,Long> scopedLeases=new java.util.HashMap<>();
    interface EventLease extends AutoCloseable { @Override void close(); }
    EventLease backgroundLease() {
        if (!desiredActive) {
            PassiveDiagnostics.trigger(Metric.BACKGROUND_WAKES);
        }
        onMain(()->backgroundJobs++);
        EventLease lease=scopedLease(20000);
        return ()->onMain(()-> { lease.close(); backgroundJobs--; refreshBackground(); });
    }
    EventLease scopedLease(long milliseconds) {
        return scopedLease(milliseconds, null);
    }
    private EventLease scopedLease(long milliseconds, Integer refreshToken) {
        Object lease = new Object();
        onMain(() -> {
            scopedLeases.put(lease, SystemClock.elapsedRealtime() + Math.max(1, Math.min(30000, milliseconds)));
            updatePower(refreshToken);
        });
        return () -> onMain(() -> {
            scopedLeases.remove(lease);
            updatePower();
        });
    }
    private final java.util.concurrent.atomic.AtomicLong incomingLease = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicBoolean leasePosted = new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable expireLease = () -> {
        scheduledExpiry = 0;
        updatePower();
    };
    private final Runnable reconnect = this::bind;
    interface Command { void run(IFirmware service) throws RemoteException; }
    private void command(Command command) {
        IFirmware service = remote;
        if (service != null) try { command.run(service); }
        catch (RemoteException error) { main.post(() -> { if (service == remote) failed("Firmware connection lost"); }); }
    }
    private void onMain(Runnable task) { if (Looper.myLooper() == main.getLooper()) task.run(); else main.post(task); }
    void start(Context supplied) throws IOException {
        onMain(() -> {
            if (context == null) {
                context = supplied.getApplicationContext();
                PassiveDiagnostics.start(context);
                sleepOptionsChanged();
                ambientStore=new AmbientFrameStore(context);
                io.execute(()-> {Bitmap image=ambientStore.load();if(image!=null)main.post(()-> {
                    synchronized (frameLock) {
                        if (generation == 0) {
                            frames.restore(image, 1);
                            generation = 1;
                        }
                    }
                    image.recycle();redraw();
                });});
                wake = context.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Pebble:boundedEvent");
                wake.setReferenceCounted(false);
                vibrator = context.getSystemService(Vibrator.class);
                hardware = new HardwareBroker(context,this);
                HostServices.attach(context,this);
            }
            requested = true;
            if (!bound && !blocked) bind();
        });
    }
    boolean started() { return ready; }
    String diagnostics() { return "pid=" + pid + ", state=" + status + ", continuous=" + continuous + ", workerDeadline="+backgroundDeadline+", backgroundJobs="+backgroundJobs+", ambientCaptures="+ambientCaptures+", ambientCompleted="+ambientCompleted+", lastAmbientMs="+lastAmbientMs+", idleWatchfaceCompleted="+idleWatchfaceCompleted+", idleWatchfaceTimeouts="+idleWatchfaceTimeouts+", lastIdleWatchfaceMs="+lastIdleWatchfaceMs+", lastWarmResumeMs="+lastWarmResumeMs+", " + (hardware == null ? "hardware unavailable" : hardware.diagnostics()); }
    String status() { return status; }
    String runtimeState() {
        if (blocked) {
            return "Needs restart";
        }
        return requested ? status : "Stopped";
    }
    String activeFace() {
        return activeFace;
    }
    int firmwarePid() { return pid; }
    int qemuPid() { return qemuPid; }
    private void updateFrames() {command(service->service.frames(frameListener!=null && (uiActive || ambientLease!=null)));}
    void listen(Runnable listener) { onMain(() -> { frameListener = listener; updateFrames(); if (listener != null) listener.run(); }); }
    private void redraw() { if (frameListener != null) frameListener.run(); }
    private void bind() {
        if (context == null || bound || blocked || !requested || backupActive) {
            return;
        }
        if (BuildConfig.FULL_EMULATION) {
            try {
                if (WatchBackups.recover(context)) {
                    pendingSnooze = -1;
                    sleepOptionsChanged();
                    adaptiveMotion(context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE)
                            .getBoolean(WatchOptions.ADAPTIVE_MOTION, WatchOptions.DEFAULT_ADAPTIVE_MOTION));
                }
            } catch (IOException interrupted) {
                blocked = true;
                status = "Restore interrupted. Free space and retry.";
                redraw();
                return;
            }
        }
        var recovery=context.getSharedPreferences("recovery",0);
        long first=recovery.getLong("first",0), now=System.currentTimeMillis();
        if(first>0 && (now<first || now-first>300000)) recovery.edit().clear().apply();
        status = "Starting Pebble…"; redraw();
        int session = ++epoch;
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (session != epoch) return;
                remote = IFirmware.Stub.asInterface(binder);
                try {
                    shared = SharedMemory.create("PebbleFrame",FirmwareService.SHARED_BYTES);
                    synchronized (frameLock) { pixels = shared.mapReadOnly(); }
                    remote.attach(shared, new IFirmwareEvents.Stub() {
                        @Override public void fault() {
                            main.post(() -> { if (session == epoch) saveCrash("PebbleOS fault"); });
                        }
                        @Override public void frame(long version, boolean legacy) {
                            synchronized (frameLock) {
                                if (session != epoch || pixels == null) return;
                                long next = ((long) session << 32) | (version & 0xffffffffL);
                                frames.publish(pixels, next, legacy);
                                generation = next;
                                deliveredFrames++;
                            }
                            command(s -> s.acknowledge(version));
                            if (session == epoch && redrawPosted.compareAndSet(false, true)) {
                                main.post(deliverFrame);
                            }
                        }
                        @Override public void state(boolean running, boolean sleeping, int process, int child, String error) {
                            main.post(() -> {
                                if (session != epoch) return;
                                ready = running; parked = sleeping; pid = process; qemuPid = child;
                                if (!running || sleeping) {
                                    MotionDiagnostics.interrupt();
                                }
                                PassiveDiagnostics.engine(running, sleeping);
                                if (running && !sleeping) finishMusicIfReady();
                                if (running && !sleeping && warmResumeStarted >= 0) {
                                    lastWarmResumeMs = SystemClock.elapsedRealtime() - warmResumeStarted;
                                    PassiveDiagnostics.resumeLatency(lastWarmResumeMs);
                                    warmResumeStarted = -1;
                                }
                                if(running && bootUntil>0) { bootUntil=0; updatePower(); }
                                if (error != null && !error.isEmpty()) { failed(error); return; }
                                status = running ? sleeping ? "Sleeping" : "Running" : "Booting Pebble…";
                                redraw();
                            });
                        }
                        @Override public void foreground(int type, String name) {
                            main.post(() -> {
                                if (session != epoch) {
                                    return;
                                }
                                foregroundType = type;
                                if (type != 1) endPhoneBatch();
                                setCurrentApp(type == 0 && DisplayProfiles.validName(name) ? name : "");
                                String face = type == 1 && DisplayProfiles.validName(name) ? name : "";
                                if (!face.equals(activeFace)) {
                                    activeFace = face;
                                    if (!face.isEmpty()) {
                                        var preferences = context.getSharedPreferences(RuntimeService.PREFS, 0);
                                        if (!face.equals(preferences.getString(WatchOptions.ACTIVE_FACE, ""))) {
                                            preferences.edit().putString(WatchOptions.ACTIVE_FACE, face).apply();
                                        }
                                    }
                                    redraw();
                                }
                            });
                        }
                        @Override public void request(int kind, int value) { onHostRequest(session, kind, value); }
                        @Override public void installed(boolean success) { main.post(() -> { if (session == epoch) {
                            synchronized (installLock) { if (pendingInstall != null) pendingInstall.complete(success); }
                            toast(success ? "PBW installed" : "PBW installation failed; firmware may be busy");
                        } }); }
                    });
                    if (hardware != null) hardware.active(uiActive);
                    if (!uiActive) bootUntil=SystemClock.elapsedRealtime()+12000;
                    remote.capabilities(capabilities);
                    // Each firmware process needs a full baseline before battery-only updates.
                    if (values != null) remote.snapshot(battery,values,timestamps,offset,clock24);
                    synchronized (historyLock) { sendHeartHistory(heartHistory); sendHistory(stepHistory,true); }
                    remote.sleep(sleep);
                    remote.workouts(workouts);
                    remote.frames(frameListener != null && (uiActive || ambientLease!=null));
                    renderPolicyChanged();
                    updatePower(); remote.active(desiredActive);
                    if (pendingSnooze >= 0) { remote.restoreSnooze(pendingSnooze); pendingSnooze = -1; }
                    int failures = context.getSharedPreferences("recovery",0).getInt("failures",0);
                    int lastApp = context.getSharedPreferences("runtime",0).getInt("lastApp",-1);
                    if (lastApp > 0 && failures < 2) remote.launch(lastApp);
                } catch (Exception error) { failed("Cannot initialize firmware: " + error.getMessage()); }
            }
            @Override public void onServiceDisconnected(ComponentName name) { if (session == epoch) failed("Firmware stopped unexpectedly"); }
            @Override public void onBindingDied(ComponentName name) { if (session == epoch) failed("Firmware binding lost"); }
            @Override public void onNullBinding(ComponentName name) { if (session == epoch) failed("Firmware service unavailable"); }
        };
        bound = context.bindService(new Intent(context,FirmwareService.class).putExtra("worker",context.getSharedPreferences("recovery",0).getInt("failures",0)<2 ? context.getSharedPreferences("runtime",0).getInt("worker",-1) : -1),connection,Context.BIND_AUTO_CREATE);
        if (!bound) failed("Could not bind firmware service");
    }
    private void releaseConnection() {
        notificationWake.cancel();
        notificationWake.popupChanged(0, generation, SystemClock.elapsedRealtime());
        phoneLease.cancelMatch();
        MotionDiagnostics.interrupt();
        warmResumeStarted = -1;
        foregroundType = -1;
        setCurrentApp("");
        activeFace = "";
        builtInApp = false;
        foregroundRevision++;
        main.removeCallbacks(deliverFrame);
        redrawPosted.set(false);
        cancelIdleWatchface();
        endAmbient(false);
        synchronized (installLock) { if (pendingInstall != null) pendingInstall.complete(false); }
        backgroundDeadline=0; bootUntil=0; if(context!=null) BackgroundJobs.schedule(context,0);
        ++epoch; remote = null; ready = false; parked = true; pid = 0; qemuPid = 0;
        PassiveDiagnostics.engine(false, true);
        if (hardware != null) hardware.reset();
        cancelPulse();
        if (bound) { try { context.unbindService(connection); } catch (IllegalArgumentException ignored) {} bound = false; }
        synchronized (frameLock) { if (pixels != null) { SharedMemory.unmap(pixels); pixels = null; } }
        if (shared != null) { shared.close(); shared = null; }
    }
    private String consoleSnapshot() {
        synchronized (frameLock) {
            return pixels == null ? "" : new FirmwareConsole(pixels).snapshot();
        }
    }
    String currentLog() {
        String tail = consoleSnapshot();
        return tail.isEmpty() ? "" : formatReport("Current log", tail);
    }
    private String formatReport(String reason, String tail) {
        String summary = reason.substring(0, Math.min(reason.length(), 512));
        return java.time.Instant.now() + "  " + summary +
                "\nPebble Full " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")" +
                "\n" + Build.MANUFACTURER + " " + Build.MODEL + " · Android API " + Build.VERSION.SDK_INT +
                "\nGuest ELF SHA-256: " + BuildConfig.GUEST_SHA256 +
                "\nFirmware PID: " + pid + " · " + status +
                "\nLast app ID: " + context.getSharedPreferences("runtime", 0).getInt("lastApp", -1) +
                "\n\nRecent PebbleOS and QEMU output\n" + (tail.isEmpty() ? "(no output)" : tail);
    }
    private void saveCrash(String reason) {
        // Copy while the shared mapping is still alive, before recovery unmaps it.
        String report = formatReport(reason, consoleSnapshot());
        io.execute(() -> {
            try { CrashReports.save(context.getNoBackupFilesDir().toPath(), report); }
            catch (IOException error) { android.util.Log.w("PebbleRecovery", "Could not save crash report", error); }
        });
    }
    private void failed(String reason) {
        saveCrash(reason);
        WatchLink.closeAll();
        releaseConnection();
        var prefs = context.getSharedPreferences("recovery",0);
        long now = System.currentTimeMillis(), first = prefs.getLong("first",0);
        int count = now < first || now-first > 300000 ? 1 : prefs.getInt("failures",0)+1;
        prefs.edit().putLong("first",count == 1 ? now : first).putInt("failures",count).apply();
        blocked = count >= 3;
        if (blocked) GuestSessionService.pause(context);
        status = blocked ? "Pebble stopped" : "Recovering Pebble…";
        android.util.Log.w("PebbleRecovery",reason);
        main.removeCallbacks(reconnect);
        if (!blocked && (desiredActive || uiActive || RuntimeService.enabled(context)
                || SystemClock.elapsedRealtime() < Math.max(leaseUntil, phoneLease.until())))
            main.postDelayed(reconnect, count * 1000L);
        redraw();
    }
    boolean recoveryBlocked() { return blocked; }
    IFirmware beginBackup(Context supplied) throws IOException {
        start(supplied);
        long deadline = SystemClock.elapsedRealtime() + 45_000;
        try {
            while (!ready && !blocked && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(100);
            }
            var result = new CompletableFuture<IFirmware>();
            onMain(() -> {
                synchronized (installLock) {
                    if (blocked || !ready || remote == null || backupActive
                            || (pendingInstall != null && !pendingInstall.isDone())) {
                        result.complete(null);
                        return;
                    }
                    backupActive = true;
                    result.complete(remote);
                }
            });
            IFirmware service = result.get(5, TimeUnit.SECONDS);
            if (service == null) {
                throw new IOException("Open Pebble on the watch and retry after it finishes starting or installing.");
            }
            return service;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Backup interrupted.");
        } catch (ExecutionException | TimeoutException unavailable) {
            throw new IOException("Pebble did not respond in time.", unavailable);
        }
    }

    void finishBackup(boolean restart) {
        onMain(() -> {
            synchronized (installLock) {
                if (!backupActive) {
                    return;
                }
                backupActive = false;
                if (restart) {
                    WatchLink.closeAll();
                    GuestSessionService.pause(context);
                    retry();
                } else {
                    bind();
                }
            }
        });
    }

    void retry() {
        onMain(() -> {
            if (backupActive) {
                return;
            }
            context.getSharedPreferences("recovery",0).edit().clear().apply();
            context.getSharedPreferences("runtime",0).edit().remove("lastApp").remove("worker").apply();
            blocked = false; main.removeCallbacks(reconnect);
            IFirmware previous = remote;
            if (previous != null) try { previous.terminate(); } catch (RemoteException ignored) {}
            releaseConnection(); lease(12000); bind();
        });
    }
    void stopWorker() { command(IFirmware::stopWorker); }
    boolean returnToWatchface(Runnable finished) {
        if (!BuildConfig.FULL_EMULATION || !ready || blocked || remote == null) return false;
        if (idleWatchfaceLease != null || foregroundType == 1) {
            return true;
        }
        if (idleWatchfaceToken == Integer.MAX_VALUE) idleWatchfaceToken = 0;
        int token = ++idleWatchfaceToken;
        idleWatchfaceFinished = finished;
        idleWatchfaceStarted = SystemClock.elapsedRealtime();
        idleWatchfaceLease = scopedLease(2000);
        command(service -> service.idleWatchface(token));
        main.postDelayed(timeoutIdleWatchface, 2000);
        return true;
    }
    boolean returningToWatchface() { return idleWatchfaceLease != null; }
    void cancelIdleWatchface() { finishIdleWatchface(false, false); }
    private void finishIdleWatchface(boolean completed, boolean timedOut) {
        if (idleWatchfaceLease == null) return;
        main.removeCallbacks(timeoutIdleWatchface);
        EventLease lease = idleWatchfaceLease;
        Runnable finished = idleWatchfaceFinished;
        idleWatchfaceLease = null;
        idleWatchfaceFinished = null;
        // The guest confirms a running face before we park. Its console query can still be pending.
        if (completed && foregroundType < 0) foregroundType = 1;
        if (completed || timedOut) {
            lastIdleWatchfaceMs = SystemClock.elapsedRealtime() - idleWatchfaceStarted;
            if (completed) idleWatchfaceCompleted++;
            else idleWatchfaceTimeouts++;
            finished.run(); // Let a visible ambient capture take over before releasing the CPU.
        }
        lease.close();
    }
    void crashForTest() { command(IFirmware::terminate); }
    long foregroundRevision() {
        return foregroundRevision;
    }

    boolean canOpenMenu(boolean nearCenter) {
        return ready && (foregroundType == 1 || (foregroundType < 0 && nearCenter));
    }

    HardwareBroker motionHardware() {
        return uiActive && ready && !parked && !backupActive && foregroundType != 0 ? hardware : null;
    }

    void adaptiveMotion(boolean enabled) {
        onMain(() -> {
            if (hardware != null) {
                MotionDiagnostics.motionSettingChanged();
                hardware.adaptiveMotion(enabled);
            }
        });
    }

    boolean systemMenu() {
        return builtInApp && foregroundType == 0;
    }

    private void onHostRequest(int session, int kind, int value) {
        main.post(() -> {
            if (session != epoch) return;
            if (kind == 32) {
                notificationWake.popupChanged(value, generation, SystemClock.elapsedRealtime());
                return;
            }
            if (kind == 30) {
                if (value == idleWatchfaceToken) finishIdleWatchface(true, false);
                return;
            }
            if (kind == 29) {
                if (ambientLease != null && value == ambientToken) {
                    ambientFenceSeen = true;
                    main.removeCallbacks(finishAmbient);
                    // The guest may draw after its tick callback. Allow another display interval.
                    main.postDelayed(finishAmbient, generation == ambientBaseline ? 140 : 110);
                }
                return;
            }
            if (kind == 28) { context.getSharedPreferences("runtime",0).edit().putInt("worker",value).apply(); return; }
            if (kind == 26) { backgroundDeadline = value; refreshBackground(); return; }
            if (kind == 25) { context.getSharedPreferences("runtime",0).edit().remove("lastApp").apply(); return; }
            if (kind == 22) {
                phoneLease.cancelMatch();
                MotionDiagnostics.interrupt();
                foregroundRevision++;
                foregroundType = -1;
                setCurrentApp("");
                builtInApp = value == -1;
                if (hardware != null) {
                    hardware.ownerChanged();
                }
                context.getSharedPreferences("runtime",0).edit().putInt("lastApp",value).apply();
                return;
            }
            if (kind >= 10 && kind <= 12) {
                AlarmBridge.schedule(context, kind, value);
                if ((kind == 10 || kind == 12) && value > System.currentTimeMillis() / 1000) {
                    WatchPermissions.queue(context, WatchPermissions.ALARMS);
                    WatchPermissions.queue(context, WatchPermissions.NOTIFICATIONS);
                }
                return;
            }
            if (kind == 16) { context.getSharedPreferences("deadlines", 0).edit().putInt("snoozeId", value).apply(); return; }
            if (kind == 14 || kind == 15) {
                context.getSharedPreferences("deadlines", 0).edit().putInt("flags" + (kind == 14 ? 10 : 12), value & 3).apply(); return;
            }
            if (kind == 13) {
                AlarmBridge.dismiss(context);
                sleepPolicy.alarmDismissed(SystemClock.elapsedRealtime());
                updatePower();
                return;
            }
            if (kind >= 2 && kind <= 8 && hardware != null) {
                if (kind == 5 && value > 0 && uiActive) WatchPermissions.queue(context, WatchPermissions.MICROPHONE);
                hardware.request(kind, value);
                return;
            }
            if (kind != 1 || vibrator == null) return;
            if (value <= 0 || !desiredActive) {
                cancelPulse();
                return;
            }
            long now = SystemClock.elapsedRealtime();
            clearPendingPulse();
            if (now < mutedNotificationUntil && now >= sleepPolicy.alarmUntil()) {
                // A zero-length Pebble pattern still sends ON followed by OFF on the next tick.
                // Let that OFF cancel only the pending pulse, without muting longer app haptics.
                pendingPulse = () -> {
                    pendingPulse = null;
                    if (desiredActive) vibrate(value);
                };
                main.postDelayed(pendingPulse, 16);
            } else {
                vibrate(value);
            }
        });
    }

    void mutedNotification() {
        mutedNotificationUntil = SystemClock.elapsedRealtime() + 3000;
    }

    private void vibrate(int value) {
        guestVibrating = true;
        vibrator.vibrate(VibrationEffect.createOneShot(1000,
                vibrator.hasAmplitudeControl() ? Math.max(1, Math.min(255, value * 255 / 100)) :
                VibrationEffect.DEFAULT_AMPLITUDE));
    }

    private void clearPendingPulse() {
        if (pendingPulse != null) {
            main.removeCallbacks(pendingPulse);
            pendingPulse = null;
        }
    }

    private void cancelPulse() {
        clearPendingPulse();
        if (guestVibrating) {
            vibrator.cancel();
            guestVibrating = false;
        }
    }

    boolean backgroundProgressed(long previous) { return backgroundDeadline>0 && backgroundDeadline!=previous; }
    void refreshBackground() { onMain(()-> { if(context!=null && backgroundJobs==0) BackgroundJobs.schedule(context,uiActive || continuous ? 0 : backgroundDeadline); }); }
    private void setCurrentApp(String name) {
        if (currentApp.equals(name)) {
            return;
        }
        currentApp = name;
        if (!name.isEmpty()) {
            var preferences = context.getSharedPreferences(RuntimeService.PREFS, 0);
            if (!name.equals(preferences.getString(WatchOptions.ACTIVE_APP, ""))) {
                preferences.edit().putString(WatchOptions.ACTIVE_APP, name).apply();
            }
        }
        refreshAppSession();
    }

    void adaptiveSleep(boolean enabled) {
        if (adaptiveSleep == enabled) return;
        adaptiveSleep = enabled;
        if (!enabled) endPhoneBatch();
    }

    void sleepOptionsChanged() {
        onMain(() -> {
            if (context != null) {
                adaptiveSleep(context.getSharedPreferences(RuntimeService.PREFS, 0)
                        .getBoolean(WatchOptions.ADAPTIVE_SLEEP, false));
                refreshAppSession();
            }
        });
    }

    boolean appSession() {
        return appSession;
    }

    private void refreshAppSession() {
        if (context == null || GuestSessionService.keepRunning(context)) {
            appSession = false;
            return;
        }
        var allowed = context.getSharedPreferences(RuntimeService.PREFS, 0)
                .getStringSet(WatchOptions.RUNNING_APPS, java.util.Collections.emptySet());
        if (!SleepPolicy.selected(currentApp, allowed)) {
            if (appSession || continuous) {
                GuestSessionService.pause(context);
            }
        } else if (continuous) {
            appSession = true;
        } else if (uiActive && !blocked && !appSession) {
            try {
                appSession = true;
                WatchPermissions.queue(context, WatchPermissions.NOTIFICATIONS);
                GuestSessionService.start(context);
            } catch (RuntimeException error) {
                appSession = false;
                android.util.Log.w("PebbleRuntime", "App background session unavailable", error);
                toast("Reopen Pebble to start a background session");
            }
        }
    }

    boolean continuous() { return continuous; }
    void continuous(boolean value) { onMain(() -> {
        if (value && blocked) { GuestSessionService.pause(context); return; }
        if (!value) {
            appSession = false;
        }
        continuous=value;
        if (value) endPhoneBatch();
        refreshBackground(); updatePower();
    }); }
    void resourcesChanged() { onMain(() -> { if (hardware != null) hardware.budgetChanged(); renderPolicyChanged(); }); }
    void renderPolicyChanged() {
        onMain(() -> {
            if(context==null)return;
            PowerManager power=context.getSystemService(PowerManager.class);
            int interval=uiActive ? RenderPolicy.interval(context.getSharedPreferences("runtime",0).getString("renderMode",RenderPolicy.DEFAULT_MODE),power.isPowerSaveMode(),power.getCurrentThermalStatus()):100;
            command(s->s.frameInterval(interval));redraw();
        });
    }
    void active(boolean value) { onMain(() -> {
        if (uiActive != value) {
            warmResumeStarted = value && ready && parked ? SystemClock.elapsedRealtime() : -1;
            if (value) notificationWake.interactive(SystemClock.elapsedRealtime());
        }
        boolean entering = value && !uiActive;
        uiActive = value;
        if (entering) {
            endPhoneBatch();
            refreshAppSession();
        }
        if (value) {
            updatePower(ready ? 0 : null);
        }
        updateFrames();
        if (value) renderPolicyChanged();
        refreshBackground();
        if (hardware != null) hardware.active(value);
        if (!value) updatePower();
        if (value && remote == null && !bound && !blocked) bind();
    }); }

    private void endPhoneBatch() {
        phoneLease.cancelMatch();
        WatchAlerts.recheckBatch();
    }

    boolean backgroundWatchface() {
        return adaptiveSleep && ready && foregroundType == 1 && !uiActive && !continuous;
    }

    void recordPhoneFrame(boolean incoming, Wire.Frame frame) {
        PassiveDiagnostics.phoneFrame(incoming, frame, !desiredActive);
    }

    PhoneLease.MusicWrite grantIncomingTime(Object relay, Wire.Frame frame, boolean trackedPush) {
        PhoneLease.MusicWrite write = phoneLease.incoming(SystemClock.elapsedRealtime(), relay, frame,
                trackedPush, adaptiveSleep, ready, parked, backgroundWatchface());
        scheduleLeaseUpdate();
        return write;
    }

    void musicWritten(PhoneLease.MusicWrite write) {
        if (phoneLease.musicWritten(write)) onMain(this::finishMusicIfReady);
    }

    private void finishMusicIfReady() {
        // The guest may resume before the socket write finishes or vice versa.
        boolean running = desiredActive && !parked && backgroundWatchface();
        if (phoneLease.shortenMusic(SystemClock.elapsedRealtime(), running)) {
            PassiveDiagnostics.shortenedMusic();
            updatePower();
        }
    }

    PhoneLease.Reply grantOutgoingTime(Object relay, Wire.Frame frame) {
        PhoneLease.Reply reply = phoneLease.frame(SystemClock.elapsedRealtime(), relay, false, frame,
                adaptiveSleep, ready, parked, backgroundWatchface());
        scheduleLeaseUpdate();
        return reply;
    }

    void phoneBatchFallback() {
        phoneLease.cancelMatch();
    }

    void phoneReplyForwarded(PhoneLease.Reply reply) {
        // Commit the real reply before sending the next queued PUSH. Power stays on main.
        if (backgroundWatchface() && phoneLease.forwarded(SystemClock.elapsedRealtime(), reply)) {
            PassiveDiagnostics.shortenedAppMessage(reply.followUp());
            scheduleLeaseUpdate();
        }
    }

    void phoneDisconnected() {
        phoneLease.cancelMatch();
        lease(1500);
    }

    void alarmStarted(int kind) {
        if (!desiredActive) {
            PassiveDiagnostics.trigger(Metric.ALARM_WAKES);
        }
        onMain(() -> {
            long protectedMillis = sleepPolicy.alarmStarted(kind, SystemClock.elapsedRealtime());
            if (protectedMillis > 0) {
                lease(protectedMillis);
            } else {
                updatePower();
            }
        });
    }

    void lease(long milliseconds) {
        long until = SystemClock.elapsedRealtime()+Math.max(1,Math.min(30000,milliseconds));
        incomingLease.accumulateAndGet(until,Math::max);
        scheduleLeaseUpdate();
    }
    private void scheduleLeaseUpdate() {
        if (Looper.myLooper() == main.getLooper()) applyLease();
        else if (leasePosted.compareAndSet(false,true)) main.post(this::applyLease);
    }
    private void applyLease() {
        leasePosted.set(false);
        leaseUntil = Math.max(leaseUntil,incomingLease.getAndSet(0));
        updatePower();
    }
    private void updatePower() {
        updatePower(null);
    }
    private void updatePower(Integer refreshToken) {
        long now=SystemClock.elapsedRealtime();
        scopedLeases.values().removeIf(until->until<=now);
        long until = Math.max(Math.max(leaseUntil, installUntil), Math.max(bootUntil, sleepPolicy.alarmUntil()));
        // Shorter phone waits only release phone time. Include generic requests still queued for main.
        until = Math.max(until, Math.max(phoneLease.until(), incomingLease.get()));
        for(long deadline:scopedLeases.values()) until=Math.max(until,deadline);
        long remaining=until-now;
        boolean leased = remaining > 0;
        if (leased) {
            if (wake != null && (!wake.isHeld() || wakeThrough < until + 250 || wakeThrough > until + 1000)) {
                wake.acquire(remaining + 500);
                wakeThrough = until + 500;
            }
            if (scheduledExpiry == 0 || until < scheduledExpiry || until - scheduledExpiry > 250) {
                main.removeCallbacks(expireLease);
                main.postDelayed(expireLease, remaining);
                scheduledExpiry = until;
            }
        } else {
            if (scheduledExpiry != 0) {
                main.removeCallbacks(expireLease);
                scheduledExpiry = 0;
            }
            if (wake != null && wake.isHeld()) {
                wake.release();
            }
            wakeThrough = 0;
        }
        boolean value = uiActive || leased || continuous;
        if (value != desiredActive) {
            desiredActive = value;
            if (value) {
                HostServices.resuming();
                PassiveDiagnostics.resuming(uiActive, continuous, refreshToken != null);
            }
            if (!value) cancelPulse();
            if (value && refreshToken != null) {
                command(service -> service.activateAndRefresh(refreshToken));
            } else {
                command(service -> service.active(value));
            }
        } else if (value && refreshToken != null) {
            command(service -> service.refresh(refreshToken));
        }
    }
    void key(int key, boolean down) { command(s -> s.key(key,down)); }
    void touch(boolean down, int x, int y) { command(s -> s.touch(down,x,y)); }
    boolean eventLeaseActive() {return wake!=null && wake.isHeld();}
    boolean nativeReady() { return ready; }
    boolean nativeIsParked() { return parked; }
    boolean canDeferHistory() { return BuildConfig.FULL_EMULATION && ready && parked && !desiredActive; }
    void nativeSetActive(boolean value) { active(value); }
    void nativeHeartHistory(long[] history) {
        if (history == null || history.length > 86400 || history.length%2 != 0) return;
        synchronized (historyLock) {
            if (java.util.Arrays.equals(history,heartHistory)) return;
            heartHistory = history.clone(); sendHeartHistory(heartHistory);
        }
    }
    void nativeStepHistory(long[] history) {
        if(history==null || history.length>129600 || history.length%3!=0)return;
        synchronized(historyLock) {if(java.util.Arrays.equals(history,stepHistory))return;stepHistory=history.clone();sendHistory(stepHistory,true);}
    }
    private void sendHeartHistory(long[] history) {sendHistory(history,false);}
    private void sendHistory(long[] history,boolean steps) {
        IFirmware target = remote;
        if (target == null) {
            return;
        }
        io.execute(() -> {
            synchronized (historyLock) {
                if (remote != target || history != (steps ? stepHistory : heartHistory)) {
                    return;
                }
            }
            SharedMemory memory = null; ByteBuffer buffer = null;
            try {
                memory = SharedMemory.create("PebbleHeartHistory",Math.max(8,history.length*8));
                buffer = memory.mapReadWrite(); buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).asLongBuffer().put(history);
                SharedMemory.unmap(buffer); buffer = null;
                memory.setProtect(android.system.OsConstants.PROT_READ);
                SharedMemory immutable = memory;
                command(service -> {
                    if (service != target) {
                        return;
                    }
                    if (steps) {
                        service.stepHistory(immutable, history.length);
                    } else {
                        service.heartHistory(immutable, history.length);
                    }
                });
            } catch (android.system.ErrnoException ignored) {}
            finally { if (buffer != null) SharedMemory.unmap(buffer); if (memory != null) memory.close(); }
        });
    }
    void nativeSleep(long[] spans) { onMain(() -> { if(java.util.Arrays.equals(sleep,spans))return; sleep = spans == null ? null : spans.clone(); command(s -> s.sleep(sleep)); }); }
    void nativeRestoreSnooze(int id) { onMain(() -> { if (remote == null) pendingSnooze = id; else command(s -> s.restoreSnooze(id)); }); }
    void nativeCapabilities(int flags) {
        if (capabilities != flags) {
            capabilities = flags;
            command(service -> service.capabilities(flags));
        }
    }
    void nativeAccel(long time, int x, int y, int z, int tap) { command(s -> s.accel(time,x,y,z,tap)); }
    void nativeCompass(int heading, int status) { command(s -> s.compass(heading,status)); }
    void nativeCapture(short[] samples, int count) {
        if (count < 0 || count > 1024 || count > samples.length) return;
        byte[] bytes = new byte[count*2];
        for (int i = 0; i < count; i++) { bytes[2*i] = (byte)samples[i]; bytes[2*i+1] = (byte)(samples[i]>>8); }
        command(s -> s.capture(bytes,count));
    }
    int nativePlayback(short[] samples) {
        IFirmware service = remote;
        if (service != null && samples.length <= 1024) try {
            byte[] bytes = new byte[samples.length*2]; int count = service.playback(bytes);
            for (int i = 0; i < count; i++) samples[i] = (short)((bytes[2*i]&255) | (bytes[2*i+1]<<8));
            return count;
        } catch (RemoteException ignored) {}
        return 0;
    }
    void nativeWorkouts(long[] spans) { onMain(() -> { if(java.util.Arrays.equals(workouts,spans))return; workouts=spans==null ? null:spans.clone(); command(s->s.workouts(workouts)); }); }
    void hostHealthSnapshot(long[] v, long[] t, int zone, boolean style) {
        nativeSnapshot(null, v, t, zone, style);
    }
    void batteryChanged(int[] b) {
        if (b == null || b.length != 5) return;
        int[] next = b.clone();
        onMain(() -> {
            PassiveDiagnostics.battery(next);
            updateBattery(next);
        });
    }
    private void updateBattery(int[] next) {
        if (Arrays.equals(battery, next)) return;
        battery = next;
        if (values != null) command(service -> service.battery(next));
    }
    void nativeSnapshot(int[] b, long[] v, long[] t, int zone, boolean style) {
        int count = HealthStore.DAYS * HealthStore.METRICS;
        if ((b != null && b.length != 5) || v == null || v.length != count
                || t == null || t.length != count) return;
        int[] supplied = b == null ? null : b.clone();
        long[] nextValues = v.clone(), nextTimes = t.clone();
        onMain(() -> {
            // A battery broadcast can arrive while the health worker is posting to main.
            int[] next = supplied == null ? HostServices.batterySnapshot() : supplied;
            if (offset == zone && clock24 == style && Arrays.equals(values, nextValues)
                    && Arrays.equals(timestamps, nextTimes)) {
                updateBattery(next);
                return;
            }
            battery = next;
            values = nextValues;
            timestamps = nextTimes;
            offset = zone;
            clock24 = style;
            command(service -> service.snapshot(battery, values, timestamps, offset, clock24));
        });
    }
    long nativeCopyFrame(Bitmap destination) { return copyFrame(destination,-1); }
    long frameGeneration() {
        return generation;
    }

    void frameDrawn(long version) {
        if (version != lastDrawnVersion) {
            lastDrawnVersion = version;
            drawnFrames++;
            PassiveDiagnostics.frame();
        }
    }

    Bundle batteryDiagnostics(boolean ending) throws RemoteException {
        IFirmware service = remote;
        if (service == null || !ready) {
            return new Bundle();
        }
        long delivered = deliveredFrames;
        long drawn = drawnFrames;
        long appCpu = android.os.Process.getElapsedCpuTime();
        Bundle snapshot = service.diagnostics(ending);
        if (service != remote || !ready || snapshot == null || snapshot.isEmpty()) {
            return new Bundle();
        }
        snapshot.putLong(DiagnosticWire.DELIVERED, ending ? delivered : deliveredFrames);
        snapshot.putLong(DiagnosticWire.DRAWN, ending ? drawn : drawnFrames);
        snapshot.putLong(DiagnosticWire.APP_CPU_MS, ending ? appCpu : android.os.Process.getElapsedCpuTime());
        snapshot.putBoolean(DiagnosticWire.CONTINUOUS, continuous);
        return snapshot;
    }

    DisplayFrames.Frame presentFrame() {
        synchronized (frameLock) {
            return frames.present();
        }
    }

    long copyFrame(Bitmap destination,long previous) {
        synchronized(frameLock) {
            if (previous != generation) {
                copyCanvas.setBitmap(destination);
                copyCanvas.drawBitmap(frames.latestImage(), 0, 0, null);
            }
            return generation;
        }
    }
    boolean nativeInstall(byte[] archive) {
        CompletableFuture<Boolean> result = installAsync(archive);
        return !result.isDone() || result.getNow(false);
    }
    CompletableFuture<Boolean> installAsync(byte[] archive) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        synchronized (installLock) {
            if (archive == null || archive.length > 8*1024*1024 || !ready || remote == null || backupActive ||
                (pendingInstall != null && !pendingInstall.isDone())) { result.complete(false); return result; }
            pendingInstall = result;
            onMain(() -> {
                if (result.isDone()) return;
                installUntil = SystemClock.elapsedRealtime()+120000;
                updatePower();
                main.postDelayed(() -> result.complete(false),120000);
            });
            result.whenComplete((success,error) -> onMain(() -> {
                synchronized (installLock) { if (pendingInstall == result) installUntil = 0; }
                updatePower();
            }));
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                boolean accepted;
                try (ParcelFileDescriptor read = pipe[0]) { accepted = remote.install(read); }
                if (!accepted) { pipe[1].close(); result.complete(false); return result; }
                byte[] bytes = archive.clone();
                io.execute(() -> { try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) { out.write(bytes); }
                    catch (IOException error) { result.complete(false); } });
            } catch (IOException | RemoteException error) { result.complete(false); }
        }
        return result;
    }
    void install(Context supplied, Uri uri) {
        Context app = supplied.getApplicationContext();
        io.execute(() -> {
            try (InputStream in = app.getContentResolver().openInputStream(uri); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (in == null) throw new IOException("Cannot open file");
                byte[] bytes = new byte[16384]; int count;
                while ((count = in.read(bytes)) != -1) { if (out.size()+count > 8*1024*1024) throw new IOException("PBW exceeds 8 MB"); out.write(bytes,0,count); }
                if (!nativeInstall(out.toByteArray())) main.post(() -> toast("Firmware not ready or installer busy; try again"));
            } catch (IOException error) { main.post(() -> toast(error.getMessage())); }
        });
    }
    private void toast(String text) { if (context != null) Toast.makeText(context,text,Toast.LENGTH_LONG).show(); }
}
