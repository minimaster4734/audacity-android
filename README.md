# Audacity for Android

The real Audacity 4, running natively on your Android phone or tablet. It is
Audacity's own code compiled for Android: no Linux compatibility layer, no
virtual desktop, no background service. It opens, edits and saves your files
directly on the phone, and is far smaller than running Audacity on Linux inside
Android.

> Status: runs on 64-bit ARM phones (arm64), tested on Android 13. A 32-bit
> experimental build (ARMv7) is also available.

## What you can do

- **Edit audio like on the desktop.** Tracks, selections, clips, effects,
  Generate, Analyze, Nyquist effects and the Nyquist prompt.
- **Record and play** with the phone's own audio. Pick the sound output and the
  microphone in the options. Playback pauses and recording stops for phone calls,
  when another app starts playing, and when headphones are unplugged.
- **Open and save anywhere on the phone.** Audacity uses Android's file picker,
  including SD cards and cloud apps (files from a cloud app are copied first).
  On first start you choose the folder where projects and exports go, and you can
  change it later.
- **Many formats:** WAV, FLAC, OGG, MP3, plus M4A/AAC, AC3, AMR and WMA, and the
  sound of video files.
- **Open with and Share.** Send an audio file or `.aup4` project to Audacity from
  any app, and share your last export (or any file) to another app.

## Made for a touchscreen

- **Two ways to touch:** tap things directly, or use **virtual mouse** mode: your
  finger moves a pointer like a laptop trackpad. Tap to click, hold and move to
  drag or select, tap with two fingers to right-click, move two fingers to scroll,
  pinch to zoom.
- **Direct touch can select too:** hold one finger still until it buzzes, then move it to select
  audio or drag, like a pressed mouse button. Moving at once still scrolls or taps.
- **Mouse and keyboard work too**, including a trackpad on Android 14 and later.
- **Key bar:** an on-screen row for what a phone keyboard lacks. Ctrl, Shift and
  Alt (they stay down until tapped again), Play, Stop, Record, Undo, Redo, Delete,
  Cut, Copy, Paste, Select all, Zoom, Home, End and Esc. Choose a hardware button,
  such as a volume key, to show and hide it.
- **Button shortcuts:** make a hardware button, a pair of buttons, or a long press
  run any Audacity action. For example, hold Volume up for Fade in, tap it for
  Undo, and press both volume keys for Split. Set them in Android options, Shortcuts.
- **Fits the screen:** the interface is scaled on small displays, and you can
  make it smaller or larger. Choose landscape, portrait or rotate with the phone,
  and keep the screen on while you work.
- **Back works like Esc** and never throws you out of the app. Exit asks about
  unsaved work.
- **Classic or Modern layout**, chosen in the first-start setup.

## Your language

Audacity follows your phone's language. The Android menu and key bar are
translated into 42 languages; Audacity's own screens use its translations.
Translations of the Android parts were machine-made and are not yet reviewed by
native speakers; fixing one is a one-line edit in `port/android/assets/i18n`.

## Install

You build the APK yourself with GitHub Actions, no computer setup needed:

1. Put this folder in a new GitHub repository (check that the hidden
   `.github/workflows` folder is included).
2. Open the **Actions** tab. **Android arm64 APK** starts by itself; the first
   build takes a while.
3. Download the `audacity-port-arm64` artifact and install the APK.

## Good to know

- The app does not check for updates; you update by installing a new APK.
- Settings live in the **Android** button at the top of the screen.
- Not available yet: VST3 and LV2 plugins, audio.com cloud, Bluetooth
  microphones, recording while the app is in the background.
- If something crashes, the cause is written to `files/crash-report.txt` inside the app's data and to logcat under the tag `Audacity`.

## Licence

Audacity is GPL-3.0: if you share an APK, share this source with it. "Audacity"
and its icon are trademarks; the app uses them for personal use, so rename it or
ask the trademark holder before publishing. FFmpeg is built as LGPL-3.0 with
opencore-amr (Apache-2.0); some codecs may be covered by patents where you
distribute the app.
