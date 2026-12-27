package org.audacityport.android;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import org.qtproject.qt.android.bindings.QtActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class AudacityActivity extends QtActivity {
    private static final String TAG = "AudacityPort";
    private final TrackpadScroll trackpad = new TrackpadScroll();
    private boolean swiping;
    private final TwoFingers two = new TwoFingers();
    private boolean twoFingers;     // two fingers have been taken over from Qt
    private AndroidOptions options;
    private VirtualMouse virtualMouse;
    private boolean holdArmed;  // a direct finger is down and may become a drag
    private boolean holdDrag;   // a direct finger was held still: it now drags like a mouse
    private float holdX, holdY;
    private long holdDownTime;
    private final Runnable holdFire = new Runnable() {
        @Override
        public void run() {
            if (!holdArmed) {
                return;
            }
            holdArmed = false;
            // Qt has been following this finger as a touch: let it go, then press a mouse button
            MotionEvent cancel = MotionEvent.obtain(holdDownTime, SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_CANCEL, holdX, holdY, 0);
            cancel.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            AudacityActivity.super.dispatchTouchEvent(cancel);
            cancel.recycle();
            holdDrag = true;
            getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            virtualMouse.dragStart(holdX, holdY);
        }
    };
    private boolean asMouse;    // the current finger gesture drives the virtual mouse
    private KeyBar keyBar;
    private Shortcuts shortcuts;

    /** What the shortcuts do in this app: run actions, give the volume keys back their job. */
    private final Shortcuts.Host shortcutHost = new Shortcuts.Host() {
        @Override
        public void schedule(Runnable what, long delayMillis) {
            getWindow().getDecorView().postDelayed(what, delayMillis);
        }

        @Override
        public void cancel(Runnable what) {
            getWindow().getDecorView().removeCallbacks(what);
        }

        @Override
        public void run(String action) {
            if (!options.runOwnAction(action)) {
                Bridge.post("action", action);
            }
        }

        @Override
        public void usual(int keyCode) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        keyCode == KeyEvent.KEYCODE_VOLUME_UP ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI);
            } else {
                // only a long press is bound: a short one still does what the key does
                AudacityActivity.this.key(KeyEvent.ACTION_DOWN, keyCode, 0);
                AudacityActivity.this.key(KeyEvent.ACTION_UP, keyCode, 0);
            }
        }

        @Override
        public void buzz() {
            getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }
    };

    private void refreshShortcuts() {
        shortcuts.setBindings(options.shortcutsOn()
                ? options.shortcuts() : new ArrayList<Shortcuts.Binding>());
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        unpackShare();          // must finish before the native code starts
        options = new AndroidOptions(this);
        FilePicker.attach(this);
        Bridge.attach(this, new AudioGuard(this));
        fitInterfaceToScreen();  // Qt reads this once, while starting
        setEnvironment();
        super.onCreate(savedInstanceState);
        virtualMouse = new VirtualMouse(this, new VirtualMouse.Target() {
            @Override
            public void touch(MotionEvent e) {
                AudacityActivity.super.dispatchTouchEvent(e);
            }

            @Override
            public void generic(MotionEvent e) {
                dispatchGenericMotionEvent(e);
            }

            @Override
            public void zoom(int steps) {
                AudacityActivity.this.zoom(steps);
            }
        });
        keyBar = new KeyBar(this, new KeyBar.Keys() {
            @Override
            public void key(int action, int code, int meta) {
                AudacityActivity.this.key(action, code, meta);
            }

            @Override
            public void zoom(int steps) {
                AudacityActivity.this.zoom(steps);
            }
        }, new Runnable() {
            @Override
            public void run() {
                options.setKeyBar(false);
            }
        });
        options.install(virtualMouse, keyBar, new Runnable() {
            @Override
            public void run() {
                openFileAccess();
            }
        });
        shortcuts = new Shortcuts(shortcutHost, ViewConfiguration.getLongPressTimeout());
        refreshShortcuts();
        options.onShortcutsChanged(new Runnable() {
            @Override
            public void run() {
                refreshShortcuts();
            }
        });
        watchAudioDevices();
        requestAccess();
        if (savedInstanceState == null) {
            CardFiles.askAtStart(this);    // with the card, before anything is saved to it
            FilePicker.open(this, Sharing.incoming(getIntent()));
        }
    }

    /** "Open with" or "Share" while Audacity is already running. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        FilePicker.open(this, Sharing.incoming(intent));
    }

    @Override
    protected void onPause() {
        endHold();
        if (shortcuts != null) {
            shortcuts.reset();
        }
        if (keyBar != null) {
            keyBar.release();    // or Ctrl could stay down
        }
        super.onPause();
    }

    /* ------------------------------------------------------- native setup */

    /** Read by the native code, so set before it starts. */
    private void setEnvironment() {
        try {
            // where Nyquist and its plug-ins are
            Os.setenv("AUDACITY_PATH", new File(getFilesDir(), "share/bin").getAbsolutePath(), true);
            setPhoneLanguage();
            Os.setenv("AUDACITY_FILES_DIR", getFilesDir().getPath(), true);   // crash-report.txt
            String output = options.outputFolder();
            if (!output.isEmpty() && new File(output).isDirectory()) {
                Os.setenv("AUDACITY_OUTPUT_DIR", output, true);
                if (options.takeOutputChange()) {
                    Os.setenv("AUDACITY_OUTPUT_CHANGED", "1", true);
                }
            }
            if (new File(getFilesDir(), "debug-log").exists()) {
                // For tracking down crashes: touch files/debug-log, start Audacity, read logcat
                Os.setenv("AUDACITY_DEBUG_LOG", "1", true);
                Os.setenv("QT_LOGGING_RULES",
                        "qt.qpa.*=true;qt.pointer.*=true;kddockwidgets*=true", true);
            }
            String language = options.language();
            if (!language.isEmpty()) {
                Os.setenv("AU_LANGUAGE", language, true);
            }
        } catch (ErrnoException ex) {
            Log.w(TAG, "could not set the environment", ex);
        }
    }

    /**
     * Android leaves LANG unset, so Audacity would take the phone for having no
     * language and stay in English. This is what a Linux desktop would set.
     */
    private void setPhoneLanguage() throws ErrnoException {
        Locale phone = Locale.getDefault();
        String posix = LocaleNames.posix(phone.getLanguage(), phone.getScript(), phone.getCountry());
        List<String> installed = new ArrayList<>();
        for (Languages language : Languages.installed(getFilesDir())) {
            installed.add(language.code);
        }
        String translation = LocaleNames.best(phone.getLanguage(), phone.getScript(),
                phone.getCountry(), installed);
        Os.setenv("LANG", posix + ".UTF-8", true);
        Os.setenv("LANGUAGE", translation != null ? translation : posix, true);
    }

    private void watchAudioDevices() {
        AudioManager manager = (AudioManager) getSystemService(AUDIO_SERVICE);
        // also called right away, with the devices there are now
        manager.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                options.applyAudioDevices();
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
                options.applyAudioDevices();
            }
        }, null);
    }

    /* --------------------------------------------------------------- keys */

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        // keys this app makes up itself (the key bar) come from the virtual keyboard
        if (options != null && code == options.keyBarButton()
                && e.getDeviceId() != KeyCharacterMap.VIRTUAL_KEYBOARD) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                options.toggleKeyBar();
            }
            return true;    // the volume stays as it is
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            // Back closes what is open, like Esc; it never leaves Audacity.
            // Some phones also send it for a right click: ignore that one.
            if (!e.isFromSource(InputDevice.SOURCE_MOUSE)
                    && e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) {
                key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE, 0);
                key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE, 0);
            }
            return true;
        }
        // keys with a shortcut (keys this app makes up itself never do)
        if (shortcuts != null && options != null && e.getDeviceId() != KeyCharacterMap.VIRTUAL_KEYBOARD
                && (e.getAction() == KeyEvent.ACTION_DOWN || e.getAction() == KeyEvent.ACTION_UP)) {
            shortcuts.setReserved(options.keyBarButton());
            if (shortcuts.onKey(code, e.getAction() == KeyEvent.ACTION_DOWN, e.getRepeatCount())) {
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && shortcuts != null) {
            shortcuts.reset();    // a key let go elsewhere would never be seen to rise
        }
    }

    /* ------------------------------------------------------------- screen */

    private void fitInterfaceToScreen() {
        DisplayMetrics screen = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(screen);
        float scale = UiScale.forScreen(screen.widthPixels, screen.heightPixels, screen.density)
                * options.sizeFactor();
        try {
            Os.setenv("QT_SCALE_FACTOR", Float.toString(scale), true);
        } catch (ErrnoException ex) {
            Log.w(TAG, "could not set the interface scale", ex);
        }
    }

    /* ---------------------------------------------------------- trackpad */

    /* Android 14+ reports a touchpad two-finger swipe as a fake finger drag.
     * Left alone, Qt would treat it as a touch drag and select audio. Re-send it
     * as a mouse wheel event instead.
     *
     * Two fingers (on the screen, or a touchpad pinch) are taken over here when
     * pinch to zoom is on: Audacity's own views do not react to them. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            endHold();      // a lost UP must not leave the next touch dragging
            asMouse = options.trackpadMode()
                    && e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                    && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                    && !options.onButton(e)
                    && !keyBar.contains(e);
            twoFingers = false;
            swiping = Build.VERSION.SDK_INT >= 34
                    && e.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE;
            if (swiping) {
                trackpad.begin(e.getX(), e.getY());
            }
        }
        if (asMouse) {
            virtualMouse.onTouch(e);
            return true;
        }
        if (holdDrag) {
            if (action == MotionEvent.ACTION_MOVE) {
                virtualMouse.dragMove(e.getX(), e.getY());
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                holdDrag = false;
                virtualMouse.dragEnd(e.getX(), e.getY());
            }
            return true;
        }
        trackHold(e, action);
        if (twoFingers) {
            onTwoFingers(e);
            return true;
        }
        if (swiping) {
            if (action == MotionEvent.ACTION_MOVE) {
                sendWheel(e, e.getX(), e.getY());
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                trackpad.end();
                swiping = false;
            }
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 2
                && options.pinchToZoom()
                && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                && e.getToolType(1) == MotionEvent.TOOL_TYPE_FINGER) {
            MotionEvent cancel = MotionEvent.obtain(e);
            cancel.setAction(MotionEvent.ACTION_CANCEL);    // Qt forgets the first finger
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
            twoFingers = true;
            float x = VirtualMouse.middleX(e);
            float y = VirtualMouse.middleY(e);
            two.begin(x, y, VirtualMouse.span(e));
            trackpad.begin(x, y);
            return true;
        }
        return super.dispatchTouchEvent(e);
    }

    /* Direct touch: holding one finger still, then moving it, selects or drags like a
     * pressed mouse button. Moving at once, or a second finger, leaves it as a touch. */
    private void trackHold(MotionEvent e, int action) {
        View decor = getWindow().getDecorView();
        if (action == MotionEvent.ACTION_DOWN) {
            if (e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                    && e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                    && !options.onButton(e) && !keyBar.contains(e)) {
                holdArmed = true;
                holdX = e.getX();
                holdY = e.getY();
                holdDownTime = e.getDownTime();
                decor.removeCallbacks(holdFire);
                decor.postDelayed(holdFire, TrackpadMouse.HOLD_MS);
            }
            return;
        }
        if (!holdArmed) {
            return;
        }
        boolean moved = Math.hypot(e.getX() - holdX, e.getY() - holdY)
                > ViewConfiguration.get(this).getScaledTouchSlop();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN
                || (action == MotionEvent.ACTION_MOVE && moved)) {
            holdArmed = false;
            decor.removeCallbacks(holdFire);
        }
    }

    /** Drops a pending hold, or lets go of a held drag whose finger will never lift. */
    private void endHold() {
        holdArmed = false;
        if (getWindow() != null) {
            getWindow().getDecorView().removeCallbacks(holdFire);
        }
        if (holdDrag) {
            holdDrag = false;
            virtualMouse.dragEnd(holdX, holdY);
        }
    }

    private void onTwoFingers(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            trackpad.end();
            twoFingers = false;
            return;
        }
        if (action != MotionEvent.ACTION_MOVE || e.getPointerCount() < 2) {
            return;
        }
        float x = VirtualMouse.middleX(e);
        float y = VirtualMouse.middleY(e);
        float span = VirtualMouse.span(e);
        int kind = two.kind(x, y, span,
                ViewConfiguration.get(this).getScaledTouchSlop(), true);
        if (kind == TwoFingers.PINCH) {
            zoom(two.steps(span));
        } else if (kind == TwoFingers.SCROLL) {
            sendWheel(e, x, y);
        }
    }

    /* Audacity zooms with Ctrl+1 and Ctrl+3. Qt for Android sends wheel events
     * without modifiers, so Ctrl+wheel would only scroll. */
    private void zoom(int steps) {
        int code = steps > 0 ? KeyEvent.KEYCODE_1 : KeyEvent.KEYCODE_3;
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        boolean held = keyBar != null && keyBar.holdsCtrl();    // then leave Ctrl down
        for (int i = 0; i < Math.abs(steps); i++) {
            if (!held) {
                key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrl);
            }
            key(KeyEvent.ACTION_DOWN, code, ctrl);
            key(KeyEvent.ACTION_UP, code, ctrl);
            if (!held) {
                key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0);
            }
        }
    }

    private void key(int action, int code, int meta) {
        long now = SystemClock.uptimeMillis();
        dispatchKeyEvent(new KeyEvent(now, now, action, code, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
    }

    private void sendWheel(MotionEvent e, float x, float y) {
        float[] notches = trackpad.move(x, y,
                getWindow().getDecorView().getWidth(),
                getWindow().getDecorView().getHeight());
        if (notches[0] == 0 && notches[1] == 0) {
            return;
        }
        MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        props.id = 0;
        props.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords at = new MotionEvent.PointerCoords();
        at.x = x;
        at.y = y;
        at.setAxisValue(MotionEvent.AXIS_HSCROLL, notches[0]);
        at.setAxisValue(MotionEvent.AXIS_VSCROLL, notches[1]);
        MotionEvent wheel = MotionEvent.obtain(e.getDownTime(), e.getEventTime(),
                MotionEvent.ACTION_SCROLL, 1,
                new MotionEvent.PointerProperties[] {props},
                new MotionEvent.PointerCoords[] {at},
                e.getMetaState(), 0, 1f, 1f, e.getDeviceId(), 0,
                InputDevice.SOURCE_MOUSE, 0);
        dispatchGenericMotionEvent(wheel);
        wheel.recycle();
    }

    /* ------------------------------------------------- files, microphone */

    private void requestAccess() {
        List<String> wanted = new ArrayList<>();
        wanted.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT < 30) {
            wanted.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        wanted.removeIf(p -> checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED);
        if (!wanted.isEmpty()) {
            requestPermissions(wanted.toArray(new String[0]), 1);
        }
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            openAllFilesPage();
        }
    }

    /** Not every phone has the page for one app, or any such page at all. */
    private void openAllFilesPage() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException ex) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (ActivityNotFoundException none) {
                Log.w(TAG, "no page for file access", none);
            }
        }
    }

    /** From the options menu: the system page where file access is granted. */
    private void openFileAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            openAllFilesPage();
        } else {
            requestAccess();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == Sharing.PICK_TO_SHARE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Sharing.send(this, data.getData(), getContentResolver().getType(data.getData()));
            }
        } else if (!FilePicker.onResult(requestCode, resultCode, data)) {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    /* ------------------------------------------------------- bundled data */

    /** Copies assets/share to files/share, once per install or update. */
    private void unpackShare() {
        try {
            long updated = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).lastUpdateTime;
            File marker = new File(getFilesDir(), ".share-" + updated);
            if (marker.exists()) {
                return;
            }
            copyAsset(getAssets(), "share", new File(getFilesDir(), "share"));
            if (!marker.createNewFile()) {
                Log.w(TAG, "could not write " + marker);
            }
        } catch (IOException | PackageManager.NameNotFoundException ex) {
            Log.e(TAG, "unpacking data failed", ex);
        }
    }

    private static void copyAsset(AssetManager assets, String from, File to) throws IOException {
        String[] children = assets.list(from);
        if (children != null && children.length > 0) {
            if (!to.isDirectory() && !to.mkdirs()) {
                throw new IOException("cannot create " + to);
            }
            for (String child : children) {
                copyAsset(assets, from + "/" + child, new File(to, child));
            }
            return;
        }
        try (InputStream in = assets.open(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) > 0;) {
                out.write(buffer, 0, n);
            }
        }
    }
}
