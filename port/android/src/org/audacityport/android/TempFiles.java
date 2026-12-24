package org.audacityport.android;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds, measures and deletes what Audacity leaves behind: caches, logs, copies of
 * imported cloud files, and its temporary folder with the unsaved projects. The list of open projects goes
 * too.
 * No Android classes here, so it can be tested on a desktop.
 */
final class TempFiles {
    private TempFiles() { }

    /**
     * The files that may be deleted.
     *
     * @param caches folders whose whole content is temporary
     * @param appData searched for Audacity's "SessionData" and "logs" folders
     * @param imported copies of cloud files; projects saved in there are kept
     */
    static List<File> find(File[] caches, File appData, File imported) {
        List<File> files = new ArrayList<>();
        for (File cache : caches) {
            collect(cache, files);
        }
        findNamed(appData, 0, files);
        List<File> copies = new ArrayList<>();
        collect(imported, copies);
        for (File copy : copies) {
            if (!copy.getName().toLowerCase(Locale.ROOT).contains(".aup")
                    || copy.getName().toLowerCase(Locale.ROOT).contains(".aup4unsaved")) {
                files.add(copy);
            }
        }
        return files;
    }

    /**
     * Adds the unsaved projects in folders chosen in the preferences. Such a
     * folder may hold the user's own files, so nothing else in it is touched.
     */
    static void findUnsaved(Iterable<String> folders, List<File> into) {
        for (String folder : folders) {
            File[] children = new File(folder).listFiles();
            if (children == null) {
                continue;
            }
            for (File child : children) {
                if (child.isFile() && child.getName().contains(".aup4unsaved")
                        && !into.contains(child)) {
                    into.add(child);
                }
            }
        }
    }

    static long size(List<File> files) {
        long total = 0;
        for (File file : files) {
            total += file.length();
        }
        return total;
    }

    /** Returns how many could not be deleted. Folders are left in place. */
    static int delete(List<File> files) {
        int left = 0;
        for (File file : files) {
            if (!file.delete() && file.exists()) {
                left++;
            }
        }
        return left;
    }

    static String readable(long bytes) {
        if (bytes < 1024 * 1024) {
            return (bytes + 1023) / 1024 + " KB";
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private static void findNamed(File folder, int depth, List<File> into) {
        File[] children = folder == null ? null : folder.listFiles();
        if (children == null || depth > 3) {
            return;
        }
        for (File child : children) {
            if (!child.isDirectory()) {
                // the list of projects to reopen: without it Audacity starts empty
                if (child.getName().equals("session.json") && folder.getName().equals("session")) {
                    into.add(child);
                }
                continue;
            }
            if (isLink(child)) {
                continue;
            }
            if (child.getName().equals("SessionData") || child.getName().equals("logs")) {
                collect(child, into);
            } else if (!child.getName().equals("share")) {      // the app's own data
                findNamed(child, depth + 1, into);
            }
        }
    }

    private static void collect(File folder, List<File> into) {
        File[] children = folder == null ? null : folder.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory() && !isLink(child)) {
                collect(child, into);
            } else {
                into.add(child);
            }
        }
    }

    /** A link is removed itself; what it points to is left alone. */
    private static boolean isLink(File file) {
        try {
            File parent = file.getParentFile().getCanonicalFile();
            File here = new File(parent, file.getName());
            return !here.getCanonicalFile().equals(here.getAbsoluteFile());
        } catch (IOException ex) {
            return true;
        }
    }
}
