package org.pebbleos.bridge;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/** A single resumable watch update. The caller owns both channel streams and their timeout. */
public final class UpdateWire {
    public static final String PATH = "/pebble/update/v1";
    private static final int MAGIC = 0x50425531;
    private static final long MAX_BYTES = 80L * 1024 * 1024;
    private static final int BUFFER_BYTES = 64 * 1024;
    private static final int MAX_MESSAGE_BYTES = 512;
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PARTIAL = Pattern.compile("pebble-update-[0-9a-f]{64}\\.partial\\.apk");
    private static final AtomicBoolean receiving = new AtomicBoolean();

    private UpdateWire() {}

    @FunctionalInterface
    public interface Stager {
        /** Verify the package and signer and take ownership of the complete APK before returning. */
        void stage(File apk, int version, String sha256) throws IOException;
    }

    public static String send(DataInputStream input, DataOutputStream output, InputStream apk,
                              int version, long length, String sha256, LongConsumer progress) throws IOException {
        validate(version, length, sha256);
        checkInterrupted();
        output.writeInt(MAGIC);
        output.writeInt(version);
        output.writeLong(length);
        output.writeUTF(sha256);
        output.flush();

        try {
            long offset = input.readLong();
            if (offset == -1) {
                throw new IOException(readMessage(input));
            }
            if (offset < 0 || offset > length) {
                throw new IOException("The watch returned an invalid update position.");
            }
            if (progress != null) {
                progress.accept(offset);
            }
            if (offset < length) {
                skipPrefix(apk, offset);
                transfer(apk, output, offset, length, progress);
                output.flush();
            }
            int result = input.readUnsignedByte();
            if (result != 0 && result != 1) {
                throw new IOException("The watch returned an invalid update response.");
            }
            String message = readMessage(input);
            if (result == 0) {
                throw new IOException(message);
            }
            return message;
        } catch (EOFException interrupted) {
            throw new IOException("Update transfer interrupted. Retry to resume.", interrupted);
        }
    }

    public static void receive(DataInputStream input, DataOutputStream output, File directory,
                               int installedVersion, Stager stager) throws IOException {
        boolean acquired = false;
        boolean accepted = false;
        try {
            checkInterrupted();
            if (input.readInt() != MAGIC) {
                throw new IOException("Unsupported watch update format.");
            }
            int version = input.readInt();
            long length = input.readLong();
            if (input.readUnsignedShort() != 64) {
                throw new IOException("Invalid update checksum.");
            }
            byte[] encoded = new byte[64];
            input.readFully(encoded);
            String sha256 = new String(encoded, StandardCharsets.US_ASCII);
            validate(version, length, sha256);
            acquired = receiving.compareAndSet(false, true);
            if (!acquired) {
                throw new IOException("Another watch update is in progress.");
            }
            File partial = partialFile(directory, version, length, sha256);
            if (version <= installedVersion) {
                Files.deleteIfExists(partial.toPath());
                throw new IOException("The watch already has this version or a newer one.");
            }
            long offset = prepare(directory, partial, length);
            output.writeLong(offset);
            output.flush();
            accepted = true;
            if (offset < length) {
                try (FileOutputStream file = new FileOutputStream(partial, true)) {
                    transfer(input, file, offset, length, null);
                    file.getFD().sync();
                }
            }
            checkInterrupted();
            if (partial.length() != length || !sha256.equals(sha256(partial))) {
                Files.deleteIfExists(partial.toPath());
                throw new IOException("Update checksum mismatch. Retry to send a fresh copy.");
            }
            checkInterrupted();
            try {
                stager.stage(partial, version, sha256);
            } finally {
                Files.deleteIfExists(partial.toPath());
            }
        } catch (IOException | RuntimeException error) {
            IOException failure = error instanceof IOException cause ? cause :
                    new IOException("The watch could not prepare the update.", error);
            try {
                if (accepted) {
                    output.writeByte(0);
                } else {
                    output.writeLong(-1);
                }
                writeMessage(output, failure.getMessage());
            } catch (IOException disconnected) {
                if (failure != disconnected) {
                    failure.addSuppressed(disconnected);
                }
            }
            throw failure;
        } finally {
            if (acquired) {
                receiving.set(false);
            }
        }
        output.writeByte(1);
        writeMessage(output, "Update transferred. Confirm installation on your watch.");
    }

    private static void validate(int version, long length, String sha256) throws IOException {
        if (version <= 0) {
            throw new IOException("Invalid watch update version.");
        }
        if (length < 4 || length > MAX_BYTES) {
            throw new IOException("Invalid watch update size. The limit is 80 MiB.");
        }
        if (sha256 == null || !DIGEST.matcher(sha256).matches()) {
            throw new IOException("Invalid update checksum.");
        }
    }

    private static File partialFile(File directory, int version, long length, String sha256) {
        String metadata = version + ":" + length + ":" + sha256;
        String key = hex(digest().digest(metadata.getBytes(StandardCharsets.US_ASCII)));
        return new File(directory, "pebble-update-" + key + ".partial.apk");
    }

    private static long prepare(File directory, File partial, long length) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create watch update storage.");
        }
        File[] files = directory.listFiles((parent, name) -> PARTIAL.matcher(name).matches());
        if (files == null) {
            throw new IOException("Cannot read watch update storage.");
        }
        for (File file : files) {
            if (!file.equals(partial) || Files.isSymbolicLink(file.toPath()) ||
                    !file.isFile() || file.length() > length) {
                Files.deleteIfExists(file.toPath());
            }
        }
        return partial.length();
    }

    private static void skipPrefix(InputStream input, long remaining) throws IOException {
        byte[] buffer = null;
        while (remaining > 0) {
            checkInterrupted();
            long skipped = input.skip(remaining);
            if (skipped == 0) {
                if (buffer == null) {
                    buffer = new byte[BUFFER_BYTES];
                }
                skipped = input.read(buffer, 0, (int) Math.min(remaining, buffer.length));
            }
            if (skipped <= 0 || skipped > remaining) {
                throw new IOException("The update file is incomplete. Download it again.");
            }
            remaining -= skipped;
        }
    }

    private static void transfer(InputStream input, OutputStream output, long position, long length,
                                 LongConsumer progress) throws IOException {
        byte[] buffer = new byte[BUFFER_BYTES];
        while (position < length) {
            checkInterrupted();
            int count = input.read(buffer, 0, (int) Math.min(buffer.length, length - position));
            if (count <= 0) {
                throw new EOFException("Update transfer interrupted. Retry to resume.");
            }
            output.write(buffer, 0, count);
            position += count;
            if (progress != null) {
                progress.accept(position);
            }
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Update transfer interrupted. Retry to resume.");
        }
    }

    public static String sha256(File file) throws IOException {
        MessageDigest digest = digest();
        byte[] buffer = new byte[BUFFER_BYTES];
        try (InputStream input = new FileInputStream(file)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkInterrupted();
                digest.update(buffer, 0, count);
            }
        }
        return hex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value >> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    private static void writeMessage(DataOutputStream output, String message) throws IOException {
        if (message == null || message.trim().isEmpty()) {
            message = "The watch could not prepare the update. Please retry.";
        }
        byte[] bytes = message.substring(0, Math.min(160, message.length())).getBytes(StandardCharsets.UTF_8);
        output.writeShort(bytes.length);
        output.write(bytes);
        output.flush();
    }

    private static String readMessage(DataInputStream input) throws IOException {
        int size = input.readUnsignedShort();
        if (size == 0 || size > MAX_MESSAGE_BYTES) {
            throw new IOException("Invalid watch update response.");
        }
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
