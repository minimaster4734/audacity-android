package org.audacityport.android;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shortcuts for Audacity's actions on the phone's keys: a short press, a long press, or
 * two keys pressed together, each doing the action the person chose.
 *
 * This class only decides what a series of key events means. It knows nothing about
 * Android, so it can be tested on its own.
 *
 * What happens to a key that has any shortcut:
 *  - a long press fires as soon as the key has been held long enough;
 *  - a short press fires when the key is let go, since only then is it known that it was
 *    not the start of a long press or of a combination;
 *  - two keys that have a combination fire when the second goes down (or, when the pair also
 *    has a long press, when they are let go after a short hold);
 *  - a key whose short press has no shortcut still does its usual job (the volume keys change
 *    the volume) when it is let go without anything else having happened.
 */
final class Shortcuts {
    /** What the engine needs from its surroundings. */
    interface Host {
        void schedule(Runnable what, long delayMillis);

        void cancel(Runnable what);

        /** Do an action: an Audacity action code, or one of Android's own ("android://..."). */
        void run(String action);

        /** A key without a short press shortcut was tapped: let it do its usual job. */
        void usual(int keyCode);

        /** Tell the person a long press has registered. */
        void buzz();
    }

    /** One shortcut: when the keys are pressed (short or long), do the action. */
    static final class Binding {
        final int[] keys;       // one key, or two for a combination; sorted
        final boolean longPress;
        final String action;
        final String title;     // for showing in lists

        Binding(int[] keys, boolean longPress, String action, String title) {
            int[] sorted = keys.clone();
            Arrays.sort(sorted);
            this.keys = sorted;
            this.longPress = longPress;
            this.action = action;
            this.title = title == null ? "" : title;
        }

        boolean sameTrigger(Binding other) {
            return longPress == other.longPress && Arrays.equals(keys, other.keys);
        }

