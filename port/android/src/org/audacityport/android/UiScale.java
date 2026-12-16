package org.audacityport.android;

/** How much to shrink the desktop interface so that it fits a screen. */
final class UiScale {
    /* Room the desktop layout needs, in Android's density-independent pixels:
     * the tallest common dialogs are 640 high, the toolbars about 1100 wide. */
    static final float NEEDED_WIDTH = 1100f;
    static final float NEEDED_HEIGHT = 640f;

    private UiScale() {}

    /** The app is landscape only, so the longer side is the width. */
    static float forScreen(int sideA, int sideB, float density) {
        if (sideA <= 0 || sideB <= 0 || density <= 0f) {
            return 1f;
        }
        float width = Math.max(sideA, sideB) / density;
        float height = Math.min(sideA, sideB) / density;
        float scale = Math.min(width / NEEDED_WIDTH, height / NEEDED_HEIGHT);
        return Math.max(0.4f, Math.min(1f, scale));   // never enlarge
    }
}
