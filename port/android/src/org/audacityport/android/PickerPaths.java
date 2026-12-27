package org.audacityport.android;

/**
 * Converts between file paths and the ids Android's storage provider uses
 * ("primary:Music/a.wav", "1A2B-3C4D:a.wav"). No Android classes here, so it can
 * be tested on a desktop.
 */
final class PickerPaths {
    private PickerPaths() { }

    /** Returns null when the id is not one of a storage volume. */
    static String fromStorageId(String id, String primaryRoot) {
        int colon = id == null ? -1 : id.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String volume = id.substring(0, colon);
        String rest = id.substring(colon + 1);
        if (rest.contains("..")) {
            for (String part : rest.split("/")) {
                if (part.equals("..")) {
                    return null;
                }
            }
        }
        String root;
        if (volume.equals("primary")) {
            root = primaryRoot;
        } else if (volume.equals("home")) {
            root = primaryRoot + "/Documents";
        } else if (volume.matches("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}")) {
            root = "/storage/" + volume;    // an SD card or USB drive
        } else {
            return null;
        }
        return rest.isEmpty() ? root : root + "/" + rest;
    }

    /** The id of a folder, for opening the picker there. Null if it has none. */
    static String toStorageId(String path, String primaryRoot) {
        if (path.equals(primaryRoot)) {
            return "primary:";
        }
        if (path.startsWith(primaryRoot + "/")) {
            return "primary:" + path.substring(primaryRoot.length() + 1);
        }
        return null;
    }

    /** Whether path is on an SD card or USB drive. */
    static boolean onCard(String path) {
        return path.matches("/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}(/.*)?");
    }

    /** "1A2B-3C4D:Music/a.wav" for a path on a card, "1A2B-3C4D:" for the card itself. */
    static String cardId(String path) {
        if (!onCard(path)) {
            return null;
        }
        String below = path.substring("/storage/".length());
        return below.indexOf('/') < 0 ? below + ":" : below.replaceFirst("/", ":");
    }

    /** What follows the folder's id in a document id below it, or null. */
    static String below(String folder, String id) {
        String start = folder.endsWith(":") ? folder : folder + "/";
        return id.startsWith(start) && id.length() > start.length()
                ? id.substring(start.length()) : null;
    }

    static String parentId(String id) {
        int slash = id.lastIndexOf('/');
        return id.substring(0, slash < 0 ? id.indexOf(':') + 1 : slash);
    }

    static boolean isProject(String path) {
        String name = path.toLowerCase(java.util.Locale.ROOT);
        return name.endsWith(".aup4") || name.endsWith(".aup3");
    }

    /** folder/name, or "name (2)" and so on when that exists already. */
    static java.io.File unused(java.io.File folder, String name) {
        java.io.File file = new java.io.File(folder, name);
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String end = dot > 0 ? name.substring(dot) : "";
        for (int n = 2; file.exists(); n++) {
            file = new java.io.File(folder, stem + " (" + n + ")" + end);
        }
        return file;
    }

    /** A name that is safe to create a file with. */
    static String safeName(String name) {
        String clean = name == null ? "" : name.replaceAll("[/\\\\\\x00-\\x1f]", "_").trim();
        return clean.isEmpty() || clean.equals(".") || clean.equals("..") ? "imported" : clean;
    }
}
