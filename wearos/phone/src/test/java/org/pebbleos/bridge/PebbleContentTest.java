package org.pebbleos.bridge;

import java.util.HexFormat;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.PebbleNotifications.*;

public final class PebbleContentTest {
    private static final String ID = "000102030405060708090a0b0c0d0e0f";
    private static final String ITEM = ID + "00000000000000000000000000000000" + "40302010000001010004";
    // José, SMS, ✓ and a nested Dismiss label.
    private static final String INSERT = "0066b1db0134fa0410" + ID + "4f00" + ITEM + "21000301"
            + "0105004a6f73c3a9020300534d53030300e29c93" + "0004010107004469736d697373";

    private static Wire.Frame frame(String hex) {
        return new Wire.Frame(1, HexFormat.of().parseHex(hex));
    }

    @Test public void decodesTopLevelUtf8ForBothInsertFormats() {
        var expected = new Content("José", "SMS", "✓");
        assertEquals(expected, content(frame(INSERT)));
        assertEquals(expected, content(frame("006ab1db0d34fa0478563412" + INSERT.substring(16))));
        assertEquals(expected, content(muted(frame(INSERT))));
    }

    @Test public void absentFieldsStayEmptyEvenWhenActionsHaveText() {
        assertEquals(new Content("Test notification", "", "Your watch received this message through PebbleOS."),
                content(demo(1)));
        // Android may send an empty title, a body and a Mute action.
        var alert = frame("0063b1db0134fa0410" + ID + "4c00" + ITEM + "1e000301"
                + "01000003030048692104040001000080" + "0002010108004d75746520534d53");
        assertEquals(new Content("", "", "Hi!"), content(alert));
        var titleOnly = frame(INSERT.replace("020300", "1e0300").replace("030300", "080300")
                .replace("010700", "030700"));
        assertEquals(new Content("José", "", ""), content(titleOnly));
    }

    @Test public void rejectsInvalidFramesAndNonIncomingMessages() {
        assertNull(content(null));
        assertNull(content(ack(frame(INSERT))));
        assertNull(content(frame("0015b1db0434fa0410" + ID)));
        assertNull(content(frame(INSERT.replace("01010004", "01011004"))));
        assertNull(content(frame(INSERT.replace("020300", "02ffff"))));
        assertNull(content(frame(INSERT.replace("010700", "010800"))));
        assertNull(content(frame(INSERT.substring(0, INSERT.length() - 2))));
    }
}
