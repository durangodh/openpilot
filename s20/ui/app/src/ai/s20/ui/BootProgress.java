package ai.s20.ui;

import java.util.HashMap;
import java.util.Map;

/**
 * "openpilot booting N%" on the start screen, like the EON's spinner: how far openpilot's start really is, from the
 * stage marks the start writes to share/boot_marks ("name seconds-after-boot", s20/android/autostart.sh,
 * s20/launch_s20.sh, s20/ui/s20uid.py). Each stage is weighed by how long it took at the last boot (boot_marks.prev,
 * kept by autostart.sh), so the number moves evenly; it waits below the next stage until that stage is really reached
 * (never runs ahead), and 100 % is the first screen data (the start screen then goes away). A build is not in the
 * weights (it is shown with its own percent).
 */
public final class BootProgress {
  static final String[] STAGES = {"autostart_start", "launch_start", "camera_ready", "openpilot_launch", "s20uid_start",
                                  "ui_first_write"};
  static final double[] DEFAULT = {0, 1, 4, 6, 16, 26};  // s after autostart_start, before the first boot is measured
  static final double MIN_STEP = 0.5;

  /** the marks of the latest start in a boot_marks text (lines after the last autostart_start) */
  static Map<String, Double> parse(String text) {
    Map<String, Double> m = new HashMap<>();
    if (text == null) return m;
    for (String line : text.split("\n")) {
      String[] f = line.trim().split("\\s+");
      if (f.length < 2) continue;
      double t;
      try { t = Double.parseDouble(f[1]); } catch (NumberFormatException e) { continue; }
      if (f[0].equals("autostart_start")) m.clear();  // a restart: only the latest start counts
      if (!m.containsKey(f[0])) m.put(f[0], t);
    }
    return m;
  }

  /** expected seconds after autostart_start of every stage, from the last boot (its build taken out), else DEFAULT */
  static double[] expected(Map<String, Double> prev) {
    double[] e = DEFAULT.clone();
    Double t0 = prev.get(STAGES[0]);
    if (t0 != null) {
      Double bs = prev.get("build_start"), bd = prev.get("build_done");
      double build = bs != null && bd != null && bd > bs ? bd - bs : 0;
      for (int i = 1; i < STAGES.length; i++) {
        Double t = prev.get(STAGES[i]);
        if (t == null) continue;
        double off = t - t0;
        if (build > 0 && bs != null && t >= bd) off -= build;
        if (off > 0) e[i] = off;
      }
    }
    for (int i = 1; i < e.length; i++) e[i] = Math.max(e[i], e[i - 1] + MIN_STEP);
    return e;
  }

  /** 0..100 at time now (seconds after boot, CLOCK_BOOTTIME like the marks) */
  static int percent(Map<String, Double> cur, double[] e, double now) {
    if (!cur.containsKey(STAGES[0])) return 0;
    int k = 0;
    for (int i = 0; i < STAGES.length; i++) if (cur.containsKey(STAGES[i])) k = i;
    int last = STAGES.length - 1;
    if (k == last) return 100;
    double since = Math.max(0, now - cur.get(STAGES[k]));
    double pos = e[k] + Math.min(since, (e[k + 1] - e[k]) * 0.95);  // stays below the next stage until it is reached
    return (int) Math.max(0, Math.min(99, Math.floor(100 * pos / e[last])));
  }

  private final Map<String, Double> prev;
  private final double[] e;
  private int shown = 0;
  private Double start;  // autostart_start of the start on screen (a restart begins again from 0)

  BootProgress(String prevText) {
    prev = parse(prevText);
    e = expected(prev);
  }

  /** the number to show: never goes back while the same start is on screen */
  int update(String curText, double now) {
    Map<String, Double> cur = parse(curText);
    Double s = cur.get(STAGES[0]);
    if (s != null && !s.equals(start)) { start = s; shown = 0; }
    shown = Math.max(shown, percent(cur, e, now));
    return shown;
  }
}
