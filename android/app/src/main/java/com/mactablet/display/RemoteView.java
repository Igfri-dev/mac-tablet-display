package com.mactablet.display;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.RectF;
import android.os.Build;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

import org.json.JSONException;
import org.json.JSONObject;

// The viewer is constructed in code with its live connection.
@SuppressLint("ViewConstructor")
final class RemoteView extends FrameLayout {
    private final Connection connection;
    private final RectF imageArea = new RectF();
    private final SurfaceView surface;
    private final int videoWidth;
    private final int videoHeight;
    private final int touchSlop;
    private DirectVideoSurface directVideo;
    private int pointer = -1;
    private int button;
    private int capturedButton = -1;
    private int touchpadDevice = -1;
    private int touchpadContact = -1;
    private boolean rotatedSamsungTouchpad;
    private float touchpadX;
    private float touchpadY;
    private boolean buttonDown;
    private float initialX;
    private float initialY;
    private float previousX;
    private float previousY;
    private boolean scrolling;
    private int scrollIdA;
    private int scrollIdB;
    private float scrollX;
    private float scrollY;

    RemoteView(Context context, Connection connection, int width, int height, boolean smoothVideo,
               Runnable directVideoFailed) {
        super(context);
        this.connection = connection;
        videoWidth = width;
        videoHeight = height;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusableInTouchMode(true);
        PointerIcon hidden = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL);
        setPointerIcon(hidden);
        setContentDescription("Pantalla remota del Mac");

