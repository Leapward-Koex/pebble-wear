package org.pebbleos.wear;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pebbleos.bridge.UpdateWire;

import static org.junit.Assert.*;

public final class UpdateWireTest {
    private static final int VERSION = 12;
    private static final int LENGTH = 262267;
    private static final String SHA256 = "c3985aa59934a6888b5009d4872f8af539ee1520db2bde169dbeddc4d7c650da";
    private static final UpdateWire.Stager REJECT_UNEXPECTED_STAGE =
            (apk, version, digest) -> fail("Unexpected staging callback");

    @Rule public final TemporaryFolder files = new TemporaryFolder();

    private static byte[] payload() {
        byte[] bytes = new byte[LENGTH];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) (index % 251);
        }
        return bytes;
    }

    private static DataInputStream request(int version, long length, String digest, byte[] payload) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var header = new DataOutputStream(buffer);
        header.writeInt(0x50425531);
        header.writeInt(version);
        header.writeLong(length);
        header.writeUTF(digest);
        header.write(payload);
        return new DataInputStream(new ByteArrayInputStream(buffer.toByteArray()));
    }

    private DataInputStream rejected(DataInputStream input, int installed, UpdateWire.Stager stager) {
        var response = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> UpdateWire.receive(input, new DataOutputStream(response),
                files.getRoot(), installed, stager));
        return new DataInputStream(new ByteArrayInputStream(response.toByteArray()));
    }

    private File partial() {
        File[] matches = files.getRoot().listFiles((directory, name) -> name.endsWith(".partial.apk"));
        assertNotNull(matches);
        assertEquals(1, matches.length);
        return matches[0];
    }

    private void interruptAfter(int count) throws IOException {
        DataInputStream response = rejected(request(VERSION, LENGTH, SHA256, Arrays.copyOf(payload(), count)),
                VERSION - 1, REJECT_UNEXPECTED_STAGE);
        assertEquals(0, response.readLong());
        assertEquals(0, response.readUnsignedByte());
        assertEquals(count, partial().length());
    }

    @Test(timeout = 10000) public void interruptedTransferResumesAndStagerCanMoveBeforeSuccess() throws Exception {
        int prefix = 93827;
        interruptAfter(prefix);
        File staged = new File(files.getRoot(), "ready.apk");
        var executor = Executors.newSingleThreadExecutor();
        try (var watchInput = new PipedInputStream(32768);
             var phoneInput = new PipedInputStream(1024);
             var phoneOutput = new DataOutputStream(new PipedOutputStream(watchInput));
             var watchOutput = new DataOutputStream(new PipedOutputStream(phoneInput))) {
            var receiver = executor.submit(() -> {
                UpdateWire.receive(new DataInputStream(watchInput), watchOutput, files.getRoot(), VERSION - 1,
                        (apk, version, digest) -> {
                            assertEquals(VERSION, version);
                            assertEquals(SHA256, digest);
                            assertEquals(SHA256, UpdateWire.sha256(apk));
                            Files.move(apk.toPath(), staged.toPath());
                        });
                return null;
            });
            var progress = new ArrayList<Long>();
            var apk = new ByteArrayInputStream(payload()) {
                @Override public long skip(long amount) { return 0; }
            };
            String message = UpdateWire.send(new DataInputStream(phoneInput), phoneOutput, apk,
                    VERSION, LENGTH, SHA256, progress::add);
            assertFalse(message.isEmpty());
            assertTrue(staged.isFile());
            receiver.get(5, TimeUnit.SECONDS);
            assertEquals(prefix, progress.get(0).longValue());
            assertEquals(LENGTH, progress.get(progress.size() - 1).longValue());
            for (int index = 1; index < progress.size(); index++) {
                assertTrue(progress.get(index) > progress.get(index - 1));
            }
            assertArrayEquals(payload(), Files.readAllBytes(staged.toPath()));
            assertEquals(1, files.getRoot().list().length);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test public void changedMetadataInvalidatesOnlyThePreviousPartial() throws Exception {
        File unrelated = files.newFile("ready.apk");
        interruptAfter(100);
        for (DataInputStream input : new DataInputStream[]{
                request(VERSION + 1, LENGTH, SHA256, new byte[17]),
                request(VERSION + 1, LENGTH + 1, SHA256, new byte[17]),
                request(VERSION + 1, LENGTH + 1, SHA256.replace('a', 'b'), new byte[17])}) {
            File previous = partial();
            assertEquals(0, rejected(input, 1, REJECT_UNEXPECTED_STAGE).readLong());
            assertFalse(previous.exists());
            assertEquals(17, partial().length());
            assertTrue(unrelated.isFile());
        }
    }

    @Test public void oversizedAndObsoletePartialsAreDiscarded() throws Exception {
        interruptAfter(73);
        Files.write(partial().toPath(), new byte[LENGTH + 1]);
        interruptAfter(81);
        DataInputStream obsolete = rejected(request(VERSION, LENGTH, SHA256, new byte[0]),
                VERSION, REJECT_UNEXPECTED_STAGE);
        assertEquals(-1, obsolete.readLong());
        assertEquals(0, files.getRoot().list().length);
    }

    @Test public void completePartialIsVerifiedAndStagedWithoutResendingBytes() throws Exception {
        interruptAfter(37);
        Files.write(partial().toPath(), payload());
        var bytes = new ByteArrayOutputStream();
        File ready = new File(files.getRoot(), "ready.apk");
        UpdateWire.receive(request(VERSION, LENGTH, SHA256, new byte[0]), new DataOutputStream(bytes),
                files.getRoot(), VERSION - 1, (apk, version, digest) -> Files.move(apk.toPath(), ready.toPath()));
        var reply = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        var progress = new ArrayList<Long>();
        var output = new DataOutputStream(new ByteArrayOutputStream());
        String result = UpdateWire.send(reply, output, new ByteArrayInputStream(new byte[0]),
                VERSION, LENGTH, SHA256, progress::add);
        assertFalse(result.isEmpty());
        assertEquals(1, progress.size());
        assertEquals(LENGTH, progress.get(0).longValue());
        assertEquals(SHA256, UpdateWire.sha256(ready));
    }

    @Test public void corruptedPrefixAndRejectedPackageAreDiscarded() throws Exception {
        interruptAfter(71);
        Files.write(partial().toPath(), new byte[71]);
        DataInputStream mismatch = rejected(request(VERSION, LENGTH, SHA256,
                Arrays.copyOfRange(payload(), 71, LENGTH)), 1, REJECT_UNEXPECTED_STAGE);
        assertEquals(71, mismatch.readLong());
        assertEquals(0, mismatch.readUnsignedByte());
        assertEquals(0, files.getRoot().list().length);
        DataInputStream denied = rejected(request(VERSION, LENGTH, SHA256, payload()), 1,
                (apk, version, digest) -> { throw new IOException(new String(new char[4096]).replace('\0', 'x')); });
        assertEquals(0, denied.readLong());
        assertEquals(0, denied.readUnsignedByte());
        int messageLength = denied.readUnsignedShort();
        assertTrue(messageLength > 0 && messageLength <= 512);
        assertEquals(messageLength, denied.available());
        assertEquals(0, files.getRoot().list().length);
    }

    @Test public void malformedHeadersOrDowngradesNeverReachTheStager() throws Exception {
        byte[] empty = new byte[0];
        for (DataInputStream input : new DataInputStream[]{
                new DataInputStream(new ByteArrayInputStream(new byte[4])),
                request(0, LENGTH, SHA256, empty),
                request(VERSION - 1, LENGTH, SHA256, empty),
                request(VERSION, LENGTH, SHA256, empty),
                request(VERSION + 1, -1, SHA256, empty),
                request(VERSION + 1, 80L * 1024 * 1024 + 1, SHA256, empty),
                request(VERSION + 1, LENGTH, "../" + SHA256.substring(3), empty),
                request(VERSION + 1, LENGTH, SHA256 + "0", empty)}) {
            assertEquals(-1, rejected(input, VERSION, REJECT_UNEXPECTED_STAGE).readLong());
            assertEquals(0, files.getRoot().list().length);
        }
    }

    @Test public void phoneRejectsInvalidOffsetsAndMalformedAcknowledgements() throws Exception {
        for (long offset : new long[]{-2, LENGTH + 1, LENGTH}) {
            var bytes = new ByteArrayOutputStream();
            var reply = new DataOutputStream(bytes);
            reply.writeLong(offset);
            reply.writeByte(1);
            reply.writeShort(513);
            var input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
            var output = new DataOutputStream(new ByteArrayOutputStream());
            assertThrows(IOException.class, () -> UpdateWire.send(input, output, new ByteArrayInputStream(payload()),
                    VERSION, LENGTH, SHA256, null));
        }
    }

    @Test public void senderSurfacesWatchRejectionBeforeOrAfterPayload() throws Exception {
        DataInputStream obsolete = rejected(request(VERSION, LENGTH, SHA256, new byte[0]),
                VERSION, REJECT_UNEXPECTED_STAGE);
        var output = new DataOutputStream(new ByteArrayOutputStream());
        IOException refusal = assertThrows(IOException.class, () -> UpdateWire.send(obsolete, output,
                new ByteArrayInputStream(payload()), VERSION, LENGTH, SHA256, null));
        assertTrue(refusal.getMessage().contains("already"));
        DataInputStream unsigned = rejected(request(VERSION, LENGTH, SHA256, payload()), VERSION - 1,
                (apk, version, digest) -> { throw new IOException("Wrong signer."); });
        IOException signer = assertThrows(IOException.class, () -> UpdateWire.send(unsigned, output,
                new ByteArrayInputStream(payload()), VERSION, LENGTH, SHA256, null));
        assertEquals("Wrong signer.", signer.getMessage());
    }
}
