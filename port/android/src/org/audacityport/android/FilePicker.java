package org.audacityport.android;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Android's own file picker, used by Audacity's open, save and folder dialogs.
 *
 * The native code calls start() and then asks poll() until there is an answer.
 * Audacity works with ordinary file paths, so what the picker returns is turned
 * into paths here (the app has access to all files).
 */
public final class FilePicker {
    private static final String TAG = "AudacityPort";
    private static final int REQUEST = 0x4155;

    private static final int OPEN = 0;
    private static final int OPEN_MANY = 1;
    private static final int SAVE = 2;
    private static final int FOLDER = 3;

    private static Activity activity;
    private static int current;         // id of the latest request
    private static int mode;
    private static String saveExtension = "";
    private static String result;       // null while the picker is open

    private FilePicker() { }

    static synchronized void attach(Activity to) {
        activity = to;
    }

    static synchronized Activity activity() {
        return activity;
    }

    private static final String USED_FOLDERS = "temporaryFolders";

    /**
     * For the "Temporary files location" preference. Before Android 11 an app may
     * only write to its own folder on an SD card, so that one stands in for a
     * folder that cannot be written. Empty when neither can be used.
     */
    public static synchronized String temporaryFolder(String path) {
        if (activity == null || canWrite(new File(path))) {
            return path;
        }
        for (File own : activity.getExternalFilesDirs(null)) {
            int end = own == null ? -1 : own.getAbsolutePath().indexOf("/Android/data/");
            if (end > 0 && (path + "/").startsWith(own.getAbsolutePath().substring(0, end + 1))) {
                File folder = new File(own, "SessionData");
                if ((folder.isDirectory() || folder.mkdirs()) && canWrite(folder)) {
                    return folder.getAbsolutePath();
                }
            }
        }
        return "";
    }

