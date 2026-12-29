package org.pebbleos.wear;

import android.os.SystemClock;
import androidx.health.services.client.PassiveListenerService;
import androidx.health.services.client.data.*;
import java.time.Instant;

/** System-delivered batches only: no sensor polling, exercise session or firmware startup. */
public final class PassiveHealthService extends PassiveListenerService {
    @Override public void onNewDataPointsReceived(DataPointContainer data) {
        Instant boot = Instant.now().minusMillis(SystemClock.elapsedRealtime());
        var steps = data.getData(DataType.STEPS_DAILY);
        var distances = data.getData(DataType.DISTANCE_DAILY);
        var heartRates = data.getData(DataType.HEART_RATE_BPM);
        if (steps.isEmpty() && distances.isEmpty() && heartRates.isEmpty()) {
            return;
        }
        try (HealthStore store = new HealthStore(this)) {
            store.writeBatch(batch -> {
                for (IntervalDataPoint<Long> point : steps) {
                    batch.put(0, point.getValue(), point.getEndInstant(boot), "health-services");
                }
                for (IntervalDataPoint<Double> point : distances) {
                    batch.put(1, Math.round(point.getValue()), point.getEndInstant(boot), "health-services");
                }
                // CALORIES_DAILY is total energy. It cannot be labelled active or resting energy.
                for (SampleDataPoint<Double> point : heartRates) {
                    if (Double.isFinite(point.getValue()) && point.getValue() > 0) {
                        Instant at = point.getTimeInstant(boot);
                        long bpm = Math.round(point.getValue());
                        batch.putHeartMinute(bpm, at);
                        batch.put(7, bpm, at, "health-services");
                        batch.put(8, at.getEpochSecond(), at, "health-services");
                    }
                }
            });
        }
        HostServices.passiveChanged(!heartRates.isEmpty());
    }
    @Override public void onUserActivityInfoReceived(UserActivityInfo info) {
        // A state observation is not a sleep-duration measurement.
        int state = info.getUserActivityState().equals(UserActivityState.USER_ACTIVITY_ASLEEP) ? 2 :
                info.getUserActivityState().equals(UserActivityState.USER_ACTIVITY_UNKNOWN) ? -1 : 0;
        if (state < 0) {
            return;
        }
        try (HealthStore store = new HealthStore(this)) {
            store.put(9, state, info.getStateChangeTime(), "health-services");
        }
        HostServices.passiveChanged(false);
    }
    @Override public void onPermissionLost() {
        try (HealthStore store = new HealthStore(this)) { store.clearWear(); }
        HostServices.changed();
    }
}
