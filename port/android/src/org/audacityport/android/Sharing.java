package org.audacityport.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Files going to other apps ("Share") and coming from them ("Open with"). */
final class Sharing {
    private static final String TAG = "AudacityPort";
    static final int PICK_TO_SHARE = 0x4156;

    private Sharing() { }

    /** The files another app asked Audacity to open. */
    static List<Uri> incoming(Intent intent) {
        List<Uri> uris = new ArrayList<>();
        if (intent == null
                || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            return uris;    // reopened from the recent apps list
        }
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            uris.add(intent.getData());
        } else if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = stream(intent);
            if (uri != null) {
                uris.add(uri);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            List<Uri> all = streams(intent);
            if (all != null) {
                uris.addAll(all);
            }
        }
        return uris;
    }

    @SuppressWarnings("deprecation")
    private static Uri stream(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }

    @SuppressWarnings("deprecation")
    private static List<Uri> streams(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
    }

    static void chooseFile(Activity activity) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        activity.startActivityForResult(pick, PICK_TO_SHARE);
    }

    static void send(Activity activity, File file) {
        try {
            Uri uri = FileProvider.getUriForFile(activity,
                    activity.getPackageName() + ".qtprovider", file);
            send(activity, uri, typeOf(file.getName()));
        } catch (IllegalArgumentException ex) {
            Log.w(TAG, "cannot share " + file, ex);
            Toast.makeText(activity, Text.t("Use \"Choose a file\" to share that one"),
                    Toast.LENGTH_LONG).show();
        }
    }

    static void send(Activity activity, Uri uri, String type) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(type != null ? type : "application/octet-stream");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri("", uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        activity.startActivity(Intent.createChooser(send, Text.t("Share")));
    }

    private static String typeOf(String name) {
        String end = name.substring(name.lastIndexOf('.') + 1).toLowerCase();
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(end);
    }
}
