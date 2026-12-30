package org.pebbleos.phone;

import android.app.*;
import android.content.*;
import android.os.IBinder;
import android.os.SystemClock;
import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.*;
import org.pebbleos.bridge.Wire;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Session-local buffering only: a broken transport always gets a fresh Pebble handshake. */
public final class RelayService extends Service {
    private static final String STARTING = "Getting your phone ready…";
    private static final String READY = "Ready for the Pebble app";
    private static final String OFF = "Phone connection is off";
    private static final String RESTORE = "Open Pebble Full to restore the phone connection.";
    private static volatile RelayService active;
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final Object changed = new Object();
    private final AtomicBoolean serving = new AtomicBoolean();
    private volatile CapabilityInfo available;
    private volatile ServerSocket server;
    private volatile Session current;
    private volatile boolean stopped;
    private int failures;
    private long retryAt;
    private static final Wire.Frame END = new Wire.Frame(-1, new byte[0]);

    static boolean restoreIfEnabled(Context context) {
        if (!context.getSharedPreferences("bridge", 0).getBoolean("relay", false)) {
            return false;
        }
        RelayService service = active;
        if (service != null && !service.stopped) {
            service.ensureListening();
            return true;
        }
        try {
            status(context, STARTING);
            enable(context, true);
            return true;
        } catch (IllegalStateException | SecurityException error) {
            status(context, RESTORE);
            android.util.Log.w("PebbleRelay", "Could not restore the phone connection", error);
            return false;
        }
    }

    static boolean retry(Context context) {
        if (!restoreIfEnabled(context)) {
            return false;
        }
        RelayService service = active;
        if (service != null) {
            synchronized (service.changed) {
                service.retryAt = 0;
                service.failures = 0;
                Session session = service.current;
                if (session != null && !isLinked()) {
                    session.close();
                }
                service.changed.notifyAll();
            }
        }
        return true;
    }

    static boolean isListening() {
        RelayService service = active;
        ServerSocket listener = service == null ? null : service.server;
        return listener != null && !service.stopped && listener.isBound() && !listener.isClosed();
    }

    static boolean hasClient() {
        RelayService service = active;
        Session session = service == null ? null : service.current;
        return session != null && !service.stopped && !session.closed && !session.socket.isClosed();
    }

    static boolean isLinked() {
        RelayService service = active;
        Session session = service == null ? null : service.current;
        if (session == null || !session.linked || session.closed || service.stopped) {
            return false;
        }
        SharedPreferences prefs = service.getSharedPreferences("bridge", 0);
        return prefs.getBoolean("relay", false) && session.node.equals(prefs.getString("watch", ""));
    }

    static void enable(Context context, boolean enabled) {
        SharedPreferences prefs = context.getSharedPreferences("bridge", 0);
        boolean previouslyEnabled = prefs.getBoolean("relay", false);
        if (previouslyEnabled != enabled) {
            prefs.edit().putBoolean("relay", enabled).putBoolean("linked", false)
                    .putString("relayStatus", enabled ? STARTING : OFF).apply();
        }
        Intent intent = new Intent(context, RelayService.class);
        if (enabled) {
            try {
                context.startForegroundService(intent);
            } catch (RuntimeException error) {
                prefs.edit().putBoolean("relay", previouslyEnabled).apply();
                throw error;
            }
        } else {
            context.stopService(intent);
        }
    }

    private static void status(Context context, String message) {
        context.getSharedPreferences("bridge", 0).edit().putString("relayStatus", message)
                .putBoolean("linked", false).putLong("statusAt", System.currentTimeMillis()).apply();
    }

