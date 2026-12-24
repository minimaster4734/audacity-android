package org.audacityport.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * The choice of speaker and microphone. The AAudio backend
 * (port/aaudio/pa_android_aaudio.c) reads it from the environment each time it
 * opens a stream.
 */
final class AudioDevices {
    private AudioDevices() { }

    static final String OUTPUT = "outputDevice";
    static final String INPUT = "inputDevice";

    static List<AudioDeviceInfo> list(Context context, boolean output) {
        AudioManager manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        List<AudioDeviceInfo> usable = new ArrayList<>();
        for (AudioDeviceInfo device : manager.getDevices(output
                ? AudioManager.GET_DEVICES_OUTPUTS : AudioManager.GET_DEVICES_INPUTS)) {
            if (kind(device.getType(), output) != null) {
                usable.add(device);
            }
        }
        return usable;
    }

    /** Null for the ones that are not offered (earpiece, telephony and so on). */
    private static String kind(int type, boolean output) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "Phone speaker";
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "Phone microphone";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: return "Wired headphones";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                return output ? "Wired headset" : "Headset microphone";
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB";
            // Bluetooth microphones need a phone-call connection, so only output
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return output ? "Bluetooth" : null;
            case AudioDeviceInfo.TYPE_HDMI: return output ? "HDMI" : null;
            default: return null;
        }
    }

    /** Not reported before Android 9. */
    private static String address(AudioDeviceInfo device) {
        return Build.VERSION.SDK_INT >= 28 ? device.getAddress() : "";
    }

    static String name(AudioDeviceInfo device, boolean output) {
        String kind = kind(device.getType(), output);
        if (kind.equals("USB") || kind.equals("Bluetooth")) {
            return Text.t(kind) + ": " + device.getProductName();
        }
        String where = address(device);    // "bottom" and "back" microphones
        return where.isEmpty() || output ? Text.t(kind) : Text.t(kind) + " (" + where + ")";
    }

    /** Stays the same when the device is unplugged and plugged in again. */
    static String key(AudioDeviceInfo device) {
        String where = device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC
                ? address(device) : "";    // USB addresses change
        return device.getType() + ":" + device.getProductName() + ":" + where;
    }

    /** Hands the saved choices to the backend. A missing device means "automatic". */
    static void apply(Context context, SharedPreferences prefs) {
        set("AU_AAUDIO_OUTPUT", find(context, prefs.getString(OUTPUT, ""), true));
        set("AU_AAUDIO_INPUT", find(context, prefs.getString(INPUT, ""), false));
    }

    private static int find(Context context, String key, boolean output) {
        for (AudioDeviceInfo device : list(context, output)) {
            if (key(device).equals(key)) {
                return device.getId();
            }
        }
        return 0;
    }

    private static void set(String name, int id) {
        try {
            if (id == 0) {
                Os.unsetenv(name);
            } else {
                Os.setenv(name, Integer.toString(id), true);
            }
        } catch (ErrnoException ex) {
            Log.w("AudacityPort", "could not set " + name, ex);
        }
    }
}
