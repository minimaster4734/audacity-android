package org.audacityport.android;

public class TrackpadMouseTest {
    static final StringBuilder log = new StringBuilder();

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what + ": " + log);
    }

    static String take() {
        String s = log.toString().trim();
        log.setLength(0);
        return s;
    }

    public static void main(String[] args) {
        TrackpadMouse m = new TrackpadMouse(new TrackpadMouse.Out() {
            public void move(float x, float y, boolean drag) {
                log.append(drag ? "drag " : "move ");
            }
            public void press(boolean right, float x, float y) {
                log.append(right ? "Rdown " : "down ");
            }
            public void release(boolean right, float x, float y) {
                log.append(right ? "Rup " : "up ");
            }
            public void zoom(int steps) {
                log.append(steps > 0 ? "in" + steps + " " : "out" + -steps + " ");
            }
            public void scroll(float x, float y, float h, float v) {
                log.append(v < 0 ? "scrolldown " : "scrollup ");
            }
        });
        m.setBounds(2000, 1000);
        m.setSpeed(2f);
        check(m.x() == 1000 && m.y() == 500, "starts in the middle");

        m.down(0, 100, 100);
        m.move(105, 100, 1, 0);                        // wobble
        m.up(100);
        check(take().equals("move down up"), "tap clicks");

        m.down(1000, 100, 100);
        m.move(150, 100, 1, 0);                        // crosses the slop: no jump
        check(m.x() == 1000, "no jump");
        m.move(200, 100, 1, 0);
        check(m.x() == 1100 && take().equals("move"), "moves at the set speed");
        check(!m.hold(2000), "a moving finger does not start a drag");
        m.up(2100);
        check(take().equals(""), "moving does not click");

        m.down(3000, 100, 100);
        check(!m.hold(3100), "too early");
        check(m.hold(3450), "hold starts a drag");
        m.move(150, 100, 1, 0);
        m.move(200, 100, 1, 0);
        m.up(4000);
        check(take().equals("move down drag up"), "drag");

        m.down(5000, 100, 100);
        m.secondFinger(150, 100, 200);
        m.up(5100);
        check(take().equals("move Rdown Rup"), "two-finger tap is a right click");

        m.down(6000, 100, 100);
        m.secondFinger(150, 300, 200);
        m.move(150, 200, 2, 200);
        m.move(150, 150, 2, 200);
        float x = m.x();
        m.move(900, 900, 1, 0);                        // one finger left behind
        m.up(6100);
        check(take().equals("scrolldown scrolldown") && m.x() == x, "scroll");

        m.down(7000, 0, 0);
        m.move(-500, -500, 1, 0);
        m.move(-5000, -5000, 1, 0);
        m.up(7500);
        check(m.x() == 0 && m.y() == 0, "stays on the screen");

        take();
        m.down(8000, 100, 100);
        m.hold(8450);
        m.cancel();
        check(take().equals("move down up"), "cancel releases the button");
        take();
        m.down(9000, 100, 100);
        m.secondFinger(500, 500, 200);
        m.move(500, 500, 2, 215);                   // not yet a pinch
        m.move(502, 500, 2, 250);
        m.move(502, 500, 2, 300);
        m.up(9100);
        check(take().equals("in1 in1"), "spreading zooms in, without a right click");

        m.down(10000, 100, 100);
        m.secondFinger(500, 500, 400);
        m.move(500, 500, 2, 270);
        m.move(500, 700, 2, 270);                   // stays a pinch
        m.up(10500);
        check(take().equals("out2"), "closing zooms out and never turns into a scroll");

        m.setPinch(false);
        m.down(11000, 100, 100);
        m.secondFinger(500, 500, 200);
        m.move(500, 500, 2, 400);
        m.up(11100);
        check(take().equals("move Rdown Rup"), "no zoom when off");
        System.out.println("ok: virtual mouse");
    }
}