        surface = new SurfaceView(context);
        surface.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        surface.setPointerIcon(hidden);
        addView(surface, new FrameLayout.LayoutParams(-1, -1));
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                if (smoothVideo && Build.VERSION.SDK_INT >= DirectVideoSurface.MIN_API) {
                    try {
                        directVideo = new DirectVideoSurface(surface, videoWidth, videoHeight, directVideoFailed);
                        connection.attachSurface(directVideo.surface(), true);
                    } catch (RuntimeException error) {
                        Log.w("MacDisplayVideo", "Unable to open direct presentation", error);
                        directVideoFailed.run();
                    }
                    return;
                }
                Surface target = holder.getSurface();
                target.setFrameRate(120, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
                connection.attachSurface(target, false);
            }

            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (directVideo != null && Build.VERSION.SDK_INT >= DirectVideoSurface.MIN_API) {
                    directVideo.resize(surface.getWidth(), surface.getHeight());
                }
            }

            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                connection.surfaceLost();
                if (directVideo != null && Build.VERSION.SDK_INT >= DirectVideoSurface.MIN_API) {
                    directVideo.close();
                    directVideo = null;
                }
            }
        });
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        float scale = Math.min((float) getWidth() / videoWidth, (float) getHeight() / videoHeight);
        int width = Math.round(videoWidth * scale);
        int height = Math.round(videoHeight * scale);
        int x = (getWidth() - width) / 2;
        int y = (getHeight() - height) / 2;
        imageArea.set(x, y, x + width, y + height);
        surface.layout(x, y, x + width, y + height);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN -> {
                if (imageArea.contains(event.getX(), event.getY())) {
                    requestFocus();
                    if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                        requestPointerCapture();
                    }
                    pointer = event.getPointerId(0);
                    button = (event.getButtonState() & (MotionEvent.BUTTON_SECONDARY
                            | MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0 ? 1 : 0;
                    initialX = event.getX();
                    initialY = event.getY();
                    if (event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) {
                        press(event.getPressure());
                    }
                }
            }
            case MotionEvent.ACTION_POINTER_DOWN -> {
                if (!scrolling && event.getPointerCount() == 2
                        && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                        && event.getToolType(1) == MotionEvent.TOOL_TYPE_FINGER) {
                    releasePointer();
                    scrolling = true;
                    scrollIdA = event.getPointerId(0);
                    scrollIdB = event.getPointerId(1);
                    scrollX = (event.getX(0) + event.getX(1)) / 2;
                    scrollY = (event.getY(0) + event.getY(1)) / 2;
                    pointer("move", scrollX, scrollY, 0, 0);
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                if (scrolling) {
                    int a = event.findPointerIndex(scrollIdA);
                    int b = event.findPointerIndex(scrollIdB);
                    if (a >= 0 && b >= 0) {
                        float x = (event.getX(a) + event.getX(b)) / 2;
                        float y = (event.getY(a) + event.getY(b)) / 2;
                        scroll(x - scrollX, y - scrollY);
                        scrollX = x;
                        scrollY = y;
                    }
                } else {
                    int active = event.findPointerIndex(pointer);
                    if (active >= 0) {
                        float x = event.getX(active);
                        float y = event.getY(active);
                        float pressure = event.getPressure(active);
                        if (!buttonDown && Math.hypot(x - initialX, y - initialY) >= touchSlop) {
                            press(pressure);
                        }
                        if (buttonDown) {
                            pointer("move", x, y, pressure, button);
                        }
                    }
                }
            }
            case MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                int id = event.getPointerId(index);
                if (id == pointer) {
                    if (!buttonDown) {
                        press(0);
                    }
                    pointer("up", event.getX(index), event.getY(index), 0, button);
                    resetPointer();
                    performClick();
                }
                if (id == scrollIdA || id == scrollIdB || action == MotionEvent.ACTION_UP) {
                    scrolling = false;
                }
            }
            case MotionEvent.ACTION_CANCEL -> {
                releasePointer();
                scrolling = false;
            }
            default -> { }
        }
        return true;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override
    public boolean onHoverEvent(MotionEvent event) {
        if ((event.getActionMasked() == MotionEvent.ACTION_HOVER_MOVE
                || event.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER)
                && pointer == -1 && imageArea.contains(event.getX(), event.getY())) {
            pointer("move", event.getX(), event.getY(), 0, 0);
            if (event.isFromSource(InputDevice.SOURCE_MOUSE) && hasWindowFocus()) {
                requestFocus();
                requestPointerCapture();
            }
            return true;
        }
        return super.onHoverEvent(event);
    }

    @Override
    public void onPointerCaptureChange(boolean captured) {
        super.onPointerCaptureChange(captured);
        touchpadDevice = -1;
        touchpadContact = -1;
        if (captured) {
            releasePointer();
        } else if (capturedButton >= 0) {
            pointer("up", previousX, previousY, 0, capturedButton);
            capturedButton = -1;
        }
    }

    @Override
    public boolean onCapturedPointerEvent(MotionEvent event) {
        if (imageArea.isEmpty()) {
            return true;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_SCROLL) {
            scroll(event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 45,
                    event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 45);
            return true;
        }
        if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
            moveFromTouchpad(event, action);
        } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) {
            float dx = event.getX();
            float dy = event.getY();
            for (int i = 0; i < event.getHistorySize(); i++) {
                dx += event.getHistoricalX(i);
                dy += event.getHistoricalY(i);
            }
            moveCapturedPointer(dx, dy);
        }
        int buttons = event.getButtonState();
        int next = (buttons & MotionEvent.BUTTON_PRIMARY) != 0 ? 0
                : (buttons & MotionEvent.BUTTON_SECONDARY) != 0 ? 1 : -1;
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            next = -1;
        }
        if (capturedButton != next) {
            if (capturedButton >= 0) {
                pointer("up", previousX, previousY, 0, capturedButton);
            }
            if (next >= 0) {
                pointer("down", previousX, previousY, 1, next);
            }
            capturedButton = next;
        }
        return true;
    }

    private void moveFromTouchpad(MotionEvent event, int action) {
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || (action == MotionEvent.ACTION_POINTER_UP && event.getActionIndex() == 0)) {
            touchpadContact = -1;
            return;
        }
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_HOVER_MOVE) {
            return;
        }
        // Captured touchpads report absolute contact positions. Some Android versions omit relative axes.
        int device = event.getDeviceId();
        int contact = event.getPointerId(0);
        float x = event.getX();
        float y = event.getY();
        if (device != touchpadDevice || touchpadContact == -1) {
            rotatedSamsungTouchpad = hasRotatedSamsungAxes(event.getDevice());
        }
        if (action != MotionEvent.ACTION_DOWN && device == touchpadDevice && contact == touchpadContact) {
            float dx = x - touchpadX;
            float dy = y - touchpadY;
            if (rotatedSamsungTouchpad) {
                moveCapturedPointer(dy, -dx);
            } else {
                moveCapturedPointer(dx, dy);
            }
        }
        touchpadDevice = device;
        touchpadContact = contact;
        touchpadX = x;
        touchpadY = y;
    }

    private static boolean hasRotatedSamsungAxes(InputDevice device) {
        if (device == null || !device.getName().equals("sec_touchpad_pogo")) {
            return false;
        }
        // The Book Cover swaps its axes. Android can still expose the old mouse ranges
        // when the first raw touchpad event arrives after requesting pointer capture.
        InputDevice.MotionRange x = device.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_TOUCHPAD);
        InputDevice.MotionRange y = device.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_TOUCHPAD);
        return x == null || y == null || x.getRange() < y.getRange();
    }

    private void moveCapturedPointer(float dx, float dy) {
        if (dx == 0 && dy == 0) {
            return;
        }
        pointer("move", limit(previousX + dx, imageArea.left, imageArea.right),
                limit(previousY + dy, imageArea.top, imageArea.bottom), 0, Math.max(0, capturedButton));
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            scroll(event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 45,
                    event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 45);
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    void resetLocalState() {
        resetPointer();
        capturedButton = -1;
        touchpadContact = -1;
        scrolling = false;
    }

    private void press(float pressure) {
        buttonDown = true;
        pointer("down", initialX, initialY, pressure, button);
    }

    private void resetPointer() {
        pointer = -1;
        buttonDown = false;
    }

    private void releasePointer() {
        if (buttonDown) {
            pointer("up", previousX, previousY, 0, button);
        }
        resetPointer();
    }

    private void pointer(String action, float x, float y, float pressure, int button) {
        if (imageArea.isEmpty()) {
            return;
        }
        previousX = x;
        previousY = y;
        try {
            connection.send(new JSONObject().put("type", "pointer").put("action", action)
                    .put("x", limit((x - imageArea.left) / imageArea.width(), 0, 1))
                    .put("y", limit((y - imageArea.top) / imageArea.height(), 0, 1))
                    .put("pressure", limit(pressure, 0, 1)).put("button", button));
        } catch (JSONException error) {
            throw new IllegalArgumentException(error);
        }
    }

    private void scroll(float dx, float dy) {
        try {
            connection.send(new JSONObject().put("type", "scroll")
                    .put("dx", limit(dx, -1200, 1200)).put("dy", limit(dy, -1200, 1200)));
        } catch (JSONException error) {
            throw new IllegalArgumentException(error);
        }
    }

    private static float limit(float value, float min, float max) {
        return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : 0;
    }
}
