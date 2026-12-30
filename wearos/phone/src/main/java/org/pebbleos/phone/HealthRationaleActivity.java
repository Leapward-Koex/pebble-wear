package org.pebbleos.phone;

import static org.pebbleos.phone.PhoneUi.*;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import org.pebbleos.bridge.ui.Ui;

public final class HealthRationaleActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(getColor(PAPER));
        setContentView(root);
        Ui.insets(this, root);
        root.addView(toolbar(this, "Health data & privacy", this::finish));
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = Ui.column(this);
        int inset = dp(this, Math.max(18, (getResources().getConfiguration().screenWidthDp - 560) / 2));
        body.setPadding(inset, dp(this, 6), inset, dp(this, 24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout intro = panel(this, MINT, 18, 18);
        add(intro, title(this, "From your phone to your watch", 20, INK), 6);
        add(intro, text(this, "Pebble Full reads the health records you allow in Health Connect and shares up to 30 days with paired watches running this app.", 15, INK), 0);
        add(body, intro, 16);

        LinearLayout details = group(this);
        join(details, item(this, R.drawable.ic_heart, "Health history",
            "Up to 30 days of steps, distance, calories, sleep, heart rate and walking or running workouts.", null));
        join(details, item(this, R.drawable.ic_apps, "One source at a time",
            "Your health app records the measurements. Choose one source to avoid duplicates. Imports skip records from the official Pebble app.", null));
        join(details, item(this, R.drawable.ic_clock, "Background sync",
            "Allow background access to refresh your history while this app is closed. You can also sync manually.", null));
        join(details, item(this, R.drawable.ic_shield, "Your controls",
            "Change permissions in Health Connect. In Health, open Data & privacy to clear shared history or measurements on the selected watch. Your original records stay in your health app.", null));
        add(body, details, 16);
        add(body, button(this, "Done", FOREST, ON_PRIMARY, 0, this::finish), 0);
    }
}
