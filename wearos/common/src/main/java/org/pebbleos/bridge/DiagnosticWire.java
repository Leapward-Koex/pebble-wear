package org.pebbleos.bridge;

/** Monotonic counters from one emulator session. Absent optional readings are unavailable. */
public final class DiagnosticWire {
    public static final int VERSION = 1;
    public static final String SCHEMA = "diagnosticsSchema";
    public static final String BEGIN = "diagnosticsBegin";
    public static final String END = "diagnosticsEnd";
    public static final String MOTION_TEST = "motionTestV1";
    public static final String MOTION_START = "motionStart";
    public static final String MOTION_STATUS = "motionStatus";
    public static final String MOTION_CANCEL = "motionCancel";
    public static final String PHONE_WAKE_TEST = "phoneWakeTestV1";
    public static final String PHONE_WAKE_START = "phoneWakeStart";
    public static final String PHONE_WAKE_STATUS = "phoneWakeStatus";
    public static final String PHONE_WAKE_CANCEL = "phoneWakeCancel";
    public static final String PHONE_WAKE_REPORT = "phoneWakeReport";
    public static final int PHONE_WAKE_MS = 600_000;
    public static final String TEST_ID = "testId";
    public static final String TEST_ERROR = "testError";
    public static final String PHASE = "phase";
    public static final int PHASE_NORMAL = 0;
    public static final int PHASE_LOCAL = 1;
    public static final int PHASE_OFF = 2;
    public static final int PHASE_MS = 15_000;
    public static final String REMAINING_MS = "remainingMs";
    public static final String READINGS = "readings";
    public static final String APP_CPU_MS = "appCpuMs";
    public static final String SERVICE_CPU_MS = "serviceCpuMs";
    public static final String SENSOR_SAMPLES = "sensorSamples";
    public static final String ACCEL_PERIOD_US = "accelPeriodUs";
    public static final String GESTURES = "gestures";
    public static final String PEEK_REQUESTS = "peekRequests";
    public static final String SESSION = "session";
    public static final String ELAPSED_MS = "elapsedMs";
    public static final String RUNNING_MS = "runningMs";
    public static final String PARKS = "parks";
    public static final String ACTIVE = "active";
    public static final String CPU_MS = "cpuMs";
    public static final String GUEST_RUN_MS = "guestRunMs";
    public static final String GUEST_IDLE_MS = "guestIdleMs";
    public static final String GUEST_TOTAL_MS = "guestTotalMs";
    public static final String GUEST_SAMPLE_MS = "guestSampleMs";
    public static final String GENERATED = "generated";
    public static final String DELIVERED = "delivered";
    public static final String DRAWN = "drawn";
    public static final String HOST_PACKETS = "hostPackets";
    public static final String GUEST_PACKETS = "guestPackets";
    public static final String HOST_BYTES = "hostBytes";
    public static final String GUEST_BYTES = "guestBytes";
    public static final String MOTION = "motion";
    public static final String FLUSHES = "translationFlushes";
    public static final String THERMAL = "thermal";
    public static final String SAVER = "powerSaver";
    public static final String BATTERY = "batteryLevel";
    public static final String CHARGING = "charging";
    public static final String CONTINUOUS = "continuousSession";

    private DiagnosticWire() {}
}
