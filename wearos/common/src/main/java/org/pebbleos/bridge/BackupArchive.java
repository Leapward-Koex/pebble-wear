package org.pebbleos.bridge;

import java.io.*;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/** A single bounded flash image and opaque settings. No file names come from the sender. */
public final class BackupArchive {
    public static final int FLASH_BYTES = 32 * 1024 * 1024;
    private static final int MAX_SETTINGS = 128 * 1024;
    private static final int MAGIC = 0x50424642;
    private static final int BUFFER_BYTES = 64 * 1024;
    private static final String PREVIEW_43_KERNEL = "de8da1ea2a157f3a5da98852b5f1bf59d2c38fd11bd2be774201dccd33319171";
    private static final String PREVIEW_55_KERNEL = "cb373410e501feaa73780f6796bfab5fce044072243e8ad3732c37bc00d56938";
    private static final String PREVIEW_63_KERNEL = "035f64f0ddd83c3d4b135dcb3c77847792606d766daad970f70ddfe103423ce9";
    private static final String PREVIEW_65_KERNEL = "5456d5d8319d7a6fe342840d679fcb69851d1de668aecfec5725dd17f64b2bae";
    private static final String HEALTH_SYNC_KERNEL = "3f189a0e4f449b86f1e0a9ee9a84b1ca4fe13777b629a6b2fcf9f2c6e001e8bd";
    private static final String PREVIEW_FLASH = "1ec7f60be669323db5e0a69ca19183116a85cb5fd5ecbb47deb8e29451a1ffc8";

    private BackupArchive() {}

    public static void write(File archive, File flash, String kernelHash, String flashHash, byte[] settings)
            throws IOException {
        if (flash.length() != FLASH_BYTES || settings.length > MAX_SETTINGS
                || !validHash(kernelHash) || !validHash(flashHash)) {
            throw new IOException("Invalid Pebble snapshot.");
        }
        MessageDigest checksum = digest();
        Deflater compressor = new Deflater(Deflater.BEST_SPEED);
        try (var source = new FileInputStream(flash);
             var file = new FileOutputStream(archive);
             var header = new DataOutputStream(new DigestOutputStream(file, checksum));
             var compressed = new DeflaterOutputStream(header, compressor, BUFFER_BYTES)) {
            file.write(new byte[32]);
            header.writeInt(MAGIC);
            header.writeInt(BackupWire.VERSION);
            header.writeUTF(kernelHash);
            header.writeUTF(flashHash);
            header.writeInt(settings.length);
            header.write(settings);
            copyFlash(source, compressed);
            compressed.finish();
            file.getChannel().position(0);
            file.write(checksum.digest());
            file.getFD().sync();
        } finally {
            compressor.end();
        }
    }

    /** An optional migration must be enabled by the installed guest's manifest. */
    public static byte[] extract(File archive, File staging, String kernelHash, String flashHash,
                                 String... compatibleBackupKernels) throws IOException {
        if (archive.length() < 32 || archive.length() > BackupWire.MAX_BYTES) {
            throw new IOException("Invalid backup size.");
        }
        MessageDigest checksum = digest();
        try (var file = new FileInputStream(archive);
             var header = new DataInputStream(new DigestInputStream(file, checksum))) {
            byte[] expected = new byte[32];
            new DataInputStream(file).readFully(expected);
            if (header.readInt() != MAGIC || header.readInt() != BackupWire.VERSION) {
                throw new IOException("Unsupported Pebble Full backup format.");
            }
            String kernel = header.readUTF();
            String template = header.readUTF();
            boolean kernelMatches = kernel.equals(kernelHash)
                    || ((PREVIEW_43_KERNEL.equals(kernel) || PREVIEW_55_KERNEL.equals(kernel)
                            || PREVIEW_63_KERNEL.equals(kernel) || PREVIEW_65_KERNEL.equals(kernel)
                            || HEALTH_SYNC_KERNEL.equals(kernel))
                        && PREVIEW_FLASH.equals(template) && validHash(kernelHash)
                        && compatibleBackupKernels != null && Arrays.asList(compatibleBackupKernels).contains(kernel));
            if (!validHash(kernel) || !validHash(template)
                    || (staging != null && (!template.equals(flashHash) || !kernelMatches))) {
                throw new IOException("Backup requires a different Pebble firmware.");
            }
            int length = header.readInt();
            if (length < 0 || length > MAX_SETTINGS) {
                throw new IOException("Invalid backup settings length.");
            }
            byte[] settings = new byte[length];
            header.readFully(settings);
            Inflater inflater = new Inflater();
            try (var unpacked = new InflaterInputStream(header, inflater, BUFFER_BYTES);
                 var target = staging == null ? null : new FileOutputStream(staging)) {
                copyFlash(unpacked, target);
                if (!inflater.finished() || inflater.getRemaining() != 0 || header.read() != -1
                        || !MessageDigest.isEqual(expected, checksum.digest())) {
                    throw new IOException("Backup integrity check failed.");
                }
                if (target != null) {
                    target.getFD().sync();
                }
            } finally {
                inflater.end();
            }
            return settings;
        } catch (EOFException | java.util.zip.ZipException damaged) {
            throw new IOException("Backup is incomplete or damaged.", damaged);
        }
    }

    private static void copyFlash(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[BUFFER_BYTES];
        int remaining = FLASH_BYTES;
        while (remaining > 0) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            int count = input.read(buffer, 0, Math.min(buffer.length, remaining));
            if (count <= 0) {
                throw new EOFException();
            }
            if (output != null) {
                output.write(buffer, 0, count);
            }
            remaining -= count;
        }
        if (input.read() != -1) {
            throw new IOException("Invalid Pebble flash size.");
        }
    }

    private static boolean validHash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }
}
