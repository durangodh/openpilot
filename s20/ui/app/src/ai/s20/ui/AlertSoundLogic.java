package ai.s20.ui;

import java.util.HashMap;
import java.util.Map;

/**
 * comma's soundd (openpilot/selfdrive/ui/soundd.py) without the audio device: which sound plays, how often, at what
 * volume. AlertSound feeds it selfdriveState.alertSound (by name, from s20uid) and writes fill() to an AudioTrack.
 *  - sound_list: file, play count (0 = until the alert ends)
 *  - update_alert: a looping sound finishes its current loop instead of cutting off mid tone
 *  - critical alerts ramp to full volume in ALERT_RAMP_TIME s, then switch to their *_max sound after ALERT_MAX_TIME s
 * No microphone on the S20: the base volume is the S20AlertVolume setting instead of the cabin noise level.
 */
public class AlertSoundLogic {
  public static final int SAMPLE_RATE = 48000;
  static final double ALERT_RAMP_TIME = 4.0, ALERT_MAX_TIME = 8.0, MAX_VOLUME = 1.0;
  static final String NONE = "none", CRITICAL_MAX = "criticalMax", DM_CRITICAL_MAX = "dmCriticalMax";

  /** sound key -> {file, play count (0 = infinite)} */
  public static final Map<String, Object[]> SOUNDS = new HashMap<>();
  static final Map<String, String> CRITICAL_MAX_SOUNDS = new HashMap<>();
  static {
    SOUNDS.put("engage", new Object[]{"engage.wav", 1});
    SOUNDS.put("disengage", new Object[]{"disengage.wav", 1});
    SOUNDS.put("refuse", new Object[]{"refuse.wav", 1});
    SOUNDS.put("prompt", new Object[]{"warning.wav", 1});
    SOUNDS.put("promptRepeat", new Object[]{"warning.wav", 0});
    SOUNDS.put("promptDistracted", new Object[]{"dm_warning.wav", 0});
    SOUNDS.put("preAlert", new Object[]{"pre_alert.wav", 1});
    SOUNDS.put("warningSoft", new Object[]{"critical.wav", 0});
    SOUNDS.put("warningImmediateSystem", new Object[]{"critical.wav", 0});
    SOUNDS.put("warningImmediateUser", new Object[]{"dm_critical.wav", 0});
    SOUNDS.put(CRITICAL_MAX, new Object[]{"critical_max.wav", 0});
    SOUNDS.put(DM_CRITICAL_MAX, new Object[]{"dm_critical_max.wav", 0});
    CRITICAL_MAX_SOUNDS.put("warningSoft", CRITICAL_MAX);
    CRITICAL_MAX_SOUNDS.put("warningImmediateSystem", CRITICAL_MAX);
    CRITICAL_MAX_SOUNDS.put("warningImmediateUser", DM_CRITICAL_MAX);
  }

  /** sound key -> samples (-1..1) */
  final Map<String, float[]> loaded = new HashMap<>();
  String currentAlert = NONE, currentSound = NONE;
  long currentSoundFrame = 0;
  boolean pendingStop = false;
  double baseVolume = 0.8, currentVolume = 0.8, rampStartVolume = 0.8, rampStartTime = 0;

  public void setSound(String key, float[] samples) { loaded.put(key, samples); }

  public boolean playable(String alert) { return SOUNDS.containsKey(alert) && loaded.containsKey(alert); }

  public synchronized String alert() { return currentAlert; }

  public synchronized void setBaseVolume(double v) {
    baseVolume = Math.max(0.0, Math.min(MAX_VOLUME, v));
    if (!CRITICAL_MAX_SOUNDS.containsKey(currentAlert)) currentVolume = baseVolume;
  }

  private static int loops(String alert) { return (Integer) SOUNDS.get(alert)[1]; }

  static final java.util.Set<String> WARNING_SOUNDS = new java.util.HashSet<>(
      java.util.Arrays.asList("prompt", "promptRepeat", "promptDistracted", "preAlert"));

  /** S20AlertCritical off: the critical sounds (warningSoft / warningImmediateSystem / warningImmediateUser) stay quiet;
   *  S20AlertWarning off: the warning sounds (prompt / promptRepeat / promptDistracted / preAlert) too.
   *  engage / disengage / refuse always play. */
  public static String allowed(String alert, boolean critical, boolean warning) {
    if (alert == null) return NONE;
    if (!critical && CRITICAL_MAX_SOUNDS.containsKey(alert)) return NONE;
    if (!warning && WARNING_SOUNDS.contains(alert)) return NONE;
    return alert;
  }

