# Audacity 4 on Android (arm64): porting kit

Native port: Audacity's C++/Qt code compiled with the Android NDK. No Linux
userland, no proot, no X server.

**Status: an earlier build runs on a phone (Android 13).** The features from the
latest round (see "Not yet tried on a device" below) have only been checked on a
desktop.

## On Android

- The interface shrinks at start-up to fit the screen; tablets are left alone.
- The **Android** button at the top opens: direct touch or trackpad (virtual
  mouse), pointer speed, pinch to zoom, key bar and the button that toggles it,
  orientation, interface size, keep screen on, language, sound output,
  microphone, share, temporary files, file access and Exit.
- Trackpad mode: one finger moves, tap clicks, hold then move drags, two-finger
  tap right-clicks, two fingers scroll, pinch zooms.
- **Key bar:** Ctrl, Shift, Alt (they stay down until tapped again), Play, Stop,
  Record, Undo, Redo, Delete, Cut, Copy, Paste, All, Zoom, Home, End, Esc. Any
  button Android passes to apps, such as a volume key, can be set to show and
  hide it (Android options, then press the button).
- **Back** works like Esc and never leaves the app. **Exit Audacity** in the
  options asks about unsaved work.
- **Calls and other audio:** playback pauses and recording stops for phone
  calls, when another app starts playing, and when headphones are unplugged.
- **Open with / Share:** audio and `.aup4` files can be sent to Audacity from
  other apps. Share sends the last export, or any file you pick, to another app.
- **Language:** follows the phone; can be changed in the options (restart
  needed). Audacity itself uses its own translations, some of which are only
  partial. The Android options and key bar are translated into 41 languages
  besides English (`port/android/assets/i18n`, one file each): every language
  Audacity has translated to about 30% or more. These were written by machine
  and not reviewed by native speakers. Corrections are one line in the file.
- Opening, saving and choosing folders use Android's file picker. A file that is
  not on the phone (a cloud app) is copied first; saving must be to the phone or
  an SD card.

## Build it

1. Create an empty GitHub repository and push this folder to it:

       git init && git add -A && git commit -m "Android port, first pass"
       git branch -M main
       git remote add origin https://github.com/<you>/<repo>.git
       git push -u origin main

2. Open the **Actions** tab. "Android arm64 APK" starts on its own.
3. If it succeeds, download the `audacity-port-arm64` artifact. If it fails,
   copy the failing step's log (the first `error:` and the lines around it).

Uploading through the GitHub website can skip the hidden `.github` folder; check
that `.github/workflows/android.yml` is there.

## Updating without uninstalling

Android installs an update over an app only if both are signed with the same key.
In the repository, under Settings, then Secrets and variables, then Actions, add:

- `KEYSTORE_BASE64`: your PKCS12 keystore (key alias `audacity`), base64 encoded
- `KEYSTORE_PASSWORD`: its password

Never commit the keystore itself. To make your own:

    keytool -genkeypair -keystore signing.p12 -storetype PKCS12 -alias audacity \
        -keyalg RSA -keysize 4096 -validity 10950 -dname "CN=Audacity Android"
    base64 -w0 signing.p12

Without the secrets each build gets a one-off key, and the old app has to be
uninstalled first.

## APK size

The native libraries are compressed inside the APK (Android unpacks them when it
installs, so the installed app is not smaller), unused code is dropped at link
time, and developers' test scripts are left out. Each build lists the largest
files on the run's summary page.

## FFmpeg formats

M4A/AAC, AC3, AMR, WMA and the sound of video files use FFmpeg. The workflow
runs `scripts/build-ffmpeg.sh`, which builds an audio-only FFmpeg 7.1.1 and the
opencore-amr encoder from pinned commits, and packs the libraries in the APK
(a few MB). If FFmpeg's configure step fails, the script now prints the reason.

## Why this route

Audacity 4 (Sept 2026) replaced wxWidgets widgets with a Qt 6 interface, and Qt
supports Android. Audacity 3.x would need its whole interface rewritten.
wxWidgets is still used underneath, but only its non-GUI "base" library.

## What is changed

| Area | Change |
|---|---|
| Platform detection | looked at the build machine, so an Android cross-build passed as desktop Linux |
| Startup | `main.cpp` forced the X11 backend on Android (it also defines `Q_OS_LINUX`) |
| Audio | new AAudio driver for PortAudio (`port/aaudio/`), playback, record, full duplex |
| Files | "All files access" + Android's file picker, whose answers are turned into real paths |
| Trackpad | Android 14+ two-finger swipes are converted to wheel scrolling; pinches to Audacity's zoom keys |
| Data files | packed in the APK, unpacked to app storage on first run |
| Libraries | static Android builds for expat, libpng, wxBase, PortAudio, LAME, SQLite, TwoLAME, SBSMS |
| wxWidgets | its 2011 Android GUI profile is skipped: wrong sizes on arm64, and it switched off features Audacity uses |

## Off for now

VST3 and LV2 plugins, audio.com cloud, Bluetooth microphones, recording in the
background.

## Graphics

Qt Quick draws through the GPU (OpenGL ES) by default, and waveforms are built
as scene-graph geometry. Spectrogram, rulers and meters are painted on the CPU
and uploaded as textures. No extra work is planned until it runs.

## Fixed after the first device test of this round

