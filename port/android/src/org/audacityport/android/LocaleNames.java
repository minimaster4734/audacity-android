package org.audacityport.android;

import java.util.Collection;

/** From the phone's language to the names Audacity's translations use. */
final class LocaleNames {
    private LocaleNames() {
    }

    /** "pt_BR", "fr_FR", or just "eo": what Linux would put in LANG. */
    static String posix(String language, String script, String country) {
        String found = modern(language);
        String place = country.length() == 2 ? country : "";
        if (found.equals("zh") && place.isEmpty()) {
            place = script.equals("Hant") ? "TW" : "CN";
        }
        return place.isEmpty() ? found : found + "_" + place;
    }

    /** The closest of the translations there are, or null if none will do. */
    static String best(String language, String script, String country,
            Collection<String> available) {
        String base = modern(language);
        String full = posix(language, script, country);
        String[] wanted;
        if (base.equals("zh")) {
            boolean traditional = script.equals("Hant") || script.isEmpty()
                    && (country.equals("TW") || country.equals("HK") || country.equals("MO"));
            if (!traditional) {
                wanted = new String[] {"zh_CN"};
            } else if (country.equals("HK") || country.equals("MO")) {
                wanted = new String[] {"zh_HK", "zh_TW"};
            } else {
                wanted = new String[] {"zh_TW"};
            }
        } else if (base.equals("pt")) {
            wanted = country.isEmpty() || country.equals("BR")
                    ? new String[] {"pt_BR", "pt_PT"} : new String[] {"pt_PT", "pt_BR"};
        } else if (base.equals("sr") && !script.equals("Latn")) {
            wanted = new String[] {"sr_RS", "sr"};
        } else {
            wanted = new String[] {full, base};
        }
        for (String name : wanted) {
            if (available.contains(name)) {
                return name;
            }
        }
        return null;
    }

    /** Java still gives some languages their old codes. */
    private static String modern(String language) {
        switch (language) {
        case "iw":
            return "he";
        case "in":
            return "id";
        case "ji":
            return "yi";
        case "no":
            return "nb";
        default:
            return language;
        }
    }
}
