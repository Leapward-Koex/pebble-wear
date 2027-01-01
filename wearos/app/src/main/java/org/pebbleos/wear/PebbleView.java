package org.pebbleos.wear;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.function.Consumer;
import org.pebbleos.bridge.AmbientStyle;
import org.pebbleos.bridge.WatchOptions;
import org.pebbleos.bridge.ui.AmbientClock;
import org.pebbleos.bridge.ui.Ui;

final class PebbleView extends View {
    private Bitmap frame;
    private final Paint paint = new Paint();
    private final RectF display = new RectF();
    private final DisplayRenderer renderer = new DisplayRenderer();
    private boolean ambient;
    private final AmbientClock clock;
    private String ambientMode = WatchOptions.DEFAULT_AOD_MODE;
    private boolean showDate = WatchOptions.DEFAULT_AOD_DATE;
    private boolean showBattery = WatchOptions.DEFAULT_AOD_BATTERY;
    private boolean hidden;
    private boolean lowBit;
    private boolean systemShift;

    void ambientCapabilities(boolean lowBit, boolean systemShift) {
        if (this.lowBit == lowBit && this.systemShift == systemShift) {
            return;
        }
        this.lowBit = lowBit;
        this.systemShift = systemShift;
        if (ambient) {
            invalidate();
        }
    }
    private long frameGeneration=-1;
    private final RectF ambientTarget=new RectF();
    private Bitmap lowBitFrame;
    private int[] lowBitPixels;
    private long lowBitGeneration=-1;
    private Bitmap ambientFrame() {
        if(!lowBit)return frame;
        if(lowBitFrame==null) {lowBitFrame=Bitmap.createBitmap(260,260,Bitmap.Config.ARGB_8888);lowBitPixels=new int[260*260];}
        if(lowBitGeneration!=frameGeneration) {
            frame.getPixels(lowBitPixels,0,260,0,0,260,260);
            for(int y=0;y<260;y++)for(int x=0;x<260;x++)lowBitPixels[y*260+x]=org.pebbleos.bridge.AmbientPixels.lowBit(lowBitPixels[y*260+x],x,y);
            lowBitFrame.setPixels(lowBitPixels,0,260,0,0,260,260);lowBitGeneration=frameGeneration;
        }
        return lowBitFrame;
    }
    private final android.graphics.ColorMatrixColorFilter colorDimFilter=new android.graphics.ColorMatrixColorFilter(new float[]{
        .16f,0,0,0,0, 0,.16f,0,0,0, 0,0,.16f,0,0, 0,0,0,1,0});
    private final android.text.TextPaint statusPaint=new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
    private android.text.StaticLayout statusLayout;
    private final int primary, onPrimary, surface, muted, statusBackground;
    private final Drawable startingIcon;
    private final Drawable recoveryIcon;
    private String lastStatus;
    private int statusWidth;
    private final android.util.SparseIntArray keys = new android.util.SparseIntArray();
    private int touchPointer = -1;
    private boolean touching;
    private int touchX, touchY;
    private final MenuPan menuPan = new MenuPan();
    private final FaceHold faceHold = new FaceHold();
    private final int touchSlop;
    private boolean consumeUntilNextDown;
    private boolean holdNearCenter;
    private final Runnable openPebbleMenu = () -> {
        RuntimeBridge bridge = RuntimeBridge.INSTANCE;
        if (!touching || hidden || ambient || !hasWindowFocus() || !bridge.canOpenMenu(holdNearCenter)
                || !faceHold.ready(SystemClock.uptimeMillis(), bridge.foregroundRevision())) {
            cancelFaceHold();
            return;
        }
        releaseInput();
        consumeUntilNextDown = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        bridge.key(2, true);
        bridge.key(2, false);
    };

    void cancelFaceHold() {
        if (faceHold.cancel()) {
            removeCallbacks(openPebbleMenu);
        }
    }

