package org.audacityport.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceInfo;
import android.os.Build;
import android.os.Environment;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.audacityport.android.Text.t;

/** The "Android" button at the top of the screen and the settings behind it. */
final class AndroidOptions {
    private static final String[] TOUCH = {"Direct touch", "Virtual mouse (trackpad)"};
    private static final String[] SPEED = {"Slow", "Normal", "Fast"};
    private static final float[] SPEEDS = {1f, 1.5f, 2.5f};
    private static final String[] ORIENTATION = {"Landscape", "Rotate with the phone", "Portrait"};
    private static final int[] ORIENTATIONS = {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_FULL_USER,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
    };
    private static final String[] SIZE = {"Smaller", "Normal", "Larger", "Largest"};
    private static final float[] SIZES = {0.85f, 1f, 1.15f, 1.3f};
    private static final String[] SCREEN_ON = {"Follow the phone", "Stay on"};

    private static final String[] PINCH = {"Off", "On"};
    private static final String[] KEY_BAR = {"Hidden", "Shown"};

    private final Activity activity;
    private final SharedPreferences prefs;
    private VirtualMouse mouse;
    private TextView button;
    private KeyBar keyBar;
    private Runnable requestFiles;

    AndroidOptions(Activity activity) {
        this.activity = activity;
        prefs = activity.getSharedPreferences("android_options", Context.MODE_PRIVATE);
        Languages.loadText(activity, language());
    }

    float sizeFactor() {
        return SIZES[choice("size", 1, SIZES.length)];
    }

    boolean trackpadMode() {
        return mouse != null && choice("touch", 0, TOUCH.length) == 1;
    }

    boolean pinchToZoom() {
        return choice("pinch", 1, PINCH.length) == 1;
    }

    /** The language chosen here, or "" to leave it to Audacity. */
    String language() {
        return prefs.getString("language", "");
    }

    /** The folder for projects and exports chosen here, or "" for Audacity's own. */
    String outputFolder() {
        return prefs.getString("outputFolder", "");
    }

    /** True once after the folder changed: Audacity then replaces what it remembered. */
    boolean takeOutputChange() {
        boolean changed = prefs.getBoolean("outputChanged", false);
        if (changed) {
            prefs.edit().putBoolean("outputChanged", false).apply();
        }
        return changed;
    }

    /** The key code that shows and hides the key bar; -1 for none. */
    int keyBarButton() {
        return prefs.getInt("barKeyCode", -1);
    }

    void setKeyBar(boolean shown) {
        prefs.edit().putInt("keybar", shown ? 1 : 0).apply();
        if (keyBar != null) {
            keyBar.show(shown);
        }
    }

    void toggleKeyBar() {
        setKeyBar(choice("keybar", 0, KEY_BAR.length) == 0);
    }

    /* ------------------------------------------------------------ shortcuts */

    private Runnable shortcutsChanged;

    /** Called whenever the shortcuts (or whether they are on) change. */
    void onShortcutsChanged(Runnable listener) {
        shortcutsChanged = listener;
    }

    boolean shortcutsOn() {
        return prefs.getInt("shortcutsOn", 1) == 1;
    }

    void setShortcutsOn(boolean on) {
        prefs.edit().putInt("shortcutsOn", on ? 1 : 0).apply();
        changed();
    }

    List<Shortcuts.Binding> shortcuts() {
        return Shortcuts.decode(prefs.getString("shortcuts", ""));
    }

    void saveShortcuts(List<Shortcuts.Binding> list) {
        prefs.edit().putString("shortcuts", Shortcuts.encode(list)).apply();
        changed();
    }

    private void changed() {
        if (shortcutsChanged != null) {
            shortcutsChanged.run();
        }
    }

    /** The actions of Android's own that a shortcut can do; false when the code is not one of them. */
    boolean runOwnAction(String code) {
        switch (code) {
            case "android://keybar":
                toggleKeyBar();
                return true;
            case "android://keyboard":
                if (keyBar != null) {
                    keyBar.toggleKeyboard();
                }
                return true;
            case "android://options":
                show();
                return true;
            case "android://touch":
                prefs.edit().putInt("touch", choice("touch", 0, TOUCH.length) == 0 ? 1 : 0).apply();
                apply();
                return true;
            default:
                return false;
        }
    }

    void applyAudioDevices() {
        AudioDevices.apply(activity, prefs);
    }

    /** True when a finger is on the button, which always reacts to direct touch. */
    boolean onButton(MotionEvent e) {
        Rect area = new Rect();
        return button != null && button.getGlobalVisibleRect(area)
                && area.contains((int) e.getX(), (int) e.getY());
    }

