package org.audacityport.android;

/**
 * Turns finger movement on the touchscreen into a mouse, the way a laptop
 * touchpad does. No Android classes here, so it can be tested on a desktop.
 *
 * One finger moves the pointer, a tap clicks, holding still then moving drags,
 * a two-finger tap right-clicks, two fingers moving scroll, and a pinch zooms.
 */
final class TrackpadMouse {
    interface Out {
        void move(float x, float y, boolean dragging);
        void press(boolean secondary, float x, float y);
        void release(boolean secondary, float x, float y);
        void scroll(float x, float y, float horizontal, float vertical);
        void zoom(int steps);       // positive zooms in
    }

    static final long TAP_MS = 300;
    static final long HOLD_MS = 450;

    private final Out out;
    private final TrackpadScroll scroller = new TrackpadScroll();

    private final TwoFingers two = new TwoFingers();
    private boolean pinch = true;

    private float x, y, width, height;
    private float speed = 1.5f;
    private float slop = 16f;

    private float startX, startY, lastX, lastY;
    private long downAt;
    private boolean active, moved, dragging, twoFingers;

    TrackpadMouse(Out out) {
        this.out = out;
    }

    void setBounds(float w, float h) {
        if (width == 0 && height == 0) {
            x = w / 2;
            y = h / 2;
        }
        width = w;
        height = h;
        x = clamp(x, w);
        y = clamp(y, h);
    }

    void setSpeed(float value) { speed = value; }

    /** How far a finger may wobble, in pixels, and still count as holding still. */
    void setSlop(float pixels) { slop = pixels; }

    void setPinch(boolean on) { pinch = on; }

    float x() { return x; }

    float y() { return y; }

    void down(long time, float fx, float fy) {
        active = true;
        moved = dragging = twoFingers = false;
        downAt = time;
        startX = lastX = fx;
        startY = lastY = fy;
    }

    /** A second finger landed; (cx, cy) is the midpoint of the two, span their distance. */
    void secondFinger(float cx, float cy, float span) {
        if (!active || twoFingers) {
            return;
        }
        endDrag();
        twoFingers = true;
        moved = false;
        startX = cx;
        startY = cy;
        two.begin(cx, cy, span);
        scroller.begin(cx, cy);
    }

    /** (fx, fy) is the finger, or the midpoint when fingers is 2 or more. */
    void move(float fx, float fy, int fingers, float span) {
        if (!active || (twoFingers && fingers < 2)) {
            return;     // one finger left over from a scroll: ignore it
        }
        if (twoFingers) {
            int kind = two.kind(fx, fy, span, slop, pinch);
            if (kind == TwoFingers.UNDECIDED) {
                return;
            }
            moved = true;       // no right click when the fingers lift
            if (kind == TwoFingers.PINCH) {
                int steps = two.steps(span);
                if (steps != 0) {
                    out.zoom(steps);
                }
                return;
            }
            float[] notches = scroller.move(fx, fy, (int) width, (int) height);
            if (notches[0] != 0 || notches[1] != 0) {
                out.scroll(x, y, notches[0], notches[1]);
            }
            return;
        }
        boolean far = Math.hypot(fx - startX, fy - startY) > slop;
        if (!moved) {
            if (!far) {
                return;
            }
            moved = true;       // start from here, so the pointer does not jump
        } else {
            x = clamp(x + (fx - lastX) * speed, width);
            y = clamp(y + (fy - lastY) * speed, height);
            out.move(x, y, dragging);
        }
        lastX = fx;
        lastY = fy;
    }

    /** Call HOLD_MS after down(). Returns true when a drag has started. */
    boolean hold(long time) {
        if (!active || moved || dragging || twoFingers || time - downAt < HOLD_MS) {
            return false;
        }
        dragging = true;
        out.move(x, y, false);
        out.press(false, x, y);
        return true;
    }

    void up(long time) {
        if (!active) {
            return;
        }
        if (dragging) {
            endDrag();
        } else if (!moved && time - downAt < TAP_MS) {
            out.move(x, y, false);
            out.press(twoFingers, x, y);
            out.release(twoFingers, x, y);
        }
        active = false;
        scroller.end();
    }

    void cancel() {
        endDrag();
        active = false;
        scroller.end();
    }

    private void endDrag() {
        if (dragging) {
            out.release(false, x, y);
            dragging = false;
        }
    }

    private static float clamp(float value, float size) {
        return Math.max(0, Math.min(Math.max(0, size - 1), value));
    }
}