    private boolean movedDuringHold(MotionEvent event, int pointerIndex) {
        if (!faceHold.pending()) {
            return false;
        }
        // Never let the hold overlap a PebbleOS pan, even with a small inset display.
        float slop = Math.min(touchSlop, display.width() * 10 / DisplayGeometry.GUEST);
        if (faceHold.moved(event.getX(pointerIndex), event.getY(pointerIndex), slop)) {
            return true;
        }
        for (int sample = 0; sample < event.getHistorySize(); sample++) {
            if (faceHold.moved(event.getHistoricalX(pointerIndex, sample), event.getHistoricalY(pointerIndex, sample), slop)) {
                return true;
            }
        }
        return false;
    }
    private final Consumer<String> gestureAction;
    private String swipeUp = WatchOptions.DEFAULT_GESTURE_UP;
    private String swipeDown = WatchOptions.DEFAULT_GESTURE_DOWN;
    private long gestureRevision;
    private float firstStartX, secondStartX;
    private boolean touchOnly;
    private boolean multipleFingers;
    private int firstFinger = -1;
    private float firstStartY, secondStartY;
    private boolean bottomGesture;
    private boolean controlsToggled;
    private boolean controlsVisible;
    private final Runnable hideControls = () -> {
        controlsVisible = false;
        invalidate();
    };

    private void showControlsBriefly() {
        removeCallbacks(hideControls);
        controlsVisible = true;
        postDelayed(hideControls, 3500);
        invalidate();
    }

    private void resetControls() {
        removeCallbacks(hideControls);
        controlsVisible = false;
        controlsToggled = false;
        bottomGesture = false;
    }
    private float swipeX, swipeY;
    private long ambientMinute = Long.MIN_VALUE;
    private long ambientPlacementMinute = Long.MIN_VALUE;
    PebbleView(Context context, Consumer<String> gestureAction) {
        super(context);
        clock = new AmbientClock(context);
        // Resolve once. The controls are drawn for every interactive frame.
        primary = context.getColor(R.color.pebble_dark_primary);
        onPrimary = context.getColor(R.color.pebble_dark_on_primary);
        surface = context.getColor(R.color.pebble_dark_surface);
        muted = context.getColor(R.color.pebble_dark_muted);
        statusBackground = context.getColor(R.color.pebble_dark_background);
        startingIcon = context.getDrawable(R.drawable.brand_pixels);
        recoveryIcon = context.getDrawable(R.drawable.watch_warning).mutate();
        recoveryIcon.setTint(context.getColor(R.color.pebble_warning));
        statusPaint.setColor(context.getColor(R.color.pebble_dark_ink));
        statusPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.gestureAction = gestureAction;
        setFocusable(true);
    }

    boolean faceAmbient() { return WatchOptions.AOD_PEBBLE.equals(ambientMode); }
    private boolean controlsPinned() {
        return !touchOnly && renderer.inset() != controlsToggled;
    }

    void gestureOptions(String up, String down) {
        swipeUp = WatchOptions.validGesture(up) ? up : WatchOptions.DEFAULT_GESTURE_UP;
        swipeDown = WatchOptions.validGesture(down) ? down : WatchOptions.DEFAULT_GESTURE_DOWN;
    }

    void touchOnly(boolean enabled) {
        if (touchOnly == enabled) {
            return;
        }
        releaseInput();
        resetControls();
        touchOnly = enabled;
        if (!hidden && !ambient) {
            invalidate();
        }
    }

    void displayOptions(String scaling, String colour, int spacing, int gridColour, int gridOpacity) {
        boolean previousInset = renderer.inset();
        if (renderer.configure(WatchOptions.validScaling(scaling) ? scaling : WatchOptions.DEFAULT_SCALING,
                WatchOptions.validColour(colour) ? colour : WatchOptions.DEFAULT_COLOUR,
                WatchOptions.validSpacing(spacing) ? spacing : WatchOptions.DEFAULT_SPACING,
                WatchOptions.validGridColour(gridColour) ? gridColour : WatchOptions.DEFAULT_GRID_COLOUR,
                WatchOptions.validGridOpacity(gridOpacity) ? gridOpacity : WatchOptions.DEFAULT_GRID_OPACITY)) {
            if (previousInset != renderer.inset()) {
                controlsToggled = false;
            }
            if (!hidden && !ambient) {
                invalidate();
            }
        }
    }

    boolean ambientOff() { return WatchOptions.AOD_OFF.equals(ambientMode); }
    String ambientMode() { return ambientMode; }

