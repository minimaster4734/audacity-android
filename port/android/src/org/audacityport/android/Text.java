package org.audacityport.android;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.Map;

/**
 * The wording of the parts Android adds (options, key bar, messages). English is
 * written in the code; each other language is a file in assets/i18n, one line per
 * text: the English, a tab, the translation. Audacity's own translations are
 * separate.
 */
final class Text {
    private static Map<String, String> words = new HashMap<>();

    private Text() {
    }

    /** Takes one language's file; null leaves everything in English. */
    static void load(Reader file) throws IOException {
        Map<String, String> found = new HashMap<>();
        if (file != null) {
            BufferedReader lines = new BufferedReader(file);
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                int tab = line.indexOf('\t');
                if (tab > 0) {
                    found.put(unescape(line.substring(0, tab)), unescape(line.substring(tab + 1)));
                }
            }
        }
        words = found;
    }

    private static String unescape(String text) {
        return text.replace("\\n", "\n");
    }

    static String t(String english) {
        String found = words.get(english);
        return found != null ? found : english;
    }

    static String[] t(String[] english) {
        String[] found = new String[english.length];
        for (int i = 0; i < english.length; i++) {
            found[i] = t(english[i]);
        }
        return found;
    }
}
