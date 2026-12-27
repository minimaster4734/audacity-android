package org.audacityport.android;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * SD cards on Android 7 to 10. An app may read them by path but may only change
 * them through the storage access framework. The user allows that once per card;
 * the native code (cardaccess.cpp) then sends here what Android refused it, and
 * the files are written straight to the card.
 */
public final class CardFiles {
    private static final String TAG = "AudacityPort";
    private static final String DOCUMENTS = "com.android.externalstorage.documents";
    private static final int REQUEST = 0x4157;     // not FilePicker's or Sharing's

    private static final List<Runnable> waiting = new ArrayList<>();
    private static String requested;    // the path access is being asked for
    private static volatile boolean asking;

    private CardFiles() { }

    /** A document in a folder the user allowed: the folder and the document's id. */
    private static final class Place {
        final Uri tree;
        final String id;

        Place(Uri tree, String id) {
            this.tree = tree;
            this.id = id;
        }

        Uri uri() {
            return DocumentsContract.buildDocumentUriUsingTree(tree, id);
        }

        Place parent() {
            return new Place(tree, PickerPaths.parentId(id));
        }

        String name() {
            return id.substring(Math.max(id.lastIndexOf('/'), id.indexOf(':')) + 1);
        }
    }

    private static ContentResolver content() {
        return FilePicker.activity().getContentResolver();
    }

    private static Place place(String path) {
        String id = PickerPaths.cardId(new File(path).getPath());
        if (id == null || FilePicker.activity() == null) {
            return null;
        }
        for (UriPermission permission : content().getPersistedUriPermissions()) {
            Uri tree = permission.getUri();
            if (!permission.isWritePermission() || !DOCUMENTS.equals(tree.getAuthority())
                    || !tree.getPathSegments().contains("tree")) {
                continue;
            }
            String top = DocumentsContract.getTreeDocumentId(tree);
            if (id.equals(top) || PickerPaths.below(top, id) != null) {
                return new Place(tree, id);
            }
        }
        return null;
    }

    /** Whether path is on a card where Audacity has yet to be let in. */
    static boolean needsAccess(String path) {
        if (Build.VERSION.SDK_INT >= 30 || !PickerPaths.onCard(path) || place(path) != null) {
            return false;
        }
        File folder = new File(path);
        while (folder != null && !folder.isDirectory()) {
            folder = folder.getParentFile();
        }
        return folder != null && !FilePicker.canWrite(folder);
    }

    static boolean allowed(String path) {
        return place(path) != null;
    }