- Effect, Generate and Nyquist Prompt windows crashed the app. Likely cause:
  their preset bar and buttons were separate native windows inside the dialog.
  They are now ordinary items. Checked on the desktop stand-in, not yet on a device.
- The layout (Modern/Classic) screen is back in the first-start setup (3 pages
  again). Classic works now that the windows are fixed.
- No update checks: the "check for updates" setting, its Help-menu entry and the
  check at startup are gone on Android (the app is updated by installing a new APK).
- First start also asks where to save: after the touch question, a dialog offers
  a folder for projects and exports ("Later" keeps Audacity's private folder).
  It is saved in the app and can be changed in the Android button > "Output
  folder". Changing it restarts Audacity (no files are deleted) and replaces the
  remembered project, export and label folders. Audacity reads it from the
  environment variable `AUDACITY_OUTPUT_DIR`, set by the activity before the
  native code starts.

### Fixed: Audacity stayed in English

Android does not set `LANG`, so Audacity saw a phone with no language; only the
Android options, which ask Java, were translated. The app now sets `LANG` and
`LANGUAGE` from the phone's language. Checked on the desktop stand-in: with
neither set it starts in English, and with them it starts translated.

### Diagnostics

Audacity's own log messages, which include the text of Qt's fatal errors, now also
go to logcat under the tag `Audacity` (`logdefdest.cpp` in `patches/muse.patch`).
After a crash: `su -c 'logcat -b all -d -v threadtime' > /sdcard/Download/log.txt`.

### Fixed: the data files were missing from the APK

Building everything made the APK before the data files (`share`: translations,
workspaces) were copied in, and the later "Package" step reused it. The app was
therefore missing them (hence Audacity staying in English, whatever the language
fix). The workflow now deletes that first APK so the packaging step makes a new
one, and fails the build if the APK has no `assets/share`.

## 32-bit ARM (armv7)

For phones that cannot run the arm64 app. A separate APK, built by its own
workflow (`.github/workflows/android-armv7.yml`, started by hand from the Actions
tab; the file is `audacity-port-armv7.apk`). The lowest Android version is 9
(API 28), same as arm64: Qt 6 itself needs it. FFmpeg is built without its
hand-written assembly there. It has never been built or run yet, so expect a
round of fixes after the first build.

## Not yet tried on a device

Calls and other audio, Back and Exit, Open with and Share, sound device choice,
key bar, Ctrl/Shift with mouse clicks, language choice, Nyquist effects, the
smaller APK. The Android build of the translations
has not been run. Nyquist failed in the first NDK build (Android has no `ushort`,
`ulong` or `sys/timeb.h`); the fix is in
`src/effects/nyquist/libnyquist/android`, and its C and C++ files now compile
for arm64 against Android's C headers. Linking and packaging with it have not
been run. An effect's own Preview is not paused by calls. Opening a second project while one is open uses a second
window, which may behave oddly on a phone.

## Tested so far

- `test/aaudio/run.sh <portaudio-19.7.0>`: driver logic against a *simulated*
  AAudio, with address and undefined-behaviour sanitisers. Passes.
- The patched PortAudio builds on a desktop, with and without the Android branch.
- On the desktop stand-in with the script's FFmpeg: export of MP3, M4A, AC3, AMR
  and WMA gives valid files; M4A and WMA import again. The Android cross-build of
  FFmpeg passes on GitHub.
- Gestures, interface scale, picker path handling, translation files and
  language matching (`test/java`, run from the kit's top folder). Pass.
- The Java code compiles against the Android 14 API; the manifest passes aapt2.
- On the desktop stand-in, with the Java side faked: opening and importing files
  handed over from outside, pause and stop on an interruption (playing and
  recording), Exit asking to save, the language override, a Nyquist effect, and
  the key bar's shortcuts.
- Patches apply to a clean checkout of the pinned commit.

- wxBase and the libraries after it build through the project's dependency
  builder in Android mode, using a desktop compiler with `__ANDROID__` defined.

- Audacity itself compiles and links with desktop Qt 6.11.1 and clang, with the
  build set to Android and `Q_OS_ANDROID` defined. `cmake --install` works there.
- The desktop stand-in also starts headless: it loads the interface and creates
  a new project without any System V calls.

Not tested on a device by the porter: see the status at the top.

## Likely trouble spots, in order

1. wxBase cross-compiling: wxWidgets has no official Android support.
2. Other libraries under the NDK (none had an Android build before).
3. Code assuming desktop Linux (`Q_OS_LINUX` is true on Android).
4. Plugin registration, which launches the app as a child process on desktop.
5. Floating panels and dialogs, since Android handles extra windows poorly.
6. Trackpad direction and speed, which need a real device to confirm.

## arm32 later

The dependency system already maps `armeabi-v7a`. Needed: the matching Qt kit, a
second CI job, and an `armv7` branch in `GetPlatformInfo.cmake`, which currently
falls back to x86_64 for unknown CPUs.

## Licence

Audacity is GPL-3.0: if you share an APK, share this source with it. "Audacity"
and its icon are trademarks. The app uses both for personal use; before
publishing it, rename it or ask the trademark holder. FFmpeg is built as LGPL-3.0
with opencore-amr (Apache-2.0); some of its codecs may be covered by patents
where you distribute the app.
