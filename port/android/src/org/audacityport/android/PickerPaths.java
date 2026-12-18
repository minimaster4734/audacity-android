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
