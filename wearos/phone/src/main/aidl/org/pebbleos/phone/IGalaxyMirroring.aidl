package org.pebbleos.phone;

import android.os.Bundle;

// A single, bounded Galaxy Wearable run. No generic shell or screen access.
interface IGalaxyMirroring {
    boolean prepare(in String[] labels, String mode) = 0;
    Bundle step() = 1;
    void destroy() = 16777114;
}
