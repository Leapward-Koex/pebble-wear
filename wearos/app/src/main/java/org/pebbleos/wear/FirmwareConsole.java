package org.pebbleos.wear;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * The tail of the shared mapping holds the last console bytes. The watch UI can
 * still read them after :firmware dies, without disk writes or IPC per line.
 */
final class FirmwareConsole {
    private static final int CAPACITY = 16 * 1024;
    static final int BYTES = Integer.BYTES + CAPACITY;
    private final ByteBuffer data;

    FirmwareConsole(ByteBuffer mapping) {
        ByteBuffer view = mapping.duplicate();
        view.position(view.capacity() - BYTES);
        data = view.slice().order(ByteOrder.nativeOrder());
    }

    // Serialize the two readers (QEMU output and the firmware console). Publish
    // the cursor last. Bit CAPACITY distinguishes a full ring from a new one.
    synchronized void append(String line) {
        if (line.length() > 2048) line = line.substring(0, 2048) + "…";
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        int cursor = data.getInt(0);
        int offset = cursor % CAPACITY;
        int first = Math.min(bytes.length, CAPACITY - offset);
        data.position(Integer.BYTES + offset);
        data.put(bytes, 0, first);
        if (first < bytes.length) {
            data.position(Integer.BYTES);
            data.put(bytes, first, bytes.length - first);
        }
        int next = cursor + bytes.length;
        data.putInt(0, next >= CAPACITY * 2 ? next - CAPACITY : next);
    }

    String snapshot() {
        ByteBuffer view = data.duplicate().order(ByteOrder.nativeOrder());
        int cursor = view.getInt(0);
        if (cursor <= 0 || cursor >= CAPACITY * 2) return "";
        byte[] bytes = new byte[Math.min(cursor, CAPACITY)];
        int start = Math.max(0, cursor - CAPACITY);
        view.position(Integer.BYTES + start);
        view.get(bytes, 0, bytes.length - start);
        view.position(Integer.BYTES);
        view.get(bytes, bytes.length - start, start);
        int skip = 0;
        if (cursor >= CAPACITY) {
            // The oldest line may start midway through a UTF-8 character.
            while (skip < bytes.length && bytes[skip++] != '\n') {}
        }
        return new String(bytes, skip, bytes.length - skip, StandardCharsets.UTF_8);
    }

    static boolean isFault(String line) {
        return line.contains("App fault!") || line.contains("Worker fault!") ||
                line.contains("*** PANIC") || line.contains("Stack overflow [task:") ||
                line.contains("Watchface crashed") || line.contains("Starting core dump") ||
                line.contains("Fault_Handler!") || line.contains("Memory Management Failure!");
    }
}