        boolean has(int code) {
            for (int key : keys) {
                if (key == code) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Two keys held together. */
    private static final class Pair {
        Binding shortPress;
        Binding longPress;
        Runnable timer;
        boolean done;
    }

    private static final class Held {
        Runnable timer;
        Pair pair;
        boolean longFired;
    }

    private final Host host;
    private final long longMillis;
    private final Map<Integer, Held> held = new HashMap<>();
    private List<Binding> bindings = new ArrayList<>();
    private int reserved = -1;

    Shortcuts(Host host, long longMillis) {
        this.host = host;
        this.longMillis = longMillis;
    }

    void setBindings(List<Binding> list) {
        reset();
        bindings = new ArrayList<>(list);
    }

    /** A key that something else uses (the key bar's button): it is left alone. */
    void setReserved(int keyCode) {
        reserved = keyCode;
    }

    /** Forget keys that are down: their release may never arrive (the app was paused). */
    void reset() {
        for (Held state : held.values()) {
            cancel(state.timer);
            if (state.pair != null) {
                cancel(state.pair.timer);
            }
        }
        held.clear();
    }

    /**
     * One key event. Returns true when the key is ours and the event must not go on to
     * Audacity or to the system.
     */
    boolean onKey(int code, boolean down, int repeat) {
        if (code == reserved || !used(code)) {
            return false;
        }
        if (!down) {
            release(code);
            return true;
        }
        if (repeat > 0 && held.containsKey(code)) {
            return true;    // the key is being held: nothing new
        }
        press(code);
        return true;
    }

    private boolean used(int code) {
        for (Binding binding : bindings) {
            if (binding.has(code)) {
                return true;
            }
        }
        return false;
    }

    private Binding find(boolean longPress, int... keys) {
        int[] sorted = keys.clone();
        Arrays.sort(sorted);
        for (Binding binding : bindings) {
            if (binding.longPress == longPress && Arrays.equals(binding.keys, sorted)) {
                return binding;
            }
        }
        return null;
    }

    private void press(final int code) {
        Held old = held.remove(code);
        if (old != null) {
            cancel(old.timer);
        }
        final Held state = new Held();

        // is another key already down that makes a pair with this one?
        for (Map.Entry<Integer, Held> other : held.entrySet()) {
            int otherCode = other.getKey();
            Held otherState = other.getValue();
            if (otherState.longFired || otherState.pair != null) {
                continue;
            }
            final Binding shortPress = find(false, code, otherCode);
            final Binding longPress = find(true, code, otherCode);
            if (shortPress == null && longPress == null) {
                continue;
            }
            held.put(code, state);
            cancel(otherState.timer);
            otherState.timer = null;
            final Pair pair = new Pair();
            pair.shortPress = shortPress;
            pair.longPress = longPress;
            state.pair = pair;
            otherState.pair = pair;
            if (longPress == null) {
                pair.done = true;
                host.run(shortPress.action);     // nothing else to wait for
            } else {
                pair.timer = new Runnable() {
                    @Override
                    public void run() {
                        if (!pair.done) {
                            pair.done = true;
                            host.buzz();
                            host.run(pair.longPress.action);
                        }
                    }
                };
                host.schedule(pair.timer, longMillis);
            }
            return;
        }

        held.put(code, state);
        final Binding longPress = find(true, code);
        if (longPress != null) {
            state.timer = new Runnable() {
                @Override
                public void run() {
                    if (held.get(code) == state && state.pair == null && !state.longFired) {
                        state.longFired = true;
                        host.buzz();
                        host.run(longPress.action);
                    }
                }
            };
            host.schedule(state.timer, longMillis);
        }
    }

    private void release(int code) {
        Held state = held.remove(code);
        if (state == null) {
            return;     // the press happened before this started listening
        }
        cancel(state.timer);
        if (state.pair != null) {
            Pair pair = state.pair;
            if (!pair.done) {
                pair.done = true;
                cancel(pair.timer);
                if (pair.shortPress != null) {
                    host.run(pair.shortPress.action);
                }
            }
            return;
        }
        if (state.longFired) {
            return;
        }
        Binding shortPress = find(false, code);
        if (shortPress != null) {
            host.run(shortPress.action);
        } else {
            host.usual(code);
        }
    }

    private void cancel(Runnable timer) {
        if (timer != null) {
            host.cancel(timer);
        }
    }

    /* ------------------------------------------------------- what is allowed */

    /**
     * Keys that may start a shortcut: the ones that are not for typing or for moving about,
     * which Audacity needs. The volume, media, headset and camera keys qualify.
     */
    static boolean allowed(int code, boolean printing) {
        if (printing) {
            return false;
        }
        switch (code) {
            case 4:     // back
            case 3:     // home
            case 26:    // power
            case 187:   // app switch
            case 82:    // menu
            case 19: case 20: case 21: case 22: case 23:    // arrows and select
            case 61:    // tab
            case 62:    // space
            case 66:    // enter
            case 67:    // backspace
            case 111:   // escape
            case 112:   // forward delete
            case 59: case 60:                   // shift
            case 57: case 58:                   // alt
            case 113: case 114:                 // control
            case 117: case 118:                 // meta
            case 115: case 143: case 116:       // caps, num, scroll lock
            case 92: case 93: case 122: case 123:    // page up and down, home, end
            case 124:   // insert
                return false;
            default:
                return true;
        }
    }

    /* ----------------------------------------------------------- storing */

    static String encode(List<Binding> list) {
        StringBuilder text = new StringBuilder();
        for (Binding binding : list) {
            StringBuilder keys = new StringBuilder();
            for (int key : binding.keys) {
                keys.append(keys.length() == 0 ? "" : "+").append(key);
            }
            text.append(keys).append('|').append(binding.longPress ? 'L' : 'S').append('|')
                    .append(binding.action.replace('|', '/').replace('\n', ' ')).append('|')
                    .append(binding.title.replace('|', '/').replace('\n', ' ')).append('\n');
        }
        return text.toString();
    }

    /** Reads what encode wrote. Anything that does not make sense is left out. */
    static List<Binding> decode(String text) {
        List<Binding> list = new ArrayList<>();
        if (text == null) {
            return list;
        }
        for (String line : text.split("\n")) {
            String[] part = line.split("\\|", 4);
            if (part.length < 3 || part[2].isEmpty()) {
                continue;
            }
            try {
                String[] numbers = part[0].split("\\+");
                if (numbers.length < 1 || numbers.length > 2) {
                    continue;
                }
                int[] keys = new int[numbers.length];
                for (int i = 0; i < keys.length; i++) {
                    keys[i] = Integer.parseInt(numbers[i]);
                }
                if (keys.length == 2 && keys[0] == keys[1]) {
                    continue;
                }
                Binding binding = new Binding(keys, part[1].equals("L"), part[2], part.length > 3 ? part[3] : "");
                if (!contains(list, binding)) {
                    list.add(binding);
                }
            } catch (NumberFormatException ignored) {
                // a damaged line
            }
        }
        return list;
    }

    private static boolean contains(List<Binding> list, Binding binding) {
        for (Binding other : list) {
            if (other.sameTrigger(binding)) {
                return true;
            }
        }
        return false;
    }

    /** The list with this shortcut in it, replacing one that has the same keys and kind of press. */
    static List<Binding> with(List<Binding> list, Binding binding) {
        List<Binding> result = new ArrayList<>();
        for (Binding other : list) {
            if (!other.sameTrigger(binding)) {
                result.add(other);
            }
        }
        result.add(binding);
        return result;
    }
}
