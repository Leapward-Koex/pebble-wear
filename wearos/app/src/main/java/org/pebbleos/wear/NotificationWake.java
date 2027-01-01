package org.pebbleos.wear;

/** Matches an automatic display wake to the guest popup that caused it. Main thread only. */
final class NotificationWake {
    private long requestedUntil;
    private boolean woke;
    private int popup;
    private int wakePopup;
    private long lastPopupFrame = -1;

    void request(long now) {
        // Either the screen or the guest can respond first. Ignore an unrelated, later wrist raise.
        requestedUntil = now + 3000;
        wakePopup = 0;
        woke = false;
    }

    void interactive(long now) {
        woke = now < requestedUntil;
    }

    void popupChanged(int token, long frame, long now) {
        if (token == 0 && popup != 0) lastPopupFrame = frame;
        popup = token;
        if (token != 0 && wakePopup == 0 && now < requestedUntil) wakePopup = token;
    }

    // Even after window unload, the latest frame may still contain message text.
    boolean canShowAmbient(long frame) {
        return popup == 0 && frame != lastPopupFrame;
    }

    void cancel() {
        requestedUntil = 0;
        wakePopup = 0;
        woke = false;
    }

    int timeout() {
        int token = woke && popup == wakePopup ? popup : 0;
        cancel();
        return token;
    }
}
