package org.audacityport.android;

/**
 * Tells a two-finger scroll from a pinch, and counts the zoom steps of a pinch.
 * No Android classes here, so it can be tested on a desktop.
 */
final class TwoFingers {
    static final int UNDECIDED = 0;
    static final int SCROLL = 1;
    static final int PINCH = 2;

    /** How much further apart (or closer) the fingers go for one zoom step. */
    static final float STEP = 1.2f;

    private float startX, startY, startSpan, reference;
    private int kind;

    void begin(float x, float y, float span) {
        startX = x;
        startY = y;
        startSpan = reference = Math.max(1f, span);
        kind = UNDECIDED;
    }

    /**
     * (x, y) is the midpoint and span the distance between the fingers. Once
     * decided, the kind stays the same until the next begin().
     */
    int kind(float x, float y, float span, float slop, boolean pinchAllowed) {
        if (kind == UNDECIDED) {
            double spread = Math.abs(span - startSpan);
            double pan = Math.hypot(x - startX, y - startY);
            if (pinchAllowed && spread > slop * 1.5f && spread > pan) {
                kind = PINCH;
            } else if (pan > slop) {
                kind = SCROLL;
            }
        }
        return kind;
    }

    /** Zoom steps since the last call: positive zooms in. */
    int steps(float span) {
        int steps = 0;
        float now = Math.max(1f, span);
        while (now >= reference * STEP) {
            reference *= STEP;
            steps++;
        }
        while (now <= reference / STEP) {
            reference /= STEP;
            steps--;
        }
        return steps;
    }
}
