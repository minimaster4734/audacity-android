package org.audacityport.android;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

public class ShortcutsTest {
    static final int UP = 24, DOWN = 25, MEDIA = 85;
    static final StringBuilder log = new StringBuilder();
    static long now;
    static final TreeMap<Long, List<Runnable>> timers = new TreeMap<>();

    static final Shortcuts.Host HOST = new Shortcuts.Host() {
        public void schedule(Runnable what, long delay) {
            timers.computeIfAbsent(now + delay, k -> new ArrayList<>()).add(what);
        }
        public void cancel(Runnable what) {
            for (List<Runnable> l : timers.values()) l.remove(what);
        }
        public void run(String action) { log.append(action).append(' '); }
        public void usual(int key) { log.append("usual").append(key).append(' '); }
        public void buzz() { log.append("buzz "); }
    };

    static void advance(long ms) {
        long target = now + ms;
        while (true) {
            Long next = timers.isEmpty() ? null : timers.firstKey();
            if (next == null || next > target) break;
            now = next;
            for (Runnable r : new ArrayList<>(timers.remove(next))) r.run();
        }
        now = target;
    }

    static String take() { String s = log.toString().trim(); log.setLength(0); return s; }
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what + " got: " + log); }
    static void is(String expected, String what) {
        String got = take();
        if (!got.equals(expected)) throw new AssertionError(what + ": expected [" + expected + "] got [" + got + "]");
    }

    static boolean key(Shortcuts s, int code, boolean down) { return s.onKey(code, down, 0); }

    static Shortcuts engine(Shortcuts.Binding... b) {
        Shortcuts s = new Shortcuts(HOST, 500);
        List<Shortcuts.Binding> list = new ArrayList<>();
        for (Shortcuts.Binding x : b) list.add(x);
        s.setBindings(list);
        timers.clear(); log.setLength(0);
        return s;
    }

    static Shortcuts.Binding bind(boolean lng, String action, int... keys) {
        return new Shortcuts.Binding(keys, lng, action, action);
    }

    public static void main(String[] args) {
        // keys with no shortcut are not ours
        Shortcuts s = engine(bind(false, "undo", UP));
        check(!key(s, DOWN, true), "unbound key passes");
        check(!key(s, DOWN, false), "unbound key passes (up)");
        check(!key(s, 29, true), "letter passes");

        // short press: fires on release, not before
        s = engine(bind(false, "undo", UP));
        check(key(s, UP, true), "consumed");
        is("", "nothing yet on press");
        advance(100);
        key(s, UP, false);
        is("undo", "short press fires on release");

        // short press that is held too long still counts as short when nothing is bound for long
        s = engine(bind(false, "undo", UP));
        key(s, UP, true); advance(2000); key(s, UP, false);
        is("undo", "slow release with no long shortcut");

        // long press: fires while held, once, with a buzz; release does nothing
        s = engine(bind(true, "fade", UP));
        key(s, UP, true); advance(499); is("", "not yet");
        advance(2); is("buzz fade", "long press fires");
        s.onKey(UP, true, 1); advance(3000); is("", "repeats and more time do nothing");
        key(s, UP, false); is("", "release after long does nothing");

        // long bound only: a quick tap gives the volume its usual job
        s = engine(bind(true, "fade", UP));
        key(s, UP, true); advance(100); key(s, UP, false);
        is("usual24", "short tap without short shortcut");

        // both short and long on one key
        s = engine(bind(false, "undo", UP), bind(true, "fade", UP));
        key(s, UP, true); advance(100); key(s, UP, false); is("undo", "short");
        key(s, UP, true); advance(600); is("buzz fade", "long"); key(s, UP, false); is("", "no short after long");

        // combination, no long variant: fires when the second key goes down, once
        s = engine(bind(false, "split", UP, DOWN), bind(false, "undo", UP), bind(false, "redo", DOWN));
        key(s, UP, true); advance(20); key(s, DOWN, true); is("split", "combo fires at once");
        advance(50); key(s, UP, false); key(s, DOWN, false); is("", "no single shortcuts after a combo");
        // then single taps still work
        key(s, UP, true); key(s, UP, false); is("undo", "single after combo");
        key(s, DOWN, true); key(s, DOWN, false); is("redo", "other single");

        // combo given in the other order
        key(s, DOWN, true); key(s, UP, true); is("split", "combo in the other order");
        key(s, DOWN, false); key(s, UP, false); is("", "released");

        // single long on a key must not fire when the combo happens
        s = engine(bind(true, "fade", UP), bind(false, "split", UP, DOWN));
        key(s, UP, true); advance(300); key(s, DOWN, true); is("split", "combo");
        advance(1000); is("", "the long press of the first key is cancelled");
        key(s, UP, false); key(s, DOWN, false); is("", "no extra");

        // combo with only a long variant: short hold does nothing (and no volume change)
        s = engine(bind(true, "export", UP, DOWN));
        key(s, UP, true); key(s, DOWN, true); advance(100); key(s, UP, false); key(s, DOWN, false);
        is("", "pair released early, nothing bound for short");
        key(s, UP, true); key(s, DOWN, true); advance(600); is("buzz export", "pair long press");
        key(s, UP, false); key(s, DOWN, false); is("", "release after pair long");

        // pair with both short and long variants: short is decided on release
        s = engine(bind(false, "split", UP, DOWN), bind(true, "export", UP, DOWN));
        key(s, UP, true); key(s, DOWN, true); advance(50); is("", "waits");
        key(s, DOWN, false); is("split", "short pair fires on release"); key(s, UP, false); is("", "once");
        key(s, UP, true); key(s, DOWN, true); advance(600); is("buzz export", "long pair");
        key(s, UP, false); key(s, DOWN, false); is("", "once");

        // first key tapped and released before the second: no combo
        s = engine(bind(false, "split", UP, DOWN), bind(false, "undo", UP));
        key(s, UP, true); key(s, UP, false); is("undo", "tap");
        key(s, DOWN, true); key(s, DOWN, false); is("usual25", "other key alone is a plain tap");

        // a key already long-pressed does not make a combo afterwards
        s = engine(bind(true, "fade", UP), bind(false, "split", UP, DOWN));
        key(s, UP, true); advance(600); is("buzz fade", "long");
        key(s, DOWN, true); is("", "no combo after the long press has fired");
        key(s, DOWN, false); key(s, UP, false); is("usual25", "second key is a plain tap");

        // reserved key (key bar button) is left alone
        s = engine(bind(false, "undo", UP));
        s.setReserved(UP);
        check(!key(s, UP, true), "reserved passes");

        // release with no press seen: swallowed, no action
        s = engine(bind(false, "undo", UP));
        check(key(s, UP, false), "stray release is ours");
        is("", "and does nothing");

        // reset forgets pending long presses
        s = engine(bind(true, "fade", UP));
        key(s, UP, true); s.reset(); advance(2000); is("", "reset cancels");

        // new bindings take effect and stop old timers
        s = engine(bind(true, "fade", UP));
        key(s, UP, true); s.setBindings(new ArrayList<>()); advance(2000); is("", "bindings replaced");
        check(!key(s, UP, false), "no longer ours");

        // media key as a trigger
        s = engine(bind(false, "play", MEDIA));
        key(s, MEDIA, true); key(s, MEDIA, false); is("play", "other key");

        // allowed keys
        check(Shortcuts.allowed(24, false), "volume up allowed");
        check(Shortcuts.allowed(85, false), "media allowed");
        check(!Shortcuts.allowed(4, false), "back refused");
        check(!Shortcuts.allowed(29, true), "letters refused");
        check(!Shortcuts.allowed(62, false), "space refused");
        check(!Shortcuts.allowed(113, false), "control refused");

        // storing
        List<Shortcuts.Binding> list = new ArrayList<>();
        list.add(new Shortcuts.Binding(new int[]{25, 24}, true, "action://trackedit/clip-split", "Split | clip"));
        list.add(new Shortcuts.Binding(new int[]{24}, false, "android://keybar", "Key bar"));
        String text = Shortcuts.encode(list);
        List<Shortcuts.Binding> back = Shortcuts.decode(text);
        check(back.size() == 2, "two read back");
        check(back.get(0).keys[0] == 24 && back.get(0).keys[1] == 25 && back.get(0).longPress, "keys sorted, long");
        check(back.get(0).action.equals("action://trackedit/clip-split"), "action kept");
        check(back.get(0).title.equals("Split / clip"), "bar in a title replaced: " + back.get(0).title);
        check(!back.get(1).longPress && back.get(1).keys.length == 1, "second");
        check(Shortcuts.decode("garbage\n||\n1+x|S|a|b\n5+5|S|a|b\n\n24|S||x\n").isEmpty(), "damaged lines are dropped");
        check(Shortcuts.decode(null).isEmpty(), "null");
        check(Shortcuts.decode("24|S|a|t\n24|S|b|t\n").size() == 1, "duplicate trigger dropped");
        List<Shortcuts.Binding> replaced = Shortcuts.with(list, new Shortcuts.Binding(new int[]{24, 25}, true, "x", "X"));
        check(replaced.size() == 2 && replaced.get(1).action.equals("x"), "with() replaces the same trigger");
        check(Shortcuts.with(list, new Shortcuts.Binding(new int[]{24, 25}, false, "x", "X")).size() == 3, "other press kind is added");

        System.out.println("ShortcutsTest ok");
    }
}
