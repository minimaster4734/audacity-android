package org.audacityport.android;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Every language file has the same texts and keeps the places where values are
 * filled in, and the phone's language finds the right one. Run from the kit's
 * top folder.
 */
public final class TextTest {
    static final Path FILES = Paths.get("port/android/assets/i18n");
    static final Path CODE = Paths.get("port/android/src/org/audacityport/android");

    public static void main(String[] args) throws IOException {
        Map<String, String> reference = read(FILES.resolve("pt_BR.txt"));
        List<String> names = new ArrayList<>();
        try (Stream<Path> all = Files.list(FILES)) {
            for (Path file : (Iterable<Path>) all.sorted()::iterator) {
                names.add(file.getFileName().toString().replace(".txt", ""));
                Map<String, String> words = read(file);
                for (String english : reference.keySet()) {
                    String found = words.get(english);
                    // "OK" may stay as it is
                    if (found == null && english.equals("OK")) {
                        continue;
                    }
                    if (found == null || found.isEmpty() || !holes(found).equals(holes(english))) {
                        throw new AssertionError(file + ": " + english);
                    }
                }
                for (String english : words.keySet()) {
                    if (english.equals("OK")) {
                        continue;
                    }
                    check("known text in " + file, "true",
                            String.valueOf(reference.containsKey(english)));
                }
            }
        }
        // what the code asks for by name has a translation
        Pattern call = Pattern.compile("\\bt\\(\\s*\"((?:[^\"\\\\]|\\\\.)*)\"((?:\\s*\\+\\s*\"(?:[^\"\\\\]|\\\\.)*\")*)\\s*\\)");
        Pattern piece = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
        try (Stream<Path> all = Files.list(CODE)) {
            for (Path file : (Iterable<Path>) all::iterator) {
                Matcher m = call.matcher(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
                while (m.find()) {
                    StringBuilder text = new StringBuilder(m.group(1));
                    Matcher more = piece.matcher(m.group(2));
                    while (more.find()) {
                        text.append(more.group(1));
                    }
                    String english = text.toString().replace("\\n", "\n").replace("\\\"", "\"");
                    if (english.equals("OK")) {
                        continue;
                    }
                    check(file + " asks for " + english, "true",
                            String.valueOf(reference.containsKey(english)));
                }
            }
        }

        load("pt_BR");
        check("pt", "Cancelar", Text.t("Cancel"));
        load("es");
        check("es", "Deshacer", Text.t("Undo"));
        check("lines", "true", String.valueOf(Text.t(reference.keySet().stream()
                .filter(k -> k.startsWith("Virtual mouse:")).findFirst().get()).contains("\n")));
        Text.load(null);
        check("English", "Undo", Text.t("Undo"));
        check("not listed", "not listed", Text.t("not listed"));

        check("pt_BR", "pt_BR", LocaleNames.best("pt", "", "BR", names));
        check("pt_PT", "pt_PT", LocaleNames.best("pt", "", "PT", names));
        check("Hebrew", "he", LocaleNames.best("iw", "", "IL", names));
        check("Indonesian", "id", LocaleNames.best("in", "", "ID", names));
        check("Norwegian", "nb", LocaleNames.best("no", "", "NO", names));
        check("Austria", "de", LocaleNames.best("de", "", "AT", names));
        check("Hong Kong", "zh_TW", LocaleNames.best("zh", "Hant", "HK", names));
        check("Taiwan", "zh_TW", LocaleNames.best("zh", "", "TW", names));
        check("China", "zh_CN", LocaleNames.best("zh", "Hans", "CN", names));
        check("Serbian", "sr_RS", LocaleNames.best("sr", "", "RS", names));
        check("English", "null", String.valueOf(LocaleNames.best("en", "", "US", names)));
        check("valencian", "ca", LocaleNames.best("ca", "", "ES", Arrays.asList("ca")));
        check("LANG", "pt_BR", LocaleNames.posix("pt", "", "BR"));
        check("LANG region number", "es", LocaleNames.posix("es", "", "419"));
        check("LANG Chinese", "zh_TW", LocaleNames.posix("zh", "Hant", ""));
        System.out.println("ok: " + names.size() + " translations of the Android parts");
    }

    static void load(String name) throws IOException {
        try (Reader file = Files.newBufferedReader(FILES.resolve(name + ".txt"))) {
            Text.load(file);
        }
    }

    static Map<String, String> read(Path file) throws IOException {
        Map<String, String> words = new HashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] pair = line.split("\t", -1);
            check("two parts in " + file + ": " + line, "2", String.valueOf(pair.length));
            words.put(pair[0].replace("\\n", "\n"), pair[1].replace("\\n", "\n"));
        }
        return words;
    }

    static String holes(String s) {
        StringBuilder found = new StringBuilder();
        for (int i = s.indexOf('%'); i >= 0 && i + 1 < s.length(); i = s.indexOf('%', i + 1)) {
            found.append(s, i, i + 2);
        }
        return found.toString();
    }

    static void check(String what, String want, String got) {
        if (!want.equals(got)) {
            throw new AssertionError(what + ": " + want + " != " + got);
        }
    }
}