    void ambientOptions(String mode, boolean date, boolean battery) {
        ambientOptions(mode, date, battery, AmbientStyle.DEFAULT);
    }

    void ambientOptions(String mode, boolean date, boolean battery, String style) {
        String selected = WatchOptions.validAodMode(mode) ? mode : WatchOptions.DEFAULT_AOD_MODE;
        if (!ambientMode.equals(selected)) {
            if (ambient && faceAmbient()) {
                RuntimeBridge.INSTANCE.cancelAmbient();
            }
            ambientMode = selected;
            ambientMinute = Long.MIN_VALUE;
            ambientPlacementMinute = Long.MIN_VALUE;
        }
        showDate = date;
        showBattery = battery;
        clock.configure(AmbientStyle.decode(style));
        if (ambient) {
            invalidate();
        }
    }

    void clockChanged() {
        clock.reset();
        ambientMinute = Long.MIN_VALUE;
        ambientPlacementMinute = Long.MIN_VALUE;
        if (ambient && !ambientOff()) {
            invalidate();
        }
    }
    void hidden(boolean value) {
        hidden = value;
        if (value) {
            resetControls();
        }
    }
    void newFrame() {
        RuntimeBridge bridge = RuntimeBridge.INSTANCE;
        String status = bridge.nativeReady() ? null : bridge.status();
        if (bridge.frameGeneration() != frameGeneration || (!ambient && !java.util.Objects.equals(status, lastStatus))) {
            postInvalidateOnAnimation();
        }
    }
    void ambient(boolean value) {
        if (ambient && !value && faceAmbient()) {
            RuntimeBridge.INSTANCE.cancelAmbient();
        }
        ambient = value;
        if (value) {
            resetControls();
            clock.reset();
            ambientPlacementMinute = Long.MIN_VALUE;
        } else {
            ambientMinute = Long.MIN_VALUE;
        }
        invalidate();
    }
    void refreshAmbient() {
        if (!ambient || hidden || ambientOff()) {
            return;
        }
        long minute = Math.floorDiv(System.currentTimeMillis(), 60000L);
        if (minute != ambientPlacementMinute) {
            ambientPlacementMinute = minute;
            invalidate();
        }
        if (faceAmbient() && minute != ambientMinute && RuntimeBridge.INSTANCE.captureAmbient()) {
            ambientMinute = minute;
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.BLACK);
        if (hidden || (ambient && ambientOff())) {
            return;
        }
        if (ambient && (!faceAmbient() || !RuntimeBridge.INSTANCE.canShowAmbientFrame())) {
            clock.draw(canvas, getWidth(), getHeight(), lowBit, systemShift, showDate, showBattery);
            return;
        }
        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);
        if (!ambient && !RuntimeBridge.INSTANCE.nativeReady()) {
            canvas.drawColor(statusBackground);
            drawStatus(canvas, RuntimeBridge.INSTANCE.status(), RuntimeBridge.INSTANCE.recoveryBlocked());
            return;
        }
        lastStatus = null;
        DisplayFrames.Frame latest = RuntimeBridge.INSTANCE.presentFrame();
        frame = latest.image;
        frameGeneration = latest.version;
        if (frameGeneration == 0) {
            clock.draw(canvas, getWidth(), getHeight(), ambient && lowBit, !ambient || systemShift,
                    showDate, showBattery);
            return;
        }
        if (ambient) {
            int shift = systemShift ? 0 : (int) Math.floorMod(System.currentTimeMillis() / 60000L, 7L) - 3;
            // Leave ten pixels for system burn-in protection, or five for our own diagonal shift.
            float size = Math.max(1, Math.min(getWidth(), getHeight()) - (systemShift ? 20 : 10));
            ambientTarget.set((getWidth()-size)/2 + shift, (getHeight()-size)/2 + shift,
                (getWidth()+size)/2 + shift, (getHeight()+size)/2 + shift);
            // Retain the actual Pebble image. Firmware sleeps between bounded captures.
            paint.setAntiAlias(!lowBit);
            paint.setColorFilter(lowBit ? null : colorDimFilter);
            paint.setFilterBitmap(!lowBit);
            canvas.drawBitmap(ambientFrame(), null, ambientTarget, paint);
            RuntimeBridge.INSTANCE.frameDrawn(frameGeneration);
            paint.setColorFilter(null);
            return;
        }
        renderer.draw(canvas, paint, frame, frameGeneration, latest.legacy, getWidth(), getHeight(), controlsPinned(), display);
        RuntimeBridge.INSTANCE.frameDrawn(frameGeneration);
        if (touchOnly || (!controlsPinned() && !controlsVisible && keys.size() == 0)) {
            return;
        }
        paint.setAntiAlias(true);
        // Centre the markers in the ring outside the 82% inset face.
        control(canvas, getWidth() * .045f, getHeight() * .50f, 0);
        control(canvas, getWidth() * .84f, getHeight() * .20f, 1);
        control(canvas, getWidth() * .955f, getHeight() * .50f, 2);
        control(canvas, getWidth() * .84f, getHeight() * .80f, 3);
        paint.setColor(muted);
        canvas.drawRoundRect(getWidth() * .44f, getHeight() * .94f, getWidth() * .56f,
                getHeight() * .953f, getHeight() * .007f, getHeight() * .007f, paint);
    }

    private void drawStatus(Canvas canvas, String status, boolean recovery) {
        int side = Math.min(getWidth(), getHeight());
        int width = Math.max(1, Math.round(side * .76f));
        if (!status.equals(lastStatus) || width != statusWidth) {
            float size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16, getResources().getDisplayMetrics());
            statusPaint.setTextSize(Math.min(size, side * .095f));
            statusLayout = android.text.StaticLayout.Builder.obtain(status, 0, status.length(), statusPaint, width)
                    .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build();
            lastStatus = status;
            statusWidth = width;
        }
        int centre = getWidth() / 2;
        int half = Ui.dp(getContext(), recovery ? 14 : 21);
        int gap = Ui.dp(getContext(), 10);
        int button = Ui.dp(getContext(), 48);
        int y = (getHeight() - statusLayout.getHeight() - 2 * half - gap - (recovery ? button + gap : 0)) / 2;
        Drawable icon = recovery ? recoveryIcon : startingIcon;
        icon.setBounds(centre - half, y, centre + half, y + 2 * half);
        icon.draw(canvas);
        y += 2 * half + gap;
        canvas.save();
        canvas.translate(centre - width / 2f, y);
        statusLayout.draw(canvas);
        canvas.restore();
        if (recovery) {
            y += statusLayout.getHeight() + gap;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(primary);
            canvas.drawRoundRect(centre - side * .31f, y, centre + side * .31f, y + button, button / 2f, button / 2f, paint);
            paint.setColor(onPrimary);
            paint.setTextSize(statusPaint.getTextSize());
            canvas.drawText("Recovery", centre, y + (button - paint.descent() - paint.ascent()) / 2f, paint);
        }
    }

    private void control(Canvas canvas, float x, float y, int key) {
        boolean pressed = keys.indexOfValue(key) >= 0;
        float radius = getWidth() * .038f;
        float mark = radius * .39f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(pressed ? primary : surface);
        canvas.drawCircle(x, y, radius, paint);
        paint.setColor(pressed ? onPrimary : primary);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1, getWidth() * .006f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        if (key == 2) {
            canvas.drawCircle(x, y, mark, paint);
        } else if (key == 0) {
            canvas.drawLine(x + mark * .5f, y - mark, x - mark * .5f, y, paint);
            canvas.drawLine(x - mark * .5f, y, x + mark * .5f, y + mark, paint);
        } else {
            float direction = key == 1 ? -1 : 1;
            canvas.drawLine(x - mark, y - direction * mark * .5f, x, y + direction * mark * .5f, paint);
            canvas.drawLine(x, y + direction * mark * .5f, x + mark, y - direction * mark * .5f, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private boolean handleAppGesture(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (multipleFingers) {
                firstFinger = -1;
            } else {
                releaseInput();
                multipleFingers = true;
                firstFinger = event.getPointerId(0);
                firstStartY = event.getY(0);
                secondStartY = event.getY(1);
                firstStartX = event.getX(0);
                secondStartX = event.getX(1);
                gestureRevision = RuntimeBridge.INSTANCE.foregroundRevision();
            }
        }
        if (!multipleFingers) {
            return false;
        }
        if (action == MotionEvent.ACTION_POINTER_UP && firstFinger >= 0 && event.getPointerCount() == 2) {
            int firstIndex = event.findPointerIndex(firstFinger);
            firstFinger = -1;
            if (firstIndex >= 0 && (event.getFlags() & MotionEvent.FLAG_CANCELED) == 0) {
                int secondIndex = 1 - firstIndex;
                float firstDelta = event.getY(firstIndex) - firstStartY;
                float secondDelta = event.getY(secondIndex) - secondStartY;
                float firstDrift = Math.abs(event.getX(firstIndex) - firstStartX);
                float secondDrift = Math.abs(event.getX(secondIndex) - secondStartX);
                float threshold = getHeight() * .14f;
                if (Math.min(Math.abs(firstDelta), Math.abs(secondDelta)) >= threshold
                        && firstDelta * secondDelta > 0
                        && firstDrift < Math.abs(firstDelta) && secondDrift < Math.abs(secondDelta)) {
                    String shortcut = firstDelta < 0 ? swipeUp : swipeDown;
                    if (!"none".equals(shortcut) && ("apps".equals(shortcut)
                            || gestureRevision == RuntimeBridge.INSTANCE.foregroundRevision())) {
                        gestureAction.accept(shortcut);
                    }
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            releaseInput();
        }
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (ambient || hidden) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            consumeUntilNextDown = false;
            cancelFaceHold();
        } else if (action == MotionEvent.ACTION_UP && (event.getFlags() & MotionEvent.FLAG_CANCELED) == 0
                && faceHold.ready(event.getEventTime(), RuntimeBridge.INSTANCE.foregroundRevision())
                && !movedDuringHold(event, event.getActionIndex())) {
            // Input can be delivered before an overdue main-thread timer.
            openPebbleMenu.run();
        }
        if (consumeUntilNextDown) {
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            cancelFaceHold();
        }
        if (touchOnly && handleAppGesture(event)) {
            return true;
        }
        if (!touchOnly && action == MotionEvent.ACTION_DOWN && event.getY() >= getHeight() * .90f
                && Math.abs(event.getX() - getWidth() / 2f) <= getWidth() * .25f) {
            bottomGesture = true;
            swipeX = event.getX();
            swipeY = event.getY();
            return true;
        }
        if (bottomGesture) {
            if (action == MotionEvent.ACTION_UP) {
                bottomGesture = false;
                float rise = swipeY - event.getY();
                float horizontalDistance = Math.abs(event.getX() - swipeX);
                if (rise >= getHeight() * .12f && horizontalDistance < rise) {
                    gestureAction.accept("apps");
                } else if (Math.abs(rise) < getHeight() * .06f && horizontalDistance < getWidth() * .06f
                        && keys.size() == 0 && touchPointer == -1) {
                    boolean toggle = !controlsToggled;
                    resetControls();
                    controlsToggled = toggle;
                    invalidate();
                }
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                bottomGesture = false;
            }
            return true;
        }
        if (!RuntimeBridge.INSTANCE.nativeReady()) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP && RuntimeBridge.INSTANCE.recoveryBlocked()) performClick();
            return true;
        }
        if (display.isEmpty()) return true;
        if (!touchOnly && action != MotionEvent.ACTION_MOVE) {
            invalidate();
        }
        int index = event.getActionIndex(), pointer = event.getPointerId(index);
        float horizontal = event.getX(index), vertical = event.getY(index);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                float offsetX = horizontal - display.centerX(), offsetY = vertical - display.centerY();
                float distanceSquared = offsetX * offsetX + offsetY * offsetY;
                float controlRadius = Math.min(getWidth(), getHeight()) * .41f;
                boolean outside = !touchOnly && distanceSquared > controlRadius * controlRadius;
                int key = -1;
                if (outside && horizontal < getWidth() * .20f) {
                    key = 0;
                } else if (outside && horizontal > getWidth() * .70f) {
                    key = vertical < getHeight() * .36f ? 1 : vertical > getHeight() * .64f ? 3 : 2;
                }
                if (key >= 0) {
                    showControlsBriefly();
                    if (keys.indexOfValue(key) < 0) {
                        RuntimeBridge.INSTANCE.key(key, true);
                    }
                    keys.put(pointer, key);
                } else if (touchPointer < 0 && (touchOnly || distanceSquared <= display.width() * display.width() / 4)) {
                    touchPointer = pointer;
                    touching = true;
                    touchX = touchY = -1;
                    RuntimeBridge bridge = RuntimeBridge.INSTANCE;
                    float centerRadius = display.width() * .25f;
                    holdNearCenter = distanceSquared <= centerRadius * centerRadius;
                    if (action == MotionEvent.ACTION_DOWN && bridge.canOpenMenu(holdNearCenter)) {
                        long deadline = faceHold.begin(event.getDownTime(), ViewConfiguration.getLongPressTimeout(),
                                horizontal, vertical, bridge.foregroundRevision());
                        postDelayed(openPebbleMenu, Math.max(0, deadline - SystemClock.uptimeMillis()));
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                int released = keys.get(pointer, -1);
                keys.delete(pointer);
                if (released >= 0 && keys.indexOfValue(released) < 0) RuntimeBridge.INSTANCE.key(released, false);
                if (pointer == touchPointer) {
                    if (touchOnly || RuntimeBridge.INSTANCE.systemMenu()) {
                        updateTouch(event, index);
                    }
                    RuntimeBridge.INSTANCE.touch(false, touchX, touchY); touchPointer = -1; touching = false;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                return true;
            case MotionEvent.ACTION_CANCEL: releaseInput(); return true;
            default: break;
        }
        int touchIndex = event.findPointerIndex(touchPointer);
        if (touching && touchIndex >= 0) {
            updateTouch(event, touchIndex);
        }
        return true;
    }

    private void updateTouch(MotionEvent event, int touchIndex) {
        float horizontal = event.getX(touchIndex);
        float vertical = event.getY(touchIndex);
        if (movedDuringHold(event, touchIndex)) {
            cancelFaceHold();
        }
        int nextX = Math.max(0, Math.min(259, (int)((horizontal - display.left) * 260 / display.width())));
        int nextY = Math.max(0, Math.min(259, (int)((vertical - display.top) * 260 / display.height())));
        if (touchY == -1) {
            menuPan.begin(RuntimeBridge.INSTANCE.systemMenu(), nextX, nextY);
        } else {
            int anchor = menuPan.move(nextX, nextY);
            if (anchor >= 0) {
                sendTouch(menuPan.anchorX(nextX), anchor);
            }
            nextY = menuPan.adjusted(nextY);
        }
        sendTouch(nextX, nextY);
    }

    private void sendTouch(int nextX, int nextY) {
        if (nextX != touchX || nextY != touchY) {
            touchX = nextX;
            touchY = nextY;
            RuntimeBridge.INSTANCE.touch(true, touchX, touchY);
        }
    }

    @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setContentDescription(RuntimeBridge.INSTANCE.recoveryBlocked()
            ? "Pebble needs recovery. Tap for recovery options."
            : touchOnly ? "Pebble touch display." : "Pebble display. Use actions for watch buttons.");
        if (touchOnly) {
            return;
        }
        String[] labels = {"Back", "Up", "Select", "Down"};
        for (int i = 0; i < labels.length; i++) info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(0x01020000 + i, labels[i]));
    }
    @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        int key = action - 0x01020000;
        if (!touchOnly && key >= 0 && key < 4 && !ambient && !hidden) {
            RuntimeBridge.INSTANCE.key(key, true);
            RuntimeBridge.INSTANCE.key(key, false);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    void releaseInput() {
        cancelFaceHold();
        bottomGesture = false;
        multipleFingers = false;
        firstFinger = -1;
        for (int key = 0; key < 4; key++) {
            if (keys.indexOfValue(key) >= 0) {
                RuntimeBridge.INSTANCE.key(key, false);
            }
        }
        keys.clear();
        touchPointer = -1;
        if (touching) {
            RuntimeBridge.INSTANCE.touch(false, touchX, touchY);
            touching = false;
        }
    }
}
