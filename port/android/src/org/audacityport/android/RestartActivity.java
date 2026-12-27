package org.audacityport.android;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.widget.Toast;

import java.io.File;
import java.util.List;

/**
 * Deletes the temporary files and starts Audacity again. It runs in a process of
 * its own (see the manifest) and ends Audacity's first, so that nothing writes
 * the files back while they are being deleted.
 */
public final class RestartActivity extends Activity {
    static final String AUDACITY_PROCESS = "audacityProcess";
    /** Restart only, for when nothing has to be deleted. */
    static final String KEEP_FILES = "keepFiles";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // a separate process from the app's, so the language is read again here
        String language = getSharedPreferences("android_options", MODE_PRIVATE)
                .getString("language", "");
        Languages.loadText(this, language);
        int audacity = getIntent().getIntExtra(AUDACITY_PROCESS, -1);
        if (state == null && audacity > 0 && audacity != Process.myPid()) {
            Process.killProcess(audacity);
            int left = getIntent().getBooleanExtra(KEEP_FILES, false)
                    ? 0 : TempFiles.delete(temporaryFiles(this));
            if (left > 0) {
                Toast.makeText(this, String.format(Text.t("%d files could not be deleted"), left),
                        Toast.LENGTH_LONG).show();
            }
            Intent again = getPackageManager().getLaunchIntentForPackage(getPackageName());
            again.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(again);
        }
        finish();
        Process.killProcess(Process.myPid());
    }

    static List<File> temporaryFiles(Activity context) {
        File external = context.getExternalFilesDir(null);
        List<File> files = TempFiles.find(
                new File[] {context.getCacheDir(), context.getExternalCacheDir()},
                context.getFilesDir(),
                external == null ? null : new File(external, "Imported"));
        TempFiles.findUnsaved(FilePicker.usedFolders(context), files);
        return files;
    }
}
