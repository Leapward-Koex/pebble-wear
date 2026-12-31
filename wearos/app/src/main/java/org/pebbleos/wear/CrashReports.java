package org.pebbleos.wear;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;

import static org.pebbleos.bridge.WatchOptions.REPORT_BYTES;
import static org.pebbleos.bridge.WatchOptions.REPORT_COUNT;

/** Only the watch UI process owns this file. Newest report first, one bounded Data Layer reply. */
final class CrashReports {
    private static final String FILE = "pebble-crashes";

    static synchronized ArrayList<String> read(Path directory) throws IOException {
        var reports = new ArrayList<String>();
        Path path = directory.resolve(FILE);
        if (!Files.exists(path)) return reports;
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            int count = in.readUnsignedByte();
            if (count > REPORT_COUNT) throw new IOException("Invalid report count");
            for (int i = 0; i < count; i++) {
                int length = in.readInt();
                if (length <= 0 || length > REPORT_BYTES) throw new IOException("Invalid report size");
                byte[] bytes = new byte[length];
                in.readFully(bytes);
                reports.add(new String(bytes, StandardCharsets.UTF_8));
            }
        }
        return reports;
    }

    static synchronized void save(Path directory, String report) throws IOException {
        ArrayList<String> reports;
        try { reports = read(directory); }
        catch (IOException corrupt) { reports = new ArrayList<>(); }
        reports.add(0, report);
        int count = Math.min(reports.size(), REPORT_COUNT);
        Path temp = directory.resolve(FILE + ".tmp");
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeByte(count);
                for (int i = 0; i < count; i++) {
                    byte[] bytes = reports.get(i).getBytes(StandardCharsets.UTF_8);
                    if (bytes.length == 0 || bytes.length > REPORT_BYTES) throw new IOException("Invalid report size");
                    out.writeInt(bytes.length);
                    out.write(bytes);
                }
            }
            Files.move(temp, directory.resolve(FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }

    static synchronized void clear(Path directory) throws IOException {
        Files.deleteIfExists(directory.resolve(FILE + ".tmp"));
        Files.deleteIfExists(directory.resolve(FILE));
    }
}