  /** soundd update_alert; an unknown name (e.g. "complete", no sound in soundd) counts as none */
  public synchronized void updateAlert(String newAlert, double now) {
    if (newAlert == null || !playable(newAlert)) newAlert = NONE;
    boolean playedOnce = currentAlert.equals(NONE) || currentSoundFrame >= loaded.get(currentSound).length;
    if (newAlert.equals(NONE) && !currentAlert.equals(NONE) && loops(currentAlert) == 0) {
      if (playedOnce) {
        pendingStop = true;
      } else {
        currentAlert = NONE;
        currentSoundFrame = 0;
      }
      return;
    }
    pendingStop = false;
    if (!currentAlert.equals(newAlert) && (!newAlert.equals(NONE) || playedOnce)) {
      if (CRITICAL_MAX_SOUNDS.containsKey(newAlert)) {
        rampStartVolume = currentVolume;
        rampStartTime = now;
      }
      currentAlert = newAlert;
      currentSound = newAlert;
      currentSoundFrame = 0;
    }
  }

  /** soundd's per-cycle part: critical ramp and the switch to the max sound; otherwise the setting's volume */
  public synchronized void tick(double now) {
    if (CRITICAL_MAX_SOUNDS.containsKey(currentAlert)) {
      double elapsed = now - rampStartTime;
      double ramp = rampStartVolume + (MAX_VOLUME - rampStartVolume) * Math.max(0.0, Math.min(1.0, elapsed / ALERT_RAMP_TIME));
      currentVolume = Math.max(currentVolume, ramp);
      String max = CRITICAL_MAX_SOUNDS.get(currentAlert);
      if (elapsed >= ALERT_MAX_TIME && !currentSound.equals(max) && loaded.containsKey(max)) {
        currentSound = max;
        currentSoundFrame = 0;
      }
    } else if (currentAlert.equals(NONE)) {
      currentVolume = baseVolume;  // soundd: the volume only follows the surroundings between alerts
    }
  }

  /** soundd get_sound_data: frames of the current sound, looping as needed, times the volume */
  public synchronized void fill(float[] out, int frames) {
    java.util.Arrays.fill(out, 0, frames, 0f);
    if (currentAlert.equals(NONE)) return;
    int numLoops = loops(currentAlert);
    float[] data = loaded.get(currentSound);
    int written = 0;
    int cur = (int) (currentSoundFrame % data.length);
    long done = currentSoundFrame / data.length;
    while (written < frames && (numLoops == 0 || done < numLoops)) {
      int n = Math.min(data.length - cur, frames - written);
      System.arraycopy(data, cur, out, written, n);
      written += n;
      currentSoundFrame += n;
      cur = (int) (currentSoundFrame % data.length);
      done = currentSoundFrame / data.length;
      if (pendingStop && cur == 0) {
        currentAlert = NONE;
        pendingStop = false;
        break;
      }
    }
    float v = (float) currentVolume;
    for (int i = 0; i < written; i++) out[i] *= v;
  }

  /** 16-bit mono 48 kHz PCM wav -> samples, null if it is anything else (e.g. a git-lfs pointer) */
  public static float[] parseWav(byte[] b) {
    if (b == null || b.length < 44 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F') return null;
    int pos = 12, channels = 0, bits = 0, rate = 0;
    while (pos + 8 <= b.length) {
      String id = new String(b, pos, 4, java.nio.charset.StandardCharsets.US_ASCII);
      int len = le32(b, pos + 4);
      int body = pos + 8;
      if (id.equals("fmt ") && len >= 16 && body + 16 <= b.length) {
        if (le16(b, body) != 1) return null;  // PCM only
        channels = le16(b, body + 2);
        rate = le32(b, body + 4);
        bits = le16(b, body + 14);
      } else if (id.equals("data")) {
        if (channels != 1 || bits != 16 || rate != SAMPLE_RATE) return null;
        int n = Math.min(len, b.length - body) / 2;
        float[] s = new float[n];
        for (int i = 0; i < n; i++) s[i] = (short) le16(b, body + 2 * i) / 32768f;
        return n > 0 ? s : null;
      }
      if (len < 0) return null;
      pos = body + len + (len & 1);
    }
    return null;
  }

  /** a plain beep when comma's wav is missing on the phone: freq Hz for dur s, then silence up to period s */
  public static float[] beep(double freq, double dur, double period) {
    int n = (int) (period * SAMPLE_RATE), on = (int) (dur * SAMPLE_RATE);
    float[] s = new float[n];
    for (int i = 0; i < on && i < n; i++) {
      double env = Math.min(1.0, Math.min(i, on - i) / (0.005 * SAMPLE_RATE));
      s[i] = (float) (0.6 * env * Math.sin(2 * Math.PI * freq * i / SAMPLE_RATE));
    }
    return s;
  }

  private static int le16(byte[] b, int i) { return (b[i] & 0xff) | ((b[i + 1] & 0xff) << 8); }
  private static int le32(byte[] b, int i) { return le16(b, i) | (le16(b, i + 2) << 16); }
}
