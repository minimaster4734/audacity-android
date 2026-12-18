package org.audacityport.android;

import android.content.Context;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/** The translations that came with Audacity (files/share/locale). */
final class Languages {
    final String code;
    final String name;

    private Languages(String code, String name) {
        this.code = code;
        this.name = name;
    }

    /**
     * Loads the wording of the Android parts in the language chosen in the
     * Android options, or in the phone's when that is "".
     */
    static void loadText(Context context, String chosen) {
        Locale phone = Locale.getDefault();
        String[] parts = chosen.split("_", 2);
        String language = chosen.isEmpty() ? phone.getLanguage() : parts[0].split("@")[0];
        String script = chosen.isEmpty() ? phone.getScript() : "";
        String country = chosen.isEmpty() ? phone.getCountry()
                : parts.length > 1 ? parts[1] : "";
        try {
            List<String> there = new ArrayList<>();
            for (String file : context.getAssets().list("i18n")) {
                there.add(file.replace(".txt", ""));
            }
            String name = LocaleNames.best(language, script, country, there);
            if (name == null) {
                Text.load(null);
                return;
            }
            try (Reader file = new InputStreamReader(
                    context.getAssets().open("i18n/" + name + ".txt"), StandardCharsets.UTF_8)) {
                Text.load(file);
            }
        } catch (IOException ex) {
            Log.w("AudacityPort", "no translation of the Android parts", ex);
        }
    }

    static List<Languages> installed(File filesDir) {
        File folder = new File(filesDir, "share/locale");
        List<Languages> found = new ArrayList<>();
        found.add(new Languages("en", "English"));
        try {
            JSONObject all = new JSONObject(new String(Files.readAllBytes(
                    new File(folder, "languages.json").toPath()), StandardCharsets.UTF_8));
            for (Iterator<String> it = all.keys(); it.hasNext();) {
                String code = it.next();
                if (!code.startsWith("en") && new File(folder, "audacity_" + code + ".qm").exists()) {
                    found.add(new Languages(code,
                            all.getJSONObject(code).optString("name", code)));
                }
            }
        } catch (IOException | JSONException ex) {
            Log.w("AudacityPort", "no list of languages", ex);
        }
        Collections.sort(found, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return found;
    }
}
