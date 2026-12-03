package ai.comma.remotehud;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * Lets the voice assistant hear through the car's hands-free microphone (2026-12-03).
 *
 * The assistant listens with Android's SpeechRecognizer, which records from whatever input
 * the phone currently routes to: the phone's own microphone, even while the car's hands-free
 * (Bluetooth HFP) is connected, because that microphone is only used while a call-audio link
 * (SCO) is up. The navigation apps' own voice search opens that link for itself; this does
 * the same for the time the assistant listens, and closes it again before the answer is
 * spoken (media audio is held back by the car while the link is up).
 *
 * Without a connected hands-free, or when the link does not come up in time, listening
 * starts on the phone's microphone as before. Main thread only.
 */
final class CarMic {
    private static final long CONNECT_TIMEOUT_MS = 2500;
    // The route change lands a moment after the link reports connected.
    private static final long SETTLE_MS = 250;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private BroadcastReceiver receiver;
    private Runnable pending;        // the caller's start, not run yet
    private boolean held;
    private boolean legacySco;
    private static String lastNote = "";

    CarMic(Context context) {
        this.context = context.getApplicationContext();
    }

    private static void note(String text) {
        if (text.equals(lastNote)) return;   // once per change, not once per button press
        lastNote = text;
        HudDiagnostics.log("car mic: " + text);
    }

    private static boolean handsFree(AudioDeviceInfo[] devices) {
        for (AudioDeviceInfo device : devices) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true;
        }
        return false;
    }

    private static String types(AudioDeviceInfo[] devices) {
        StringBuilder out = new StringBuilder();
        for (AudioDeviceInfo device : devices) {
            if (out.length() > 0) out.append(',');
            out.append(device.getType());
        }
        return out.toString();
    }

    /**
     * Runs ready once the car microphone is connected; at once without a hands-free, and
     * after CONNECT_TIMEOUT_MS on the phone's microphone if the link does not come up.
     */
    void acquire(Runnable ready) {
        release();
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        AudioDeviceInfo[] inputs = audio == null ? new AudioDeviceInfo[0]
                : audio.getDevices(AudioManager.GET_DEVICES_INPUTS);
        if (audio == null || !handsFree(inputs)) {
            note("no hands-free microphone connected, phone microphone (input types " + types(inputs) + ")");
            ready.run();
            return;
        }
        pending = ready;
        held = true;
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                        == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                    connected();
                }
            }
        };
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            boolean set = false;
            if (Build.VERSION.SDK_INT >= 31) {
                for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
                    if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                        set = audio.setCommunicationDevice(device);
                        break;
                    }
                }
            }
            if (!set) {
                legacySco = true;
                audio.startBluetoothSco();
                audio.setBluetoothScoOn(true);
            }
        } catch (Exception e) {
            note("hands-free link failed (" + e + "), phone microphone");
            Runnable start = pending;
            release();
            if (start != null) start.run();
            return;
        }
        main.postDelayed(() -> {
            if (pending == null) return;
            note("hands-free link did not come up in " + CONNECT_TIMEOUT_MS + " ms, phone microphone");
            Runnable start = pending;
            release();
            start.run();
        }, CONNECT_TIMEOUT_MS);
    }

    private void connected() {
        if (pending == null) return;
        Runnable start = pending;
        pending = null;
        main.removeCallbacksAndMessages(null);
        note("listening through the hands-free microphone");
        main.postDelayed(start, SETTLE_MS);
    }

    /** Closes the link (listening is over or was cancelled). Safe to call when not held. */
    void release() {
        main.removeCallbacksAndMessages(null);
        pending = null;
        if (receiver != null) {
            try {
                context.unregisterReceiver(receiver);
            } catch (Exception ignored) {
            }
            receiver = null;
        }
        if (!held) return;
        held = false;
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return;
        try {
            if (legacySco) {
                audio.setBluetoothScoOn(false);
                audio.stopBluetoothSco();
            } else if (Build.VERSION.SDK_INT >= 31) {
                audio.clearCommunicationDevice();
            }
        } catch (Exception ignored) {
        }
        legacySco = false;
    }
}
