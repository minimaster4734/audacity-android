package org.audacityport.android;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A row of keys at the bottom of the screen, for using Audacity without a
 * keyboard. Ctrl, Shift and Alt stay down until tapped again, so that they can
 * be combined with a click.
 */
final class KeyBar {
    interface Keys {
        void key(int action, int code, int meta);
        void zoom(int steps);
    }

    private static final int CTRL = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
    private static final int SHIFT = KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
    private static final int ALT = KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
    private static final int[] MODIFIERS = {CTRL, SHIFT, ALT};
    private static final int[] MODIFIER_KEYS = {
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_ALT_LEFT,
    };
    private static final String[] MODIFIER_NAMES = {"Ctrl", "Shift", "Alt"};

    private final Activity activity;
    private final Keys keys;
    private final HorizontalScrollView bar;
    private final TextView[] modifierButtons = new TextView[MODIFIERS.length];
    private final int height;
    private int held;    // meta state of the modifiers that are down

    KeyBar(Activity activity, Keys keys, Runnable hide) {
        this.activity = activity;
        this.keys = keys;
        float d = activity.getResources().getDisplayMetrics().density;
        height = (int) (44 * d);

        LinearLayout row = new LinearLayout(activity);
        for (int i = 0; i < MODIFIERS.length; i++) {
            final int which = i;
            modifierButtons[i] = button(row, MODIFIER_NAMES[i], new Runnable() {
                @Override
                public void run() {
                    toggle(which);
                }
            });
        }
        key(row, "▶ Play", KeyEvent.KEYCODE_SPACE, 0);
        button(row, "■ Stop", new Runnable() {
            @Override
            public void run() {
                Bridge.command("command://playback/stop");
            }
        });
        key(row, "● Record", KeyEvent.KEYCODE_R, 0);
        key(row, "Undo", KeyEvent.KEYCODE_Z, CTRL);
        key(row, "Redo", KeyEvent.KEYCODE_Z, CTRL | SHIFT);
        key(row, "Delete", KeyEvent.KEYCODE_FORWARD_DEL, 0);
        key(row, "Cut", KeyEvent.KEYCODE_X, CTRL);
        key(row, "Copy", KeyEvent.KEYCODE_C, CTRL);
        key(row, "Paste", KeyEvent.KEYCODE_V, CTRL);
        key(row, "All", KeyEvent.KEYCODE_A, CTRL);
        button(row, "Zoom −", new Runnable() {
            @Override
            public void run() {
                keys.zoom(-1);
            }
        });
        button(row, "Zoom +", new Runnable() {
            @Override
            public void run() {
                keys.zoom(1);
            }
        });
        key(row, "Home", KeyEvent.KEYCODE_MOVE_HOME, 0);
        key(row, "End", KeyEvent.KEYCODE_MOVE_END, 0);
        key(row, "Esc", KeyEvent.KEYCODE_ESCAPE, 0);
        button(row, "⌨", new Runnable() {
            @Override
            public void run() {
                toggleKeyboard();
            }
        });
        button(row, "✕", hide);

        bar = new HorizontalScrollView(activity);
        bar.setBackgroundColor(0xff2b2b33);
        bar.setFillViewport(true);
        bar.addView(row);
        bar.setVisibility(View.GONE);
        ((ViewGroup) activity.getWindow().getDecorView()).addView(bar,
                new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, height,
                        Gravity.BOTTOM));
    }

    void show(boolean shown) {
        if (!shown) {
            release();
        }
        bar.setVisibility(shown ? View.VISIBLE : View.GONE);
        // Audacity moves up instead of being covered
        activity.findViewById(android.R.id.content).setPadding(0, 0, 0, shown ? height : 0);
    }

    boolean contains(MotionEvent e) {
        Rect area = new Rect();
        return bar.getVisibility() == View.VISIBLE && bar.getGlobalVisibleRect(area)
                && area.contains((int) e.getX(), (int) e.getY());
    }

    /** Lets go of Ctrl, Shift and Alt. */
    void release() {
        for (int i = 0; i < MODIFIERS.length; i++) {
            if ((held & MODIFIERS[i]) != 0) {
                toggle(i);
            }
        }
    }

    private void toggle(int which) {
        boolean down = (held & MODIFIERS[which]) == 0;
        held ^= MODIFIERS[which];
        keys.key(down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, MODIFIER_KEYS[which], held);
        modifierButtons[which].setBackground(shape(down ? 0xff5566dd : 0xff4b4b55));
    }

    /** One key press, holding the modifiers of the shortcut around it. */
    private void press(int code, int modifiers) {
        int meta = held;
        for (int i = 0; i < MODIFIERS.length; i++) {
            if ((modifiers & MODIFIERS[i]) != 0 && (held & MODIFIERS[i]) == 0) {
                meta |= MODIFIERS[i];
                keys.key(KeyEvent.ACTION_DOWN, MODIFIER_KEYS[i], meta);
            }
        }
        keys.key(KeyEvent.ACTION_DOWN, code, meta);
        keys.key(KeyEvent.ACTION_UP, code, meta);
        for (int i = MODIFIERS.length - 1; i >= 0; i--) {
            if ((modifiers & MODIFIERS[i]) != 0 && (held & MODIFIERS[i]) == 0) {
                meta &= ~MODIFIERS[i];
                keys.key(KeyEvent.ACTION_UP, MODIFIER_KEYS[i], meta);
            }
        }
    }

    private void key(LinearLayout row, String name, final int code, final int modifiers) {
        button(row, name, new Runnable() {
            @Override
            public void run() {
                press(code, modifiers);
            }
        });
    }

    /** Shows or hides the phone's keyboard, for when Qt does not open it by itself. */
    void toggleKeyboard() {
        InputMethodManager input = (InputMethodManager) activity.getSystemService(
                Context.INPUT_METHOD_SERVICE);
        View decor = activity.getWindow().getDecorView();
        View target = activity.getCurrentFocus() != null ? activity.getCurrentFocus() : decor;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsets insets = decor.getRootWindowInsets();
            if (insets != null && insets.isVisible(WindowInsets.Type.ime())) {
                input.hideSoftInputFromWindow(target.getWindowToken(), 0);
            } else {
                target.requestFocus();
                input.showSoftInput(target, InputMethodManager.SHOW_FORCED);
            }
            return;
        }
        final InputMethodManager keyboard = input;
        final View view = target;
        view.requestFocus();
        keyboard.showSoftInput(view, InputMethodManager.SHOW_FORCED,
                new ResultReceiver(new Handler(Looper.getMainLooper())) {
                    @Override
                    protected void onReceiveResult(int result, Bundle data) {
                        if (result == InputMethodManager.RESULT_UNCHANGED_SHOWN) {
                            keyboard.hideSoftInputFromWindow(view.getWindowToken(), 0);
                        }
                    }
                });
    }

    boolean holdsCtrl() {
        return (held & CTRL) != 0;
    }

    private TextView button(LinearLayout row, String name, final Runnable action) {
        float d = activity.getResources().getDisplayMetrics().density;
        TextView view = new TextView(activity);
        view.setText(Text.t(name));
        view.setTextColor(Color.WHITE);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        view.setGravity(Gravity.CENTER);
        view.setMinWidth((int) (48 * d));
        view.setPadding((int) (10 * d), 0, (int) (10 * d), 0);
        view.setBackground(shape(0xff4b4b55));
        view.setFocusable(false);    // the keys must go to Audacity
        view.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        LinearLayout.LayoutParams where = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
        where.setMargins((int) (3 * d), (int) (4 * d), (int) (3 * d), (int) (4 * d));
        row.addView(view, where);
        return view;
    }

    private GradientDrawable shape(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(6 * activity.getResources().getDisplayMetrics().density);
        return shape;
    }
}
