package org.audacityport.android;

public class TrackpadScrollTest {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        TrackpadScroll t = new TrackpadScroll();
        t.begin(500, 500);
        float[] d = t.move(600, 450, 2000, 1000);   // right 100 px, up 50 px
        check(d[0] == 0.5f && d[1] == -0.5f, "direction and scale");
        d = t.move(600, 450, 2000, 1000);
        check(d[0] == 0f && d[1] == 0f, "no movement");
        t.end();
        d = t.move(10, 10, 2000, 1000);             // new gesture must not jump
        check(d[0] == 0f && d[1] == 0f, "no jump after end");
        d = t.move(20, 10, 0, 0);                   // view not laid out yet
        check(d[0] == 10f, "zero-size view");
        System.out.println("ok: trackpad scroll");
    }
}