    /** At start: asks for each card that is in, once. Saving to it asks again if refused. */
    static void askAtStart(Activity activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            return;
        }
        StorageManager storage = (StorageManager) activity.getSystemService(Activity.STORAGE_SERVICE);
        SharedPreferences prefs = activity.getSharedPreferences("sdcard", Activity.MODE_PRIVATE);
        for (StorageVolume volume : storage.getStorageVolumes()) {
            String card = "/storage/" + volume.getUuid();
            if (volume.isRemovable() && Environment.MEDIA_MOUNTED.equals(volume.getState())
                    && PickerPaths.onCard(card) && !allowed(card)
                    && !prefs.getBoolean("refused:" + card, false)) {
                final Activity context = activity;
                final SharedPreferences asked = prefs;
                final String which = card;
                request(context, which, new Runnable() {
                    @Override
                    public void run() {
                        if (!allowed(which)) {
                            asked.edit().putBoolean("refused:" + which, true).apply();
                        }
                    }
                });
                return;   // one question at a time: another card is asked next start
            }
        }
    }

    /** Asks for the card path is on, then runs then. Call on the UI thread. */
    static void request(Activity activity, String path, Runnable then) {
        synchronized (waiting) {
            waiting.add(then);
            if (requested != null) {
                return;
            }
            requested = path;
        }
        try {
            activity.startActivityForResult(accessIntent(activity, path), REQUEST);
        } catch (RuntimeException ex) {
            Log.e(TAG, "cannot ask for the card", ex);
            done(activity);
        }
    }

    @SuppressWarnings("deprecation")
    private static Intent accessIntent(Activity activity, String path) {
        if (Build.VERSION.SDK_INT < 29) {
            // a plain "allow access to the SD card?" question
            StorageManager storage = (StorageManager) activity.getSystemService(Activity.STORAGE_SERVICE);
            StorageVolume volume = storage.getStorageVolume(new File(path));
            Intent intent = volume == null ? null : volume.createAccessIntent(null);
            if (intent != null) {
                return intent;
            }
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        String id = PickerPaths.cardId(path);
        if (id != null) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                    DOCUMENTS, id.substring(0, id.indexOf(':') + 1)));
        }
        return intent;
    }

    static boolean onResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST) {
            return false;
        }
        if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            activity.getContentResolver().takePersistableUriPermission(data.getData(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }
        done(activity);
        return true;
    }

    private static void done(Activity activity) {
        final List<Runnable> then;
        final String path;
        synchronized (waiting) {
            then = new ArrayList<>(waiting);
            waiting.clear();
            path = requested;
            requested = null;
        }
        if (path != null && !allowed(path)) {
            Toast.makeText(activity, Text.t("Without access to the SD card, Audacity cannot save to it."),
                    Toast.LENGTH_LONG).show();
        }
        for (Runnable run : then) {
            run.run();
        }
    }

    private static String text(byte[] path) {
        return new String(path, StandardCharsets.UTF_8);
    }

    private static boolean exists(Place place) {
        try (Cursor c = content().query(place.uri(),
                new String[] {DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            return c != null && c.moveToFirst();
        } catch (RuntimeException ex) {
            return false;    // there is no such document
        }
    }

    private static Uri create(Place place, String type) throws IOException {
        Uri made = DocumentsContract.createDocument(content(), place.parent().uri(), type, place.name());
        if (made == null) {
            throw new IOException("cannot create " + place.id);
        }
        if (!DocumentsContract.getDocumentId(made).equalsIgnoreCase(place.id)) {
            // Android gave it another name: do not leave that lying on the card
            DocumentsContract.deleteDocument(content(), made);
            throw new IOException("cannot create " + place.id);
        }
        return made;
    }

    /**
     * For the native code, before a project is opened: without access it would
     * open read-only. True when the user is being asked; see asking().
     */
    public static boolean ask(final String path) {
        final Activity activity = FilePicker.activity();
        if (activity == null || !needsAccess(path)) {
            return false;
        }
        asking = true;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                request(activity, path, new Runnable() {
                    @Override
                    public void run() {
                        asking = false;
                    }
                });
            }
        });
        return true;
    }

    public static boolean asking() {
        return asking;
    }

    /** 1 when path is on an allowed card. For the native code, as are the rest. */
    public static int granted(byte[] path) {
        return place(text(path)) != null ? 1 : 0;
    }

    /** A read and write descriptor of the file, made if it is not there; or -1. */
    public static int openFile(byte[] path, boolean truncate) {
        try {
            Place place = place(text(path));
            if (place == null) {
                return -1;
            }
            if (!exists(place)) {
                String name = place.name();
                String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT));
                create(place, type != null ? type : "application/octet-stream");
            }
            ParcelFileDescriptor file = content().openFileDescriptor(place.uri(), truncate ? "rwt" : "rw");
            return file == null ? -1 : file.detachFd();
        } catch (IOException | RuntimeException ex) {
            Log.e(TAG, "cannot write " + text(path), ex);
            return -1;
        }
    }

    public static int removeFile(byte[] path) {
        try {
            Place place = place(text(path));
            return place != null && DocumentsContract.deleteDocument(content(), place.uri()) ? 0 : -1;
        } catch (IOException | RuntimeException ex) {
            Log.e(TAG, "cannot delete " + text(path), ex);
            return -1;
        }
    }

    public static int makeFolder(byte[] path) {
        try {
            Place place = place(text(path));
            if (place == null) {
                return -1;
            }
            create(place, DocumentsContract.Document.MIME_TYPE_DIR);
            return 0;
        } catch (IOException | RuntimeException ex) {
            Log.e(TAG, "cannot create " + text(path), ex);
            return -1;
        }
    }

    public static int renameFile(byte[] from, byte[] to) {
        try {
            Place source = place(text(from));
            Place target = place(text(to));
            if (source == null || target == null) {
                return -1;
            }
            if (source.id.equals(target.id)) {
                return 0;
            }
            if (!source.parent().id.equals(target.parent().id)) {
                // copied next to the target first, so a failure leaves that as it was
                Place part = new Place(target.tree, target.id + ".part" + System.nanoTime());
                if (!copy(new File(text(from)), part) || !replace(part, target)) {
                    if (exists(part)) {
                        DocumentsContract.deleteDocument(content(), part.uri());
                    }
                    return -1;
                }
                return removeFile(from);
            }
            return replace(source, target) ? 0 : -1;
        } catch (IOException | RuntimeException ex) {
            Log.e(TAG, "cannot rename " + text(from), ex);
            return -1;
        }
    }

    /** Renames source to target, both in one folder. */
    private static boolean replace(Place source, Place target) throws IOException {
        // what is replaced is kept until the new one has its name
        Uri old = null;
        if (exists(target) && !source.id.equalsIgnoreCase(target.id)) {
            old = DocumentsContract.renameDocument(content(), target.uri(),
                    target.name() + ".old" + System.nanoTime());
            if (old == null) {
                return false;
            }
        }
        boolean renamed = false;
        try {
            renamed = DocumentsContract.renameDocument(content(), source.uri(), target.name()) != null;
        } finally {
            if (old != null && !renamed) {
                DocumentsContract.renameDocument(content(), old, target.name());
            }
        }
        if (old != null && renamed) {
            DocumentsContract.deleteDocument(content(), old);
        }
        return renamed;
    }

    /** To another folder: Android 7 cannot move there, so the content is copied. */
    private static boolean copy(File source, Place target) throws IOException {
        if (!source.isFile()) {
            return false;
        }
        if (!exists(target)) {
            create(target, "application/octet-stream");
        }
        try (FileInputStream in = new FileInputStream(source);
             ParcelFileDescriptor to = content().openFileDescriptor(target.uri(), "rwt")) {
            if (to == null) {
                return false;
            }
            try (FileOutputStream out = new FileOutputStream(to.getFileDescriptor())) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) > 0;) {
                    out.write(buffer, 0, n);
                }
                out.getFD().sync();
            }
        }
        return true;
    }
}
