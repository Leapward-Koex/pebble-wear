package org.pebbleos.wear;

import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class SleepPolicyTest {
    @Test public void shorterMessagesRequireAnAwakeGuestAndExplicitOptIn() {
        assertEquals(1500, SleepPolicy.phoneMillis(false, true, true, false));
        assertEquals(1500, SleepPolicy.phoneMillis(false, false, true, false));
        assertEquals(1500, SleepPolicy.phoneMillis(true, true, false, false));
        assertEquals(1500, SleepPolicy.phoneMillis(true, false, true, true));
        assertEquals(900, SleepPolicy.phoneMillis(true, true, true, false));
        assertEquals(500, SleepPolicy.phoneMillis(true, false, true, false));
    }

    @Test public void dismissLeavesTimeToSettleAndNeverExtendsAnExpiredAlarm() {
        SleepPolicy policy = new SleepPolicy();
        policy.alarmDismissed(1000);
        assertEquals(0, policy.alarmUntil());
        assertEquals(0, policy.alarmStarted(10, 2000));
        assertEquals(32_000, policy.alarmUntil());
        policy.alarmDismissed(4500);
        assertEquals(5500, policy.alarmUntil());
        policy.alarmDismissed(6500);
        assertEquals(5500, policy.alarmUntil());
    }

    @Test public void overlappingAlertsAndOtherDeadlinesHaveIndependentProtection() {
        SleepPolicy policy = new SleepPolicy();
        assertEquals(30_000, policy.alarmStarted(9, 100));
        assertEquals(30_000, policy.alarmStarted(11, 200));
        assertEquals(0, policy.alarmUntil());
        assertEquals(0, policy.alarmStarted(12, 2000));
        assertEquals(27_000, policy.alarmStarted(10, 5000));
        assertEquals(35_000, policy.alarmUntil());
        policy.alarmDismissed(34_900);
        assertEquals(35_000, policy.alarmUntil());
    }

    @Test public void onlyExplicitlySelectedAppsCanStayAwake() {
        var allowed = Collections.singleton("Stopwatch");
        assertTrue(SleepPolicy.selected("Stopwatch", allowed));
        assertFalse(SleepPolicy.selected("Clock", allowed));
        assertFalse(SleepPolicy.selected("", Collections.singleton("")));
        assertFalse(SleepPolicy.selected("Stopwatch", Collections.emptySet()));
    }
}
