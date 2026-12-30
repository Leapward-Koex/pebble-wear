package org.pebbleos.bridge;

import java.io.*;
import java.util.function.IntConsumer;

public final class BackupWire {
    public static final String PATH = "/pebble/backup/v1";
    public static final String SCHEMA = "backupSchema";
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 40 * 1024 * 1024;
    private static final int BACKUP = 0x50424231;
    private static final int RESTORE = 0x50425231;
    private static final int COMMIT = 0x434d5431;
    private static final int READY = 1;
    private static final int COMPLETE = 2;
    private static final int ERROR = 0;

    private BackupWire() {}

    public interface Watch {
        void snapshot(File target) throws IOException;
        void prepare(File source) throws IOException;
        void commit() throws IOException;
    }

    public static void verify(File archive) throws IOException {
        BackupSettings.decode(BackupArchive.extract(archive, null, null, null));
    }

    public static String backup(DataInputStream input, DataOutputStream output, File target, IntConsumer progress)
            throws IOException {
        if (!target.createNewFile()) {
            throw new IOException("Backup destination already exists.");
        }
        boolean saved = false;
        try {
            output.writeInt(BACKUP);
            output.flush();
            expect(input, READY);
            receive(input, target, checkedLength(input.readInt()), progress);
            verify(target);
            signal(output, COMPLETE);
            saved = true;
            return "Backup verified and saved.";
        } finally {
            if (!saved) {
                target.delete();
            }
        }
    }

    public static String restore(DataInputStream input, DataOutputStream output, File source, IntConsumer progress)
            throws IOException {
        verify(source);
        int length = checkedLength(source.length());
        output.writeInt(RESTORE);
        output.writeInt(length);
        output.flush();
        expect(input, READY);
        send(output, source, length, progress);
        expect(input, READY);
        checkInterrupted();
        output.writeInt(COMMIT);
        output.flush();
        try {
            expect(input, COMPLETE);
        } catch (EOFException interrupted) {
            throw new IOException("Restore sent. Check the watch before trying again.", interrupted);
        }
        return "Backup restored. Pebble is restarting.";
    }

    public static void serve(DataInputStream input, DataOutputStream output, File temporary, Watch watch)
            throws IOException {
        boolean sending = false;
        try {
            int action = input.readInt();
            if (action == BACKUP) {
                watch.snapshot(temporary);
                int length = checkedLength(temporary.length());
                sending = true;
                output.writeByte(READY);
                output.writeInt(length);
                send(output, temporary, length, null);
                // Keep the channel open until the phone has received and verified the entire archive.
                expect(input, COMPLETE);
            } else if (action == RESTORE) {
                int length = checkedLength(input.readInt());
                signal(output, READY);
                receive(input, temporary, length, null);
                watch.prepare(temporary);
                signal(output, READY);
                if (input.readInt() != COMMIT) {
                    throw new IOException("Restore was not confirmed.");
                }
                checkInterrupted();
                watch.commit();
                signal(output, COMPLETE);
            } else {
                throw new IOException("Unsupported backup request.");
            }
        } catch (IOException | RuntimeException failure) {
            if (!sending) {
                String message = failure instanceof IOException ? failure.getMessage() : null;
                if (message == null || message.length() > 256 || message.contains("/")) {
                    message = "The watch could not complete this backup request.";
                }
                try {
                    output.writeByte(ERROR);
                    output.writeUTF(message);
                    output.flush();
                } catch (IOException ignored) {
                    // The peer may already have disconnected.
                }
            }
            throw failure;
        } finally {
            temporary.delete();
        }
    }

    private static void signal(DataOutputStream output, int code) throws IOException {
        output.writeByte(code);
        output.flush();
    }

    private static void expect(DataInputStream input, int code) throws IOException {
        int response = input.readUnsignedByte();
        if (response == ERROR) {
            throw new IOException(input.readUTF());
        }
        if (response != code) {
            throw new IOException("Invalid backup response.");
        }
    }

    private static int checkedLength(long length) throws IOException {
        if (length < 32 || length > MAX_BYTES) {
            throw new IOException("Invalid backup size.");
        }
        return (int) length;
    }

    private static void receive(DataInputStream input, File target, int length, IntConsumer progress) throws IOException {
        try (var file = new FileOutputStream(target)) {
            transfer(input, file, length, progress);
            file.getFD().sync();
        }
    }

    private static void send(DataOutputStream output, File source, int length, IntConsumer progress) throws IOException {
        try (var file = new FileInputStream(source)) {
            transfer(file, output, length, progress);
            output.flush();
        }
    }

    private static void transfer(InputStream input, OutputStream output, int length, IntConsumer progress)
            throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int complete = 0;
        int previous = -1;
        while (complete < length) {
            checkInterrupted();
            int count = input.read(buffer, 0, Math.min(buffer.length, length - complete));
            if (count <= 0) {
                throw new IOException("Backup transfer interrupted.");
            }
            output.write(buffer, 0, count);
            complete += count;
            int percent = (int) (100L * complete / length);
            if (progress != null && previous != percent) {
                progress.accept(percent);
                previous = percent;
            }
        }
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Backup cancelled.");
        }
    }
}
