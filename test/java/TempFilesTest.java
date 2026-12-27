package org.audacityport.android;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

public class TempFilesTest {
    static File make(File root, String path, int size) throws IOException {
        File file = new File(root, path);
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(new byte[size]);
        }
        return file;
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    public static void main(String[] args) throws IOException {
        File root = Files.createTempDirectory("tempfiles").toFile().getCanonicalFile();
        File cached = make(root, "cache/qml/a.qmlc", 10);
        File unsaved = make(root, "files/SessionData/New Project.aup4unsaved", 100);
        File log = make(root, "files/x/y/logs/a.log", 1);
        File settings = make(root, "files/x/y/settings.ini", 5);
        File session = make(root, "files/x/y/session/session.json", 3);
        File data = make(root, "files/share/logs/keep", 5);
        File copy = make(root, "Imported/song.m4a", 1000);
        File project = make(root, "Imported/mine.aup4", 7);
        File outside = make(root, "outside/music.wav", 9);
        Files.createSymbolicLink(new File(root, "cache/link").toPath(),
                outside.getParentFile().toPath());

        File[] caches = {new File(root, "cache"), null};
        List<File> found = TempFiles.find(caches, new File(root, "files"),
                new File(root, "Imported"));
        check(found.size() == 6, "found " + found);
        check(TempFiles.delete(found) == 0, "all deleted");
        check(!cached.exists() && !unsaved.exists() && !log.exists() && !copy.exists() && !session.exists(), "gone");
        check(settings.exists() && data.exists() && project.exists() && outside.exists(), "kept");
        check(TempFiles.readable(0).equals("0 KB"), "zero");
        check(TempFiles.readable(1536 * 1024).equals("1.5 MB"), "megabytes");
        File moved = make(root, "card/New Project.aup4unsaved", 1);
        File wal = make(root, "card/New Project.aup4unsaved-wal", 1);
        File own = make(root, "card/holiday.wav", 1);
        List<File> chosen = new java.util.ArrayList<>();
        TempFiles.findUnsaved(java.util.Arrays.asList(new File(root, "card").getPath(),
                new File(root, "card").getPath(), new File(root, "gone").getPath()), chosen);
        check(chosen.size() == 2 && chosen.contains(moved) && chosen.contains(wal)
                && !chosen.contains(own), "chosen folder " + chosen);
        System.out.println("ok: temporary files");
    }
}