    /** Adds the button and the pointer above Qt's views and applies the saved choices. */
    void install(VirtualMouse virtualMouse, KeyBar bar, Runnable files) {
        mouse = virtualMouse;
        keyBar = bar;
        requestFiles = files;
        float d = activity.getResources().getDisplayMetrics().density;

        button = new TextView(activity);
        button.setText("⚙ Android");
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        button.setGravity(Gravity.CENTER);
        button.setPadding((int) (10 * d), 0, (int) (10 * d), 0);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0xcc4b4b55);
        shape.setCornerRadius(6 * d);
        button.setBackground(shape);
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                show();
            }
        });
        FrameLayout.LayoutParams where = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, (int) (22 * d), Gravity.TOP | Gravity.END);
        where.setMarginEnd((int) (28 * d));    // clear of rounded corners
        ((ViewGroup) activity.getWindow().getDecorView()).addView(button, where);
        mouse.raise();    // the pointer is drawn over the button too

        apply();
        if (!prefs.contains("touch")) {
            askHowToTouch();
        }
    }

    /** First start: a pointer you move, or tapping things directly. */
    private void askHowToTouch() {
        DialogInterface.OnClickListener answer = new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                boolean trackpad = which == DialogInterface.BUTTON_POSITIVE;
                prefs.edit().putInt("touch", trackpad ? 1 : 0).apply();
                apply();
                askOutputFolder();      // shown under the explanation
                if (trackpad) {
                    explain();
                }
            }
        };
        new AlertDialog.Builder(activity)
                .setTitle(t("How do you want to use the touchscreen?"))
                .setMessage(t("Virtual mouse: your finger moves a pointer, like a laptop trackpad.\n"
                        + "Direct touch: you tap things themselves.\n\n"
                        + "You can change this with the Android button at the top."))
                .setPositiveButton(t("Virtual mouse"), answer)
                .setNegativeButton(t("Direct touch"), answer)
                .setCancelable(false)
                .show();
    }

    /** First start, after the touch question: where projects and exports are kept. */
    private void askOutputFolder() {
        if (prefs.getBoolean("outputAsked", false)) {
            return;
        }
        prefs.edit().putBoolean("outputAsked", true).apply();
        new AlertDialog.Builder(activity)
                .setTitle(t("Where should Audacity save your files?"))
                .setMessage(t("Projects and exports will go into the folder you choose, where "
                        + "other apps can see them. Without one they stay in a private folder "
                        + "of Audacity.\n\nYou can change this later in the Android options."))
                .setPositiveButton(t("Choose a folder…"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        chooseOutputFolder();
                    }
                })
                .setNegativeButton(t("Later"), null)
                .setCancelable(false)
                .show();
    }

    private void chooseOutputFolder() {
        String start = outputFolder();
        FilePicker.chooseFolder(start.isEmpty() ? Environment.getExternalStorageDirectory().getPath()
                : start, new FilePicker.FolderListener() {
            @Override
            public void chosen(String path) {
                File folder = new File(path);
                if (path.isEmpty() || (!folder.isDirectory() && !folder.mkdirs())) {
                    return;
                }
                if (!FilePicker.canWrite(folder) && !CardFiles.allowed(path)) {
                    message(t("Android does not let Audacity write to that folder. "
                            + "Choose another one."));
                    return;
                }
                prefs.edit().putString("outputFolder", path).putBoolean("outputChanged", true)
                        .apply();
                // Audacity reads its folders while starting
                new AlertDialog.Builder(activity)
                        .setMessage(t("Audacity will restart now to use the new folder."))
                        .setPositiveButton(t("OK"), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                Intent restart = new Intent(activity, RestartActivity.class);
                                restart.putExtra(RestartActivity.AUDACITY_PROCESS,
                                        android.os.Process.myPid());
                                restart.putExtra(RestartActivity.KEEP_FILES, true);
                                activity.startActivity(restart);
                            }
                        })
                        // or finish what is open first: the folder is used from the next start
                        .setNegativeButton(t("Later"), null)
                        .setCancelable(false)
                        .show();
            }
        });
    }

    private void apply() {
        mouse.setSpeed(SPEEDS[choice("speed", 1, SPEEDS.length)]);
        mouse.setPinch(pinchToZoom());
        mouse.setVisible(trackpadMode());
        keyBar.show(choice("keybar", 0, KEY_BAR.length) == 1);
        applyAudioDevices();
        activity.setRequestedOrientation(
                ORIENTATIONS[choice("orientation", 0, ORIENTATIONS.length)]);
        if (choice("screenOn", 0, SCREEN_ON.length) == 1) {
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private int choice(String key, int fallback, int count) {
        int value = prefs.getInt(key, fallback);
        return value >= 0 && value < count ? value : fallback;
    }

    void show() {
        final List<String> rows = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        choiceRow(rows, actions, "Touch", "touch", TOUCH, 0);
        choiceRow(rows, actions, "Pointer speed", "speed", SPEED, 1);
        choiceRow(rows, actions, "Pinch to zoom", "pinch", PINCH, 1);
        choiceRow(rows, actions, "Key bar", "keybar", KEY_BAR, 0);
        row(rows, actions, t("Button for the key bar") + ": " + keyName(keyBarButton()),
                this::captureButton);
        choiceRow(rows, actions, "Orientation", "orientation", ORIENTATION, 0);
        choiceRow(rows, actions, "Interface size", "size", SIZE, 1);
        choiceRow(rows, actions, "Screen", "screenOn", SCREEN_ON, 0);
        row(rows, actions, t("Shortcuts") + ": "
                + (shortcutsOn() ? String.valueOf(shortcuts().size()) : t("Off")),
                () -> new ShortcutsUi(activity, this).open());
        row(rows, actions, t("Language") + ": " + languageName(), this::pickLanguage);
        row(rows, actions, t("Output folder") + ": "
                + (outputFolder().isEmpty() ? t("Automatic") : outputFolder()), this::chooseOutputFolder);
        // before Android 8.1 the audio system Audacity uses cannot be told which one
        if (Build.VERSION.SDK_INT >= 27) {
            deviceRow(rows, actions, "Sound output", AudioDevices.OUTPUT, true);
            deviceRow(rows, actions, "Microphone", AudioDevices.INPUT, false);
        }
        row(rows, actions, t("Share…"), this::share);
        row(rows, actions, t("Temporary files") + ": " + TempFiles.readable(TempFiles.size(temporaryFiles())),
                this::confirmDelete);
        row(rows, actions, t("File access…"), requestFiles);
        row(rows, actions, t("How the virtual mouse works"), this::explain);
        row(rows, actions, t("Exit Audacity"), AndroidOptions::exit);
        new AlertDialog.Builder(activity)
                .setTitle(t("Android options"))
                .setItems(rows.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int row) {
                        actions.get(row).run();
                    }
                })
                .setNegativeButton(t("Close"), null)
                .show();
    }

    private static void row(List<String> rows, List<Runnable> actions, String text, Runnable action) {
        rows.add(text);
        actions.add(action);
    }

    private void choiceRow(List<String> rows, List<Runnable> actions, final String title,
            final String key, final String[] names, final int fallback) {
        row(rows, actions, t(title) + ": " + t(names[choice(key, fallback, names.length)]),
                () -> pick(title, key, names, fallback));
    }

    private void pick(String title, final String key, String[] names, int fallback) {
        new AlertDialog.Builder(activity)
                .setTitle(t(title))
                .setSingleChoiceItems(Text.t(names), choice(key, fallback, names.length),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                prefs.edit().putInt(key, which).apply();
                                dialog.dismiss();
                                apply();
                                if (key.equals("size")) {
                                    needsRestart(t("Exit Audacity and open it again to see "
                                            + "the new size."));
                                } else {
                                    show();
                                }
                            }
                        })
                .setNegativeButton(t("Back"), null)
                .show();
    }

    private String languageName() {
        for (Languages language : Languages.installed(activity.getFilesDir())) {
            if (language.code.equals(language())) {
                return language.name;
            }
        }
        return t("Automatic");
    }

    private void pickLanguage() {
        final List<Languages> all = Languages.installed(activity.getFilesDir());
        String[] names = new String[all.size() + 1];
        names[0] = t("Automatic (the phone's language)");
        int current = 0;
        for (int i = 0; i < all.size(); i++) {
            names[i + 1] = all.get(i).name;
            if (all.get(i).code.equals(language())) {
                current = i + 1;
            }
        }
        new AlertDialog.Builder(activity)
                .setTitle(t("Language"))
                .setSingleChoiceItems(names, current, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        prefs.edit().putString("language",
                                which == 0 ? "" : all.get(which - 1).code).apply();
                        dialog.dismiss();
                        needsRestart(t("Exit Audacity and open it again to see "
                                + "the new language."));
                    }
                })
                .setNegativeButton(t("Back"), null)
                .show();
    }

    private void deviceRow(List<String> rows, List<Runnable> actions, final String title,
            final String key, final boolean output) {
        String current = t("Automatic");
        for (AudioDeviceInfo device : AudioDevices.list(activity, output)) {
            if (AudioDevices.key(device).equals(prefs.getString(key, ""))) {
                current = AudioDevices.name(device, output);
            }
        }
        row(rows, actions, t(title) + ": " + current, () -> pickDevice(title, key, output));
    }

    private void pickDevice(String title, final String key, boolean output) {
        final List<AudioDeviceInfo> devices = AudioDevices.list(activity, output);
        String[] names = new String[devices.size() + 1];
        names[0] = t("Automatic (Android decides)");
        int current = 0;
        for (int i = 0; i < devices.size(); i++) {
            names[i + 1] = AudioDevices.name(devices.get(i), output);
            if (AudioDevices.key(devices.get(i)).equals(prefs.getString(key, ""))) {
                current = i + 1;
            }
        }
        new AlertDialog.Builder(activity)
                .setTitle(t(title))
                .setSingleChoiceItems(names, current, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        prefs.edit().putString(key, which == 0 ? ""
                                : AudioDevices.key(devices.get(which - 1))).apply();
                        dialog.dismiss();
                        applyAudioDevices();
                        show();
                    }
                })
                .setNegativeButton(t("Back"), null)
                .show();
    }

    private void share() {
        final File last = new File(prefs.getString("lastExport", ""));
        if (!last.isFile()) {
            Sharing.chooseFile(activity);
            return;
        }
        String[] rows = {String.format(t("Last export: %s"), last.getName()), t("Choose a file…")};
        new AlertDialog.Builder(activity)
                .setTitle(t("Share"))
                .setItems(rows, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int row) {
                        if (row == 0) {
                            Sharing.send(activity, last);
                        } else {
                            Sharing.chooseFile(activity);
                        }
                    }
                })
                .setNegativeButton(t("Cancel"), null)
                .show();
    }

    /** Audacity's own quit, which asks about unsaved work. */
    private static void exit() {
        Bridge.command("command://app/quit");
    }

    private void needsRestart(String why) {
        new AlertDialog.Builder(activity)
                .setMessage(why)
                .setPositiveButton(t("Exit now"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        exit();
                    }
                })
                .setNegativeButton(t("Later"), null)
                .show();
    }

    private List<File> temporaryFiles() {
        return RestartActivity.temporaryFiles(activity);
    }

    /* The open project lives among these files, so Audacity has to be restarted.
     * RestartActivity does the deleting once this process is gone. */
    private void confirmDelete() {
        new AlertDialog.Builder(activity)
                .setTitle(t("Delete all temporary files?"))
                .setMessage(String.format(t("%s will be deleted: caches, logs, copies of files "
                        + "imported from cloud apps, and UNSAVED PROJECTS.\n\n"
                        + "Work you have not saved will be lost for good, including the project "
                        + "that is open now. Save it first if you want to keep it.\n\n"
                        + "Audacity will restart with an empty start screen."),
                        TempFiles.readable(TempFiles.size(temporaryFiles()))))
                .setPositiveButton(t("Delete and restart"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Intent restart = new Intent(activity, RestartActivity.class);
                        restart.putExtra(RestartActivity.AUDACITY_PROCESS,
                                android.os.Process.myPid());
                        activity.startActivity(restart);
                    }
                })
                .setNegativeButton(t("Cancel"), null)
                .show();
    }

    private void explain() {
        message(t("Move one finger to move the pointer.\n"
                + "Tap to click.\n"
                + "Hold still until it buzzes, then move, to drag or select.\n"
                + "Tap with two fingers to right-click.\n"
                + "Move two fingers to scroll.\n"
                + "Pinch with two fingers to zoom.\n\n"
                + "The Android button always reacts to a direct tap."));
    }

    /** Whatever is pressed next becomes the button: a volume key or any other. */
    private void captureButton() {
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(t("Button for the key bar"))
                .setMessage(t("Press the button that should show and hide the key bar, "
                        + "such as a volume key."))
                .setPositiveButton(t("No button"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        prefs.edit().putInt("barKeyCode", -1).apply();
                        show();
                    }
                })
                .setNegativeButton(t("Cancel"), null)
                .create();
        dialog.setOnKeyListener(new DialogInterface.OnKeyListener() {
            @Override
            public boolean onKey(DialogInterface d, int code, KeyEvent event) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    return false;    // these still close the dialog
                }
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    prefs.edit().putInt("barKeyCode", code).apply();
                    dialog.dismiss();
                    message(String.format(t("While Audacity is open, %s now shows and hides "
                            + "the key bar and no longer does its usual job."), keyName(code)));
                }
                return true;
            }
        });
        dialog.show();
    }

    static String keyName(int code) {
        if (code < 0) {
            return t("None");
        }
        if (code == KeyEvent.KEYCODE_VOLUME_UP) {
            return t("Volume up");
        }
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return t("Volume down");
        }
        return KeyEvent.keyCodeToString(code).replace("KEYCODE_", "").replace('_', ' ');
    }

    void message(String text) {
        new AlertDialog.Builder(activity)
                .setMessage(text)
                .setPositiveButton(t("OK"), null)
                .show();
    }
}
