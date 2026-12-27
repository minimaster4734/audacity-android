package org.audacityport.android;

public class UiScaleTest {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // LG V60: 2460x1080 at density 2.75 (assumed), either way up
        float phone = UiScale.forScreen(1080, 2460, 2.75f);
        check(phone == UiScale.forScreen(2460, 1080, 2.75f), "orientation");
        check(2460 / (2.75f * phone) >= 1099.9f && 1080 / (2.75f * phone) >= 639.9f, "phone fits");
        check(UiScale.forScreen(2560, 1600, 2f) == 1f, "tablet is left alone");
        check(UiScale.forScreen(320, 480, 3f) == 0.4f, "lower limit");
        check(UiScale.forScreen(0, 0, 0f) == 1f, "unknown screen");
        System.out.println("ok: interface scale, phone = " + phone);
    }
}
