package org.audacityport.android;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;

/**
 * The link to the native side (src/app/androidbridge.cpp). Java leaves requests
 * here and the native code collects them; it reports back through the static
 * methods.
 */
public final class Bridge {
    interface Listener {
        /** Audio started or stopped playing or recording. */
        void busy(boolean busy);
    }

    private static final ArrayDeque<String> requests = new ArrayDeque<>();
    private static Context context;
    private static Listener listener;

    private Bridge() { }

    static synchronized void attach(Context to, Listener audio) {
        context = to.getApplicationContext();
        listener = audio;
    }

    /** verb is "interrupt", "open" (a file path) or "command" (an Audacity command). */
    static synchronized void post(String verb, String argument) {
        requests.add(verb + "\n" + argument);
    }

    static void command(String uri) {
        post("command", uri);
    }

    /** From native code: the next request, or null. */
    public static synchronized String poll() {
        return requests.poll();
    }

    /** From native code, on its own thread. */
    private static String actionList = "";

    /** Audacity's actions, one per line (code, name, description), sent by the native code. */
    public static synchronized void setActions(String list) {
        actionList = list == null ? "" : list;
    }

    static synchronized String actions() {
        return actionList;
    }

    public static void setBusy(final boolean busy) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                Listener to;
                synchronized (Bridge.class) {
                    to = listener;
                }
                if (to != null) {
                    to.busy(busy);
                }
            }
        });
    }

    /** From native code: the file Audacity has just exported. */
    public static synchronized void exported(String path) {
        if (context != null) {
            context.getSharedPreferences("android_options", Context.MODE_PRIVATE)
                    .edit().putString("lastExport", path).apply();
        }
    }
}
