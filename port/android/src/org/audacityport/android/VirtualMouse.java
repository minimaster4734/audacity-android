package org.audacityport.android;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Feeds TrackpadMouse from touch events, draws the pointer, and sends Qt mouse events. */
final class VirtualMouse implements TrackpadMouse.Out {
    /** Delivers events to the views without passing through the activity's own overrides. */
    interface Target {
        void touch(MotionEvent e);
        void generic(MotionEvent e);
        void zoom(int steps);
    }

    private final Activity activity;
    private final Target target;
    private final TrackpadMouse mouse = new TrackpadMouse(this);
    private final Pointer pointer;
    private long pressedAt;
    private int buttons;

    private final Runnable holdCheck = new Runnable() {
        @Override
        public void run() {
            if (mouse.hold(SystemClock.uptimeMillis())) {
                pointer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        }
    };

    VirtualMouse(Activity activity, Target target) {
        this.activity = activity;
        this.target = target;
        pointer = new Pointer(activity);
        mouse.setSlop(ViewConfiguration.get(activity).getScaledTouchSlop());
        ((ViewGroup) activity.getWindow().getDecorView()).addView(pointer,
                new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
        setVisible(false);
    }

    void setVisible(boolean visible) {
        if (!visible) {
            pointer.removeCallbacks(holdCheck);
            mouse.cancel();
        }
        pointer.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void raise() {
        pointer.bringToFront();
    }

    void setSpeed(float speed) {
        mouse.setSpeed(speed);
    }

    void setPinch(boolean on) {
        mouse.setPinch(on);
    }

    void onTouch(MotionEvent e) {
        View decor = activity.getWindow().getDecorView();
        mouse.setBounds(decor.getWidth(), decor.getHeight());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mouse.down(e.getEventTime(), e.getX(), e.getY());
                pointer.postDelayed(holdCheck, TrackpadMouse.HOLD_MS);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                pointer.removeCallbacks(holdCheck);
                if (e.getPointerCount() == 2) {
                    mouse.secondFinger(middleX(e), middleY(e), span(e));
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() >= 2) {
                    mouse.move(middleX(e), middleY(e), e.getPointerCount(), span(e));
                } else {
                    mouse.move(e.getX(), e.getY(), 1, 0);
                }
                break;
            case MotionEvent.ACTION_UP:
                pointer.removeCallbacks(holdCheck);
                mouse.up(e.getEventTime());
                break;
            case MotionEvent.ACTION_CANCEL:
                pointer.removeCallbacks(holdCheck);
                mouse.cancel();
                break;
            default:
                break;
        }
        pointer.invalidate();
    }

    static float span(MotionEvent e) {
        return (float) Math.hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0));
    }

    static float middleX(MotionEvent e) {
        return (e.getX(0) + e.getX(1)) / 2;
    }

    static float middleY(MotionEvent e) {
        return (e.getY(0) + e.getY(1)) / 2;
    }

    @Override
    public void move(float x, float y, boolean dragging) {
        if (dragging) {
            send(MotionEvent.ACTION_MOVE, x, y, buttons, 0, 0, false);
        } else {
            send(MotionEvent.ACTION_HOVER_MOVE, x, y, 0, 0, 0, true);
        }
    }

    @Override
    public void press(boolean secondary, float x, float y) {
        pressedAt = SystemClock.uptimeMillis();
        buttons = secondary ? MotionEvent.BUTTON_SECONDARY : MotionEvent.BUTTON_PRIMARY;
        send(MotionEvent.ACTION_DOWN, x, y, buttons, 0, 0, false);
    }

    @Override
    public void release(boolean secondary, float x, float y) {
        send(MotionEvent.ACTION_UP, x, y, 0, 0, 0, false);
        buttons = 0;
    }

    @Override
    public void scroll(float x, float y, float horizontal, float vertical) {
        send(MotionEvent.ACTION_SCROLL, x, y, 0, horizontal, vertical, true);
    }

    /** A finger held still in direct touch mode: from here on it drags with the left button. */
    void dragStart(float x, float y) {
        pressedAt = SystemClock.uptimeMillis();
        buttons = MotionEvent.BUTTON_PRIMARY;
        send(MotionEvent.ACTION_DOWN, x, y, buttons, 0, 0, false);
    }

    void dragMove(float x, float y) {
        send(MotionEvent.ACTION_MOVE, x, y, buttons, 0, 0, false);
    }

    void dragEnd(float x, float y) {
        send(MotionEvent.ACTION_UP, x, y, 0, 0, 0, false);
        buttons = 0;
    }

    @Override
    public void zoom(int steps) {
        target.zoom(steps);
    }

    private void send(int action, float x, float y, int buttonState,
            float horizontal, float vertical, boolean generic) {
        MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        props.id = 0;
        props.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords at = new MotionEvent.PointerCoords();
        at.x = x;
        at.y = y;
        at.setAxisValue(MotionEvent.AXIS_HSCROLL, horizontal);
        at.setAxisValue(MotionEvent.AXIS_VSCROLL, vertical);
        long now = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(generic ? now : pressedAt, now, action, 1,
                new MotionEvent.PointerProperties[] {props},
                new MotionEvent.PointerCoords[] {at},
                0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        if (generic) {
            target.generic(e);
        } else {
            target.touch(e);
        }
        e.recycle();
    }

    /** An arrow drawn over the app. It takes no touches. */
    private final class Pointer extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();

        Pointer(Context context) {
            super(context);
            float d = context.getResources().getDisplayMetrics().density;
            arrow.moveTo(0, 0);
            arrow.lineTo(0, 18 * d);
            arrow.lineTo(4.5f * d, 14 * d);
            arrow.lineTo(8 * d, 21 * d);
            arrow.lineTo(11 * d, 19.5f * d);
            arrow.lineTo(7.5f * d, 13 * d);
            arrow.lineTo(13 * d, 13 * d);
            arrow.close();
            fill.setColor(Color.WHITE);
            edge.setColor(Color.BLACK);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(1.5f * d);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.translate(mouse.x(), mouse.y());
            canvas.drawPath(arrow, fill);
            canvas.drawPath(arrow, edge);
        }
    }
}
