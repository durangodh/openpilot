package ai.s20.ui;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import org.json.JSONObject;

/**
 * openpilot's alert sounds on the S20 (soundd is off there): comma's wavs from share/sounds (launch_s20.sh copies them)
 * played with soundd's rules (AlertSoundLogic) on an AudioTrack, alarm stream. Fed from ui.json by OverlayView:
 * "alert_sound" (selfdriveState.alertSound, or warningImmediateSystem when selfdriveState stopped while engaged) and
 * "alert_volume" (%). When ui.json itself stops coming while engaged, the same critical sound for up to 10 s
 * (soundd's check_selfdrive_timeout_alert). A missing wav falls back to a plain beep.
 */
public class AlertSound {
  static final File DIR = new File("/data/s20pilot/share/sounds");
  static final int BLOCK = 4096;  // soundd SAMPLE_BUFFER, about 85 ms
  static final double UI_TIMEOUT = 5.0;
  private static AlertSound instance;

  final AlertSoundLogic logic = new AlertSoundLogic();
  private final Context ctx;
  private Thread thread;
  private volatile boolean running;
  private double nextLoad = 0, lastFresh = 0;
  private boolean lastEnabled = false, missingWav = false, critical = false, warning = false;
  private volatile String testAlert = null;
  private volatile double testUntil = 0;

  static synchronized AlertSound get(Context c) {
    if (instance == null) instance = new AlertSound(c.getApplicationContext());
    return instance;
  }

  private AlertSound(Context c) { ctx = c; }

  static double now() { return System.nanoTime() / 1e9; }

  /** comma's wavs; reloaded every 5 s until all are there (launch_s20.sh copies them at start) */
  private void load(double now) {
    if (now < nextLoad) return;
    nextLoad = now + 5.0;
    boolean missing = false;
    Map<String, float[]> fallback = new HashMap<>();
    fallback.put("engage", AlertSoundLogic.beep(1100, 0.12, 0.3));
    fallback.put("disengage", AlertSoundLogic.beep(600, 0.15, 0.3));
    fallback.put("refuse", AlertSoundLogic.beep(400, 0.3, 0.4));
    fallback.put("prompt", AlertSoundLogic.beep(880, 0.15, 0.75));
    fallback.put("promptRepeat", AlertSoundLogic.beep(880, 0.15, 0.75));
    fallback.put("promptDistracted", AlertSoundLogic.beep(880, 0.15, 0.75));
    fallback.put("preAlert", AlertSoundLogic.beep(700, 0.2, 1.0));
    for (String k : new String[]{"warningSoft", "warningImmediateSystem", "warningImmediateUser"})
      fallback.put(k, AlertSoundLogic.beep(2000, 0.25, 0.54));
    fallback.put(AlertSoundLogic.CRITICAL_MAX, AlertSoundLogic.beep(2500, 0.4, 0.54));
    fallback.put(AlertSoundLogic.DM_CRITICAL_MAX, AlertSoundLogic.beep(2500, 0.4, 0.54));
    for (Map.Entry<String, Object[]> e : AlertSoundLogic.SOUNDS.entrySet()) {
      float[] s = null;
      try { s = AlertSoundLogic.parseWav(Files.readAllBytes(new File(DIR, (String) e.getValue()[0]).toPath())); } catch (Exception ignored) {}
      if (s == null) { missing = true; s = fallback.get(e.getKey()); }
      synchronized (logic) { logic.setSound(e.getKey(), s); }
    }
    missingWav = missing;
    if (!missing) nextLoad = Double.MAX_VALUE;
  }

  boolean usingFallback() { return missingWav; }

  private synchronized void start() {
    if (thread != null) return;
    running = true;
    thread = new Thread(this::run, "s20-alert-sound");
    thread.setPriority(Thread.MAX_PRIORITY);
    thread.start();
  }

  private void run() {
    AudioTrack track = null;
    try {
      AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
      // a dedicated openpilot phone: the alarm stream at full, S20AlertVolume sets the level (soundd has no volume knob)
      try { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0); } catch (Exception ignored) {}
      int min = AudioTrack.getMinBufferSize(AlertSoundLogic.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
      track = new AudioTrack.Builder()
          .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
          .setAudioFormat(new AudioFormat.Builder().setSampleRate(AlertSoundLogic.SAMPLE_RATE)
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
          .setBufferSizeInBytes(Math.max(min, BLOCK * 2 * 2))
          .setTransferMode(AudioTrack.MODE_STREAM).build();
      track.play();
      float[] f = new float[BLOCK];
      short[] pcm = new short[BLOCK];
      while (running) {
        logic.tick(now());
        logic.fill(f, BLOCK);
        for (int i = 0; i < BLOCK; i++) pcm[i] = (short) Math.max(-32768, Math.min(32767, Math.round(f[i] * 32767f)));
        track.write(pcm, 0, BLOCK);  // blocking: paces this loop at the sample rate
      }
    } catch (Exception e) {
      android.util.Log.e("s20ui", "alert sound", e);
    } finally {
      if (track != null) { try { track.stop(); } catch (Exception ignored) {} track.release(); }
      synchronized (this) { thread = null; }
    }
  }

  /** every screen frame: u = ui.json (null if none), fresh = it is recent */
  void update(JSONObject u, boolean fresh) {
    double now = now();
    load(now);
    start();
    String alert = "none";
    if (u != null && fresh) {
      lastFresh = now;
      lastEnabled = u.optBoolean("enabled");
      alert = u.optString("alert_sound", "none");
      logic.setBaseVolume(u.optInt("alert_volume", 80) / 100.0);
      critical = u.optBoolean("alert_critical", false);
      warning = u.optBoolean("alert_warning", false);
    } else if (lastEnabled && lastFresh > 0) {
      double missing = now - lastFresh;
      if (missing > UI_TIMEOUT && missing - UI_TIMEOUT < 10) alert = "warningImmediateSystem";
    }
    if (testAlert != null) {
      if (now < testUntil && alert.equals("none")) alert = testAlert; else testAlert = null;
    }
    logic.updateAlert(AlertSoundLogic.allowed(alert, critical, warning), now);
  }

  /** settings: play one sound at the current volume, e.g. "engage" or "warningImmediateSystem" (2 s) */
  void test(String alert, int volumePct) {
    double now = now();
    load(now);
    start();
    logic.setBaseVolume(volumePct / 100.0);
    testAlert = alert;
    testUntil = now + 2.0;
    logic.updateAlert(alert, now);
  }
}
