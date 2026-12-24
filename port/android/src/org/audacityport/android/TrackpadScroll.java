package org.audacityport.android;

/**
 * Turns finger travel of a touchpad two-finger swipe into mouse wheel notches.
 *
 * Audacity scrolls a tenth of the view per notch, so one notch per tenth of the
 * window keeps the content moving 1:1 with the fingers. Signs follow Qt: content
 * follows the fingers (Android has already applied the natural-scrolling setting
 * to the finger position it reports).
 */
final class TrackpadScroll {
    private float lastX;
    private float lastY;
    private boolean tracking;

    void begin(float x, float y) {
        lastX = x;
        lastY = y;
        tracking = true;
    }

    void end() {
        tracking = false;
    }

    /** Returns {horizontal, vertical} notches since the previous position. */
    float[] move(float x, float y, int viewWidth, int viewHeight) {
        if (!tracking) {
            begin(x, y);
        }
        float h = (x - lastX) / Math.max(1f, viewWidth / 10f);
        float v = (y - lastY) / Math.max(1f, viewHeight / 10f);
        lastX = x;
        lastY = y;
        return new float[] {h, v};
    }
}