    static boolean canWrite(File folder) {
        try {
            File probe = File.createTempFile("write", null, folder);
            if (!probe.delete()) {
                Log.w(TAG, "could not remove " + probe);
            }
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    /** Every folder Audacity has worked in, so "Temporary files" can find what is in them. */
    public static synchronized void rememberTemporaryFolder(String path) {
        if (activity != null) {
            Set<String> used = new HashSet<>(usedFolders(activity));
            used.add(path);
            preferences(activity).edit().putStringSet(USED_FOLDERS, used).commit();
        }
    }

    static Set<String> usedFolders(Context context) {
        return preferences(context).getStringSet(USED_FOLDERS, new HashSet<String>());
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("temporary", Context.MODE_PRIVATE);
    }

    /**
     * Opens the picker. path is the folder to start in, or for saving the
     * suggested file; extension is what a saved file is expected to end in.
     */
    public static synchronized int start(int what, String path, String extension) {
        final int id = ++current;
        mode = what;
        saveExtension = extension;
        result = null;
        final Intent intent = intent(what, path, extension);
        final Activity from = activity;
        from.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    from.startActivityForResult(intent, REQUEST);
                } catch (RuntimeException ex) {
                    Log.e(TAG, "no file picker", ex);
                    finish(id, "");
                }
            }
        });
        return id;
    }

    /** Receives the folder chosen by {@link #chooseFolder}; the path is empty when cancelled. */
    interface FolderListener {
        void chosen(String path);
    }

    /** For the Android options: asks for a folder and calls back on the UI thread. */
    static void chooseFolder(String start, final FolderListener listener) {
        final int id = start(FOLDER, start, "");
        final Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                String paths = poll(id);
                if (paths == null) {
                    handler.postDelayed(this, 300);
                    return;
                }
                int end = paths.indexOf('\n');
                listener.chosen(end < 0 ? paths : paths.substring(0, end));
            }
        }, 300);
    }

    /** Null while waiting, empty when cancelled, else one path per line. */
    public static synchronized String poll(int id) {
        return id == current ? result : "";
    }

    private static synchronized void finish(int id, String paths) {
        if (id == current) {
            result = paths;
        }
    }

    private static String primaryRoot() {
        return Environment.getExternalStorageDirectory().getAbsolutePath();
    }

    private static Intent intent(int what, String path, String extension) {
        Intent intent;
        String folder = path;
        if (what == FOLDER) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        } else if (what == SAVE) {
            intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            File file = new File(path);
            folder = file.getParent() == null ? "" : file.getParent();
            String name = file.isDirectory() ? "" : file.getName();
            if (!name.isEmpty() && !extension.isEmpty() && name.indexOf('.') < 0) {
                name = name + "." + extension;
            }
            int dot = name.lastIndexOf('.');
            String end = dot < 0 ? extension : name.substring(dot + 1);
            // the matching type, or Android adds an extension of its own
            String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(end.toLowerCase());
            intent.setType(type != null ? type : "application/octet-stream");
            intent.putExtra(Intent.EXTRA_TITLE, name);
        } else {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");     // Android cannot filter by extension
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, what == OPEN_MANY);
        }
        String start = PickerPaths.toStorageId(folder, primaryRoot());
        if (start != null) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", start));
        }
        return intent;
    }

    /** From the activity. Returns false for results that are not ours. */
    static boolean onResult(int requestCode, int resultCode, Intent data) {
        if (activity() != null && CardFiles.onResult(activity(), requestCode, resultCode, data)) {
            return true;
        }
        if (requestCode != REQUEST) {
            return false;
        }
        final int id;
        final int what;
        synchronized (FilePicker.class) {
            id = current;
            what = mode;
        }
        final List<Uri> uris = new ArrayList<>();
        if (resultCode == Activity.RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    uris.add(data.getClipData().getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
        }
        final Activity context = activity;
        // off the UI thread: a file from a cloud app has to be downloaded first
        new Thread() {
            @Override
            public void run() {
                StringBuilder paths = new StringBuilder();
                for (Uri uri : uris) {
                    String path = null;
                    try {
                        path = toPath(context, uri, what);
                    } catch (IOException | RuntimeException ex) {
                        Log.e(TAG, "cannot use " + uri, ex);
                    }
                    if (path != null) {
                        paths.append(path).append('\n');
                    } else {
                        complain(context, what);
                    }
                }
                deliver(context, id, what, paths.toString());
            }
        }.start();
        return true;
    }

    /** Hands the paths to Audacity, first asking for an SD card it may not write to yet. */
    private static void deliver(final Activity context, final int id, int what, final String paths) {
        String card = null;
        for (String path : paths.split("\n")) {
            // imported files are only read
            if ((what == SAVE || what == FOLDER || PickerPaths.isProject(path))
                    && CardFiles.needsAccess(path)) {
                card = path;
                break;
            }
        }
        if (card == null) {
            finish(id, paths);
            return;
        }
        final String path = card;
        final boolean writes = what == SAVE || what == FOLDER;
        context.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                CardFiles.request(context, path, new Runnable() {
                    @Override
                    public void run() {
                        finish(id, writes && !CardFiles.allowed(path) ? "" : paths);
                    }
                });
            }
        });
    }

    /** Files handed over by another app: find or copy them, then tell Audacity. */
    static void open(final Activity context, final List<Uri> uris) {
        if (uris.isEmpty()) {
            return;
        }
        new Thread() {
            @Override
            public void run() {
                for (Uri uri : uris) {
                    String path = null;
                    try {
                        path = toPath(context, uri, OPEN);
                    } catch (IOException | RuntimeException ex) {
                        Log.e(TAG, "cannot use " + uri, ex);
                    }
                    if (path != null) {
                        Bridge.post("open", path);
                    } else {
                        complain(context, OPEN);
                    }
                }
            }
        }.start();
    }

    private static void complain(final Activity context, final int what) {
        context.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(context, what == OPEN || what == OPEN_MANY
                        ? Text.t("Could not open that file")
                        : Text.t("Audacity can only save to this phone's storage or SD card"),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private static String toPath(Activity context, Uri uri, int what) throws IOException {
        String path = realPath(context, uri, what == FOLDER);
        ContentResolver content = context.getContentResolver();
        if (what == FOLDER) {
            if (path == null || !new File(path).isDirectory()) {
                return null;
            }
            if (CardFiles.needsAccess(path)) {
                // choosing the folder already gives access to it: keep that
                content.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            }
            return path;
        }
        if (what == SAVE) {
            if (path == null) {
                DocumentsContract.deleteDocument(content, uri);
                return null;
            }
            // the picker made an empty file; let Audacity create it itself
            File file = new File(path);
            if (file.isFile() && file.length() == 0 && !file.delete()) {
                // on an SD card only the picker's permission can
                DocumentsContract.deleteDocument(content, uri);
            }
            // A name typed without an extension gets it here, and never one already taken:
            // the picker only asked about replacing the name as typed
            String extension = saveExtension;
            if (!extension.isEmpty() && file.getName().indexOf('.') < 0 && file.getParentFile() != null) {
                return PickerPaths.unused(file.getParentFile(), file.getName() + "." + extension).getPath();
            }
            return path;
        }
        if (path != null && new File(path).canRead()) {
            return path;
        }
        return copyIn(context, uri);
    }

    private static String realPath(Activity context, Uri uri, boolean tree) {
        if ("file".equals(uri.getScheme())) {
            return uri.getPath();
        }
        String authority = uri.getAuthority();
        String id = tree ? DocumentsContract.getTreeDocumentId(uri)
                : DocumentsContract.isDocumentUri(context, uri)
                        ? DocumentsContract.getDocumentId(uri) : null;
        if (id != null && "com.android.externalstorage.documents".equals(authority)) {
            return PickerPaths.fromStorageId(id, primaryRoot());
        }
        if (id != null && id.startsWith("raw:")) {
            return id.substring(4);
        }
        if (id != null && (id.matches("(msf|msd|audio|video|image|document):[0-9]+"))) {
            long row = Long.parseLong(id.substring(id.indexOf(':') + 1));
            return dataColumn(context, ContentUris.withAppendedId(
                    MediaStore.Files.getContentUri("external"), row));
        }
        return tree ? null : dataColumn(context, uri);
    }

    private static String dataColumn(Activity context, Uri uri) {
        try (Cursor c = context.getContentResolver()
                .query(uri, new String[] {"_data"}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getColumnIndex("_data") >= 0) {
                return c.getString(c.getColumnIndex("_data"));
            }
        } catch (RuntimeException ex) {
            Log.w(TAG, "no path for " + uri, ex);
        }
        return null;
    }

    /** For files that are not on the phone (cloud apps): keep a copy and open that. */
    private static String copyIn(Activity context, Uri uri) throws IOException {
        String name = null;
        try (Cursor c = context.getContentResolver()
                .query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
            }
        }
        File folder = new File(context.getExternalFilesDir(null), "Imported");
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("cannot create " + folder);
        }
        // never over an earlier copy: it may hold saved work
        File copy = PickerPaths.unused(folder, PickerPaths.safeName(name));
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("nothing to read in " + uri);
            }
            boolean complete = false;
            try (OutputStream out = new FileOutputStream(copy)) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) > 0;) {
                    out.write(buffer, 0, n);
                }
                complete = true;
            } finally {
                // no half a file, as after running out of space
                if (!complete && copy.exists() && !copy.delete()) {
                    Log.w(TAG, "could not remove " + copy);
                }
            }
        }
        return copy.getAbsolutePath();
    }
}
