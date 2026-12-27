/*
 * Writing to SD cards on Android 7 to 10, where an app may read a card by path
 * but may only change it through the permission the user gives in Android's own
 * dialog. The calls that change files are redirected inside this app: each is
 * tried as usual and, when Android refuses it, done through that permission.
 * The files are written straight to the card.
 */
#pragma once

struct CardBackend {
    int (*granted)(const char* path);                  // may path be changed?
    int (*openFile)(const char* path, int truncate);   // a read/write descriptor, made if needed; -1 if not
    int (*removeFile)(const char* path);               // 0 when done
    int (*renameFile)(const char* from, const char* to);
    int (*makeFolder)(const char* path);
};

/* Redirects the calls of every loaded library whose path contains "libraries".
 * Returns how many places were changed. */
int cardInstall(const CardBackend& backend, const char* libraries);

/* Android only, in cardaccess_android.cpp: call once at start */
void installCardAccess();
