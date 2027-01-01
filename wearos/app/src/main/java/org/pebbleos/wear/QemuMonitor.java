package org.pebbleos.wear;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** QMP over an app-private Unix socket. Commands have bounded replies. */
final class QemuMonitor implements Closeable, QemuInput.Sink {
    private static final String[] KEY_CODES = {"left", "up", "right", "down"};
    private final LocalSocket socket;
    private final BufferedReader input;
    private final Writer output;
    private int sequence;
    static LocalSocket connect(File path, java.lang.Process child) throws IOException {
        long end = SystemClock.elapsedRealtime() + 10000;
        IOException last = null;
        do {
            LocalSocket socket = new LocalSocket();
            try {
                socket.connect(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
                socket.setSoTimeout(5000);
                return socket;
            } catch (IOException e) { last = e; socket.close(); }
            if (!child.isAlive()) throw new IOException("ARM emulator exited (" + child.exitValue() + ")", last);
            SystemClock.sleep(20);
        } while (SystemClock.elapsedRealtime() < end);
        throw new IOException("ARM emulator socket timeout: " + path.getName(), last);
    }
    QemuMonitor(File path, java.lang.Process child) throws IOException {
        socket = connect(path, child);
        input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        output = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);
        try {
            if (!read().has("QMP")) throw new IOException("Missing QMP greeting");
            execute("qmp_capabilities", null);
        } catch (IOException e) { close(); throw e; }
    }
    private JSONObject read() throws IOException {
        String line = input.readLine();
        if (line == null || line.length() > 262144) throw new IOException("Invalid QMP reply");
        try { return new JSONObject(line); } catch (JSONException e) { throw new IOException(e); }
    }
    synchronized JSONObject execute(String command, JSONObject arguments) throws IOException {
        try {
            int id = ++sequence;
            JSONObject request = new JSONObject().put("execute", command).put("id", id);
            if (arguments != null) request.put("arguments", arguments);
            output.write(request + "\n");
            return reply(command, id);
        } catch (JSONException e) { throw new IOException(e); }
    }
    @Override public synchronized void key(int key, boolean down) throws IOException {
        int requestId = ++sequence;
        output.write("{\"execute\":\"input-send-event\",\"id\":" + requestId +
                ",\"arguments\":{\"events\":[{\"type\":\"key\",\"data\":{\"down\":" + down +
                ",\"key\":{\"type\":\"qcode\",\"data\":\"" + KEY_CODES[key] + "\"}}}]}}\n");
        reply("input-send-event", requestId);
    }
    static int absoluteCoordinate(int pixel) {
        // pebble_touch.c decodes floor(value * 260 / 32767). Aim at the centre of each pixel.
        return (2 * pixel + 1) * 32767 / (2 * DisplayGeometry.GUEST);
    }
    @Override public synchronized void touch(boolean down, int horizontal, int vertical) throws IOException {
        int requestId = ++sequence;
        output.write("{\"execute\":\"input-send-event\",\"id\":" + requestId +
                ",\"arguments\":{\"events\":[{\"type\":\"abs\",\"data\":{\"axis\":\"x\",\"value\":" +
                absoluteCoordinate(horizontal) + "}},{\"type\":\"abs\",\"data\":{\"axis\":\"y\",\"value\":" +
                absoluteCoordinate(vertical) + "}},{\"type\":\"btn\",\"data\":{\"button\":\"left\",\"down\":" +
                down + "}}]}}\n");
        reply("input-send-event", requestId);
    }
    private JSONObject reply(String command, int requestId) throws IOException {
        output.flush();
        for (int attempt = 0; attempt < 128; attempt++) {
            JSONObject response = read();
            if (response.optInt("id", -1) != requestId) {
                continue;
            }
            if (response.has("error")) {
                JSONObject error = response.optJSONObject("error");
                throw new IOException(error == null ? command : error.optString("desc", command));
            }
            return response;
        }
        throw new IOException("Too many QMP events");
    }
    @Override public void close() throws IOException { socket.close(); }
}
