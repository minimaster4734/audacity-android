package org.audacityport.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;

/**
 * Pauses playback and stops recording for phone calls, for other apps that start
 * playing, and when headphones are pulled out. Notification sounds only lower
 * the volume, which Android does by itself.
 */
final class AudioGuard implements Bridge.Listener {
    private final Context context;
    private final AudioManager manager;
    private final AudioManager.OnAudioFocusChangeListener listener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int change) {
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        Bridge.post("interrupt", "");
                    }
                }
            };
    private final AudioFocusRequest focus;    // null before Android 8
    private boolean held;

    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override
        public void onReceive(Context from, Intent intent) {
            Bridge.post("interrupt", "");
        }
    };

    AudioGuard(Context context) {
        this.context = context;
        manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        focus = Build.VERSION.SDK_INT >= 26
                ? new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setOnAudioFocusChangeListener(listener)
                        .build()
                : null;
    }

    @SuppressWarnings("deprecation")    // the only way before Android 8
    private int requestFocus() {
        return Build.VERSION.SDK_INT >= 26 ? manager.requestAudioFocus(focus)
                : manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN);
    }

    @SuppressWarnings("deprecation")
    private void abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            manager.abandonAudioFocusRequest(focus);
        } else {
            manager.abandonAudioFocus(listener);
        }
    }

    @Override
    public void busy(boolean busy) {
        if (busy == held) {
            return;
        }
        held = busy;
        if (busy) {
            context.registerReceiver(unplugged,
                    new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            // refused during a phone call
            if (requestFocus() != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                Bridge.post("interrupt", "");
            }
        } else {
            context.unregisterReceiver(unplugged);
            abandonFocus();
        }
    }
}
