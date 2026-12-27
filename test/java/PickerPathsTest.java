package org.audacityport.android;

public class PickerPathsTest {
    static void check(String want, String got) {
        if (want == null ? got != null : !want.equals(got)) {
            throw new AssertionError("wanted " + want + ", got " + got);
        }
    }

    /** Picks a free name and then takes it. */
    static String unusedIn(java.io.File dir, String name) {
        dir.mkdirs();
        java.io.File file = PickerPaths.unused(dir, name);
        try {
            file.createNewFile();
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        return file.getName();
    }

    public static void main(String[] args) {
        String p = "/storage/emulated/0";
        check(p + "/Music/a b.wav", PickerPaths.fromStorageId("primary:Music/a b.wav", p));
        check(p, PickerPaths.fromStorageId("primary:", p));
        check(p + "/Documents/x", PickerPaths.fromStorageId("home:x", p));
        check("/storage/1A2B-3c4d/r.mp3", PickerPaths.fromStorageId("1A2B-3c4d:r.mp3", p));
        check(null, PickerPaths.fromStorageId("primary:../etc", p));
        check(p + "/a..b", PickerPaths.fromStorageId("primary:a..b", p));
        check(null, PickerPaths.fromStorageId("cloud:1", p));
        check(null, PickerPaths.fromStorageId("17", p));
        check("primary:Download", PickerPaths.toStorageId(p + "/Download", p));
        check("primary:", PickerPaths.toStorageId(p, p));
        check(null, PickerPaths.toStorageId("/data/user/0/x", p));
        check(".._x", PickerPaths.safeName("../x"));
        check("imported", PickerPaths.safeName(".."));
        java.io.File dir = new java.io.File(System.getProperty("java.io.tmpdir"),
                "unused" + System.nanoTime());
        check("song.aup4", unusedIn(dir, "song.aup4"));
        check("song (2).aup4", unusedIn(dir, "song.aup4"));
        check("song (3).aup4", unusedIn(dir, "song.aup4"));
        check("noext", unusedIn(dir, "noext"));
        check("noext (2)", unusedIn(dir, "noext"));
        String card = "/storage/1A2B-3C4D/Music/a.wav";
        check("1A2B-3C4D:Music/a.wav", PickerPaths.cardId(card));
        check(null, PickerPaths.cardId(p + "/a.wav"));
        check("1A2B-3C4D:", PickerPaths.cardId("/storage/1A2B-3C4D"));
        check("Music/a.wav", PickerPaths.below("1A2B-3C4D:", "1A2B-3C4D:Music/a.wav"));
        check("a.wav", PickerPaths.below("1A2B-3C4D:Music", "1A2B-3C4D:Music/a.wav"));
        check(null, PickerPaths.below("1A2B-3C4D:Mus", "1A2B-3C4D:Music/a.wav"));
        check("1A2B-3C4D:Music", PickerPaths.parentId("1A2B-3C4D:Music/a.wav"));
        check("1A2B-3C4D:", PickerPaths.parentId("1A2B-3C4D:a.wav"));
        check("true", "" + PickerPaths.isProject("/x/A.AUP4"));
        System.out.println("ok: picker paths");
    }
}
