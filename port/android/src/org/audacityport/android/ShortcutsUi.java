package org.audacityport.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static org.audacityport.android.Text.t;

/** The screens for setting up shortcuts: which keys, how they are pressed, what they do. */
final class ShortcutsUi {
    /** One thing a shortcut can do. */
    private static final class Entry {
        final String code;
        final String title;
        final String detail;

        Entry(String code, String title, String detail) {
            this.code = code;
            this.title = title;
            this.detail = detail;
        }

        String searchText() {
            return (title + " " + detail + " " + code).toLowerCase(Locale.ROOT);
        }
    }

    private final Activity activity;
    private final AndroidOptions options;

    ShortcutsUi(Activity activity, AndroidOptions options) {
        this.activity = activity;
        this.options = options;
    }

    /* ----------------------------------------------------------- main list */

    void open() {
        final List<Shortcuts.Binding> list = options.shortcuts();
        final List<String> rows = new ArrayList<>();
        rows.add(t("Use shortcuts") + ": " + (options.shortcutsOn() ? t("On") : t("Off")));
        rows.add(t("Add a shortcut…"));
        for (Shortcuts.Binding binding : list) {
            rows.add(describe(binding) + "\n→ " + nameOf(binding));
        }
        new AlertDialog.Builder(activity)
                .setTitle(t("Shortcuts"))
                .setItems(rows.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int row) {
                        if (row == 0) {
                            options.setShortcutsOn(!options.shortcutsOn());
                            open();
                        } else if (row == 1) {
                            addFirstKey();
                        } else {
                            edit(list.get(row - 2));
                        }
                    }
                })
                .setNegativeButton(t("Back"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        options.show();
                    }
                })
                .show();
    }

    private void edit(final Shortcuts.Binding binding) {
        new AlertDialog.Builder(activity)
                .setTitle(describe(binding))
                .setItems(new String[] {t("Change the action"), t("Delete this shortcut")},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    chooseAction(binding.keys, binding.longPress);
                                } else {
                                    List<Shortcuts.Binding> rest = new ArrayList<>();
                                    for (Shortcuts.Binding other : options.shortcuts()) {
                                        if (!other.sameTrigger(binding)) {
                                            rest.add(other);
                                        }
                                    }
                                    options.saveShortcuts(rest);
                                    open();
                                }
                            }
                        })
                .setNegativeButton(t("Back"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        open();
                    }
                })
                .show();
    }

    /* --------------------------------------------------------- adding one */

    private interface KeyChosen {
        void chosen(int code);
    }

    private void addFirstKey() {
        captureKey(t("Press the first key of the shortcut: a volume key, for example."), -1, new KeyChosen() {
            @Override
            public void chosen(int first) {
                askSecondKey(first);
            }
        });
    }

    private void askSecondKey(final int first) {
        new AlertDialog.Builder(activity)
                .setTitle(t("Use two keys together?"))
                .setMessage(t("Pressing two keys together can also be a shortcut, "
                        + "for example both volume keys."))
                .setPositiveButton(t("Add a second key"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        captureKey(t("Press the second key."), first, new KeyChosen() {
                            @Override
                            public void chosen(int second) {
                                askPress(new int[] {first, second});
                            }
                        });
                    }
                })
                .setNegativeButton(t("One key only"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        askPress(new int[] {first});
                    }
                })
                .setNeutralButton(t("Cancel"), null)
                .show();
    }

    private void askPress(final int[] keys) {
        new AlertDialog.Builder(activity)
                .setTitle(describeKeys(keys))
                .setItems(new String[] {t("Short press"), t("Long press")}, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        chooseAction(keys, which == 1);
                    }
                })
                .setNegativeButton(t("Cancel"), null)
                .show();
    }

    /** Waits for a key; keys that cannot be used are refused with the reason. */
    private void captureKey(String message, final int not, final KeyChosen done) {
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(t("Shortcuts"))
                .setMessage(message)
                .setNegativeButton(t("Cancel"), null)
                .create();
        dialog.setOnKeyListener(new DialogInterface.OnKeyListener() {
            @Override
            public boolean onKey(DialogInterface d, int code, KeyEvent event) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    return false;    // these still close the dialog
                }
                if (event.getAction() != KeyEvent.ACTION_UP) {
                    return true;     // keep the volume as it is
                }
                if (code == options.keyBarButton()) {
                    dialog.setMessage(t("This key shows and hides the key bar. Choose another key."));
                } else if (!Shortcuts.allowed(code, event.isPrintingKey())) {
                    dialog.setMessage(t("That key cannot be used for a shortcut."));
                } else if (code == not) {
                    dialog.setMessage(t("Press a different key."));
                } else {
                    dialog.dismiss();
                    done.chosen(code);
                }
                return true;
            }
        });
        dialog.show();
    }

    /* --------------------------------------------------- choosing the action */

    private List<Entry> entries() {
        List<Entry> list = new ArrayList<>();
        for (String line : Bridge.actions().split("\n")) {
            String[] part = line.split("\t", 3);
            if (part.length >= 2 && !part[0].isEmpty() && !part[1].isEmpty()) {
                String code = part[0];
                String detail = part.length > 2 && !part[2].isEmpty() ? part[2] + " · " : "";
                list.add(new Entry(code, part[1], detail + code.replace("action://", "")));
            }
        }
        Collections.sort(list, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return a.title.compareToIgnoreCase(b.title);
            }
        });
        // Android's own come first
        list.addAll(0, ownEntries());
        return list;
    }

    static List<Entry> ownEntries() {
        List<Entry> own = new ArrayList<>();
        String android = t("Android");
        own.add(new Entry("android://keybar", t("Show or hide the key bar"), android));
        own.add(new Entry("android://keyboard", t("Show or hide the on-screen keyboard"), android));
        own.add(new Entry("android://options", t("Open the Android options"), android));
        own.add(new Entry("android://touch", t("Switch between direct touch and the virtual mouse"), android));
        return own;
    }

    private void chooseAction(final int[] keys, final boolean longPress) {
        final List<Entry> all = entries();
        if (all.size() <= ownEntries().size()) {
            new AlertDialog.Builder(activity)
                    .setMessage(t("Audacity's list of actions is not ready yet. Try again in a moment."))
                    .setPositiveButton(t("OK"), null)
                    .show();
            return;
        }

        float d = activity.getResources().getDisplayMetrics().density;
        final EditText search = new EditText(activity);
        search.setHint(t("Search"));
        search.setSingleLine(true);
        final ListView listView = new ListView(activity);
        final List<Entry> shown = new ArrayList<>(all);
        final BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return shown.size();
            }

            @Override
            public Object getItem(int i) {
                return shown.get(i);
            }

            @Override
            public long getItemId(int i) {
                return i;
            }

            @Override
            public View getView(int i, View old, ViewGroup parent) {
                Entry entry = shown.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.VERTICAL);
                int pad = (int) (12 * activity.getResources().getDisplayMetrics().density);
                row.setPadding(pad, pad / 2, pad, pad / 2);
                TextView title = new TextView(activity);
                title.setText(entry.title);
                title.setTextSize(16);
                row.addView(title);
                TextView detail = new TextView(activity);
                detail.setText(entry.detail);
                detail.setTextSize(11);
                detail.setAlpha(0.65f);
                row.addView(detail);
                return row;
            }
        };
        listView.setAdapter(adapter);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (16 * d), (int) (8 * d), (int) (16 * d), 0);
        box.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (360 * d)));

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(describe(new Shortcuts.Binding(keys, longPress, "", "")))
                .setView(box)
                .setNegativeButton(t("Cancel"), null)
                .create();

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                String[] words = text.toString().toLowerCase(Locale.ROOT).trim().split("\\s+");
                shown.clear();
                for (Entry entry : all) {
                    String haystack = entry.searchText();
                    boolean match = true;
                    for (String word : words) {
                        if (!haystack.contains(word)) {
                            match = false;
                            break;
                        }
                    }
                    if (match) {
                        shown.add(entry);
                    }
                }
                adapter.notifyDataSetChanged();
            }
        });
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Entry entry = shown.get(position);
                dialog.dismiss();
                Shortcuts.Binding binding = new Shortcuts.Binding(keys, longPress, entry.code, entry.title);
                options.saveShortcuts(Shortcuts.with(options.shortcuts(), binding));
                options.message(String.format(t("%s now does: %s"), describe(binding), entry.title));
            }
        });
        dialog.show();

        // Audacity may still be adding actions (the effects come a few seconds after it starts):
        // take them in while the list is open
        final Handler handler = new Handler(Looper.getMainLooper());
        final int[] known = {Bridge.actions().length()};
        final Runnable refresh = new Runnable() {
            @Override
            public void run() {
                if (!dialog.isShowing()) {
                    return;
                }
                int now = Bridge.actions().length();
                if (now != known[0]) {
                    known[0] = now;
                    all.clear();
                    all.addAll(entries());
                    search.setText(search.getText());   // shows the list again, as filtered
                }
                handler.postDelayed(this, 1000);
            }
        };
        handler.postDelayed(refresh, 1000);
    }

    /* ---------------------------------------------------------------- names */

    private static String describeKeys(int[] keys) {
        StringBuilder text = new StringBuilder();
        for (int key : keys) {
            text.append(text.length() == 0 ? "" : " + ").append(AndroidOptions.keyName(key));
        }
        return text.toString();
    }

    private static String describe(Shortcuts.Binding binding) {
        return describeKeys(binding.keys) + " · " + (binding.longPress ? t("Long press") : t("Short press"));
    }

    /** What the shortcut does, in today's language when Audacity has told us its names. */
    private static String nameOf(Shortcuts.Binding binding) {
        for (Entry entry : ownEntries()) {
            if (entry.code.equals(binding.action)) {
                return entry.title;
            }
        }
        for (String line : Bridge.actions().split("\n")) {
            String[] part = line.split("\t", 3);
            if (part.length >= 2 && part[0].equals(binding.action)) {
                return part[1];
            }
        }
        return binding.title.isEmpty() ? binding.action : binding.title;
    }
}