    private final CapabilityClient.OnCapabilityChangedListener capabilities = info -> {
        synchronized (changed) {
            available = info;
            Session session = current;
            if (session != null && session.node != null &&
                    info.getNodes().stream().noneMatch(node -> node.getId().equals(session.node))) {
                session.close();
            }
            changed.notifyAll();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("relay","Pebble watch connection",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        startForeground(1,new Notification.Builder(this,"relay").setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Pebble Full").setContentText("Your watch connection is on")
            .setLocalOnly(true).setOngoing(true).setContentIntent(open).build());
        active = this;
        Wearable.getCapabilityClient(this).addListener(capabilities, "pebble_firmware")
                .addOnFailureListener(error -> android.util.Log.w("PebbleRelay", "Cannot monitor watch availability", error));
    }

    private void ensureListening() {
        if (!stopped && serving.compareAndSet(false, true)) {
            status(this, STARTING);
            io.execute(this::serve);
        }
    }

    private void serve() {
        try (ServerSocket listener = new ServerSocket()) {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(Wire.LOOPBACK_HOST, Wire.PORT), 1);
            synchronized (changed) {
                if (stopped) {
                    return;
                }
                server = listener;
                status(this, READY);
            }
            while (!stopped) {
                try (Session session = new Session(listener.accept())) {
                    synchronized (changed) {
                        if (stopped) {
                            return;
                        }
                        current = session;
                        status(this, "Pebble is connecting to your watch…");
                    }
                    runSession(session);
                } finally {
                    current = null;
                    // A disconnected client interrupts its own handshake, never the next accept.
                    Thread.interrupted();
                }
            }
        } catch (IOException error) {
            if (!stopped) {
                android.util.Log.w("PebbleRelay", "Could not listen for Pebble", error);
            }
        } finally {
            synchronized (changed) {
                server = null;
                serving.set(false);
                if (!stopped) {
                    status(this, "Couldn’t start the phone connection. Close other Pebble bridges and retry.");
                }
            }
        }
    }

    private void runSession(Session session) {
        String message = READY;
        try {
            session.socket.setTcpNoDelay(true);
            session.relay();
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } catch (Exception error) {
            if (!session.closed) {
                message = error instanceof PairingException
                        ? error.getMessage() : "Couldn’t reach your watch. Open Pebble Full on it and retry.";
                synchronized (changed) {
                    retryAt = SystemClock.elapsedRealtime() + Math.min(4000L, 500L << Math.min(3, failures++));
                }
            }
        } finally {
            session.close();
            synchronized (changed) {
                if (!stopped) {
                    status(this, session.unsupportedFrames ? "Check your Pebble app version. Its connection format was not recognised." : message);
                }
            }
        }
    }

    private static final class PairingException extends IOException {
        PairingException(String message) {
            super(message);
        }
    }

    private final class Session implements AutoCloseable {
        private final Socket socket;
        private final Thread owner = Thread.currentThread();
        private final ArrayBlockingQueue<Wire.Frame> queue = new ArrayBlockingQueue<>(32);
        private volatile ChannelClient.Channel channel;
        private volatile String node;
        private volatile boolean ready, linked, closed, unsupportedFrames;

        Session(Socket socket) {
            this.socket = socket;
        }

        private Node watch() throws Exception {
            CapabilityInfo previous = available;
            CapabilityInfo snapshot = Tasks.await(Wearable.getCapabilityClient(RelayService.this)
                    .getCapability("pebble_firmware", CapabilityClient.FILTER_REACHABLE), 5, TimeUnit.SECONDS);
            long end = SystemClock.elapsedRealtime() + 20000;
            synchronized (changed) {
                if (available == previous) {
                    available = snapshot;
                }
                while (!closed && !stopped) {
                    String selected = getSharedPreferences("bridge", 0).getString("watch", "");
                    if (selected.isEmpty() && available.getNodes().size() > 1) {
                        throw new PairingException("Choose a watch in Pebble Full.");
                    }
                    for (Node candidate : available.getNodes()) {
                        if (selected.isEmpty() || candidate.getId().equals(selected)) {
                            node = candidate.getId();
                            return candidate;
                        }
                    }
                    long remaining = end - SystemClock.elapsedRealtime();
                    if (remaining <= 0) {
                        throw new PairingException("Open Pebble Full on your watch and check its phone connection.");
                    }
                    status(RelayService.this, "Pebble is ready. Waiting for your watch…");
                    changed.wait(remaining);
                }
            }
            throw new InterruptedException();
        }

        private void readPhone() {
            try {
                Wire.Frame frame;
                while ((frame = Wire.read(socket.getInputStream())) != null) {
                    queue.put(frame);
                }
                if (ready) {
                    queue.put(END);
                    return;
                }
            } catch (SocketException | EOFException | InterruptedException disconnected) {
                // The client can leave while Wear OS is still opening the channel.
            } catch (IOException invalidFrame) {
                unsupportedFrames = true;
            }
            close();
        }

        private void relay() throws Exception {
            Future<?> reader = io.submit(this::readPhone);
            try {
                synchronized (changed) {
                    while (!closed && retryAt > SystemClock.elapsedRealtime()) {
                        changed.wait(Math.max(1, retryAt - SystemClock.elapsedRealtime()));
                    }
                }
                Node selected = watch();
                synchronized (changed) {
                    if (closed) {
                        return;
                    }
                    status(RelayService.this, "Starting Pebble on " + selected.getDisplayName() + "…");
                }
                ChannelClient client = Wearable.getChannelClient(RelayService.this);
                var opening = client.openChannel(node, Wire.PATH);
                ChannelClient.Channel opened;
                try {
                    opened = Tasks.await(opening, 10, TimeUnit.SECONDS);
                } catch (InterruptedException | TimeoutException error) {
                    opening.addOnSuccessListener(client::close);
                    throw error;
                }
                synchronized (changed) {
                    if (closed) {
                        client.close(opened);
                        return;
                    }
                    channel = opened;
                }
                try (InputStream incoming = Tasks.await(client.getInputStream(opened), 10, TimeUnit.SECONDS);
                     OutputStream outgoing = Tasks.await(client.getOutputStream(opened), 10, TimeUnit.SECONDS)) {
                    Future<Wire.Frame> handshake = io.submit(() -> Wire.read(incoming));
                    Wire.Frame hello;
                    try {
                        hello = handshake.get(Wire.STARTUP_WAIT_MS + 15_000L, TimeUnit.MILLISECONDS);
                    } finally {
                        handshake.cancel(true);
                    }
                    if (hello == null) {
                        throw new PairingException("Open Pebble Full on your watch and check its phone connection.");
                    }
                    if (hello.protocol() != Wire.HELLO || hello.payload().length != 1 || hello.payload()[0] != Wire.VERSION) {
                        throw new PairingException("Install compatible versions of Pebble Full on your phone and watch.");
                    }
                    ready = true;
                    Future<?> reverse = io.submit(() -> readWatch(incoming, selected));
                    try {
                        while (!closed) {
                            Wire.Frame frame = queue.take();
                            if (frame == END) {
                                break;
                            }
                            frame.write(outgoing);
                        }
                    } finally {
                        reverse.cancel(true);
                    }
                }
            } finally {
                reader.cancel(true);
            }
        }

        private void readWatch(InputStream incoming, Node selected) {
            try {
                Wire.Frame first = Wire.read(incoming);
                if (first == null) {
                    return;
                }
                OutputStream toPebble = socket.getOutputStream();
                first.write(toPebble);
                synchronized (changed) {
                    SharedPreferences prefs = getSharedPreferences("bridge", 0);
                    String target = prefs.getString("watch", "");
                    if (closed || stopped || !prefs.getBoolean("relay", false)
                            || (!target.isEmpty() && !node.equals(target))) {
                        return;
                    }
                    linked = true;
                    retryAt = 0;
                    failures = 0;
                    var editor = prefs.edit();
                    if (target.isEmpty()) {
                        editor.putString("watch", node).putString("watchName", selected.getDisplayName());
                    }
                    editor.putBoolean("linked", true).putBoolean("pebbleAdded", true).putBoolean("pebbleConfirmed", true)
                            .putString("relayStatus", "Connected to " + selected.getDisplayName())
                            .putLong("statusAt", System.currentTimeMillis()).remove("lastError").apply();
                }
                Wire.pump(incoming, toPebble, frame -> {});
            } catch (IOException disconnected) {
                // Either side can close the connection.
            } finally {
                close();
            }
        }

        @Override public void close() {
            synchronized (changed) {
                if (closed) {
                    return;
                }
                closed = true;
                if (Thread.currentThread() != owner) {
                    owner.interrupt();
                }
                changed.notifyAll();
            }
            try {
                socket.close();
            } catch (IOException ignored) {}
            if (channel != null) {
                Wearable.getChannelClient(RelayService.this).close(channel);
            }
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!getSharedPreferences("bridge", 0).getBoolean("relay", false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureListening();
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        synchronized (changed) {
            stopped = true;
            if (active == this) {
                active = null;
            }
            if (current != null) {
                current.close();
            }
            if (server != null) {
                try {
                    server.close();
                } catch (IOException ignored) {}
            }
        }
        Wearable.getCapabilityClient(this).removeListener(capabilities, "pebble_firmware");
        io.shutdownNow();
        boolean enabled = getSharedPreferences("bridge", 0).getBoolean("relay", false);
        status(this, enabled ? RESTORE : OFF);
        super.onDestroy();
    }
}
