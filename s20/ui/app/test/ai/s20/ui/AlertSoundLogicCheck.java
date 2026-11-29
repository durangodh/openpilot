package ai.s20.ui;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** s20/ui/test_alert_sound.py: AlertSoundLogic next to comma's soundd (args: sounds dir, sequence, output f32) */
public class AlertSoundLogicCheck {
  public static void main(String[] a) throws Exception {
    AlertSoundLogic L = new AlertSoundLogic();
    for (Map.Entry<String, Object[]> e : AlertSoundLogic.SOUNDS.entrySet()) {
      float[] s = AlertSoundLogic.parseWav(Files.readAllBytes(Paths.get(a[0], (String) e.getValue()[0])));
      if (s == null) throw new RuntimeException("bad wav " + e.getValue()[0]);
      L.setSound(e.getKey(), s);
    }
    L.setBaseVolume(0.8);
    List<String> lines = Files.readAllLines(Paths.get(a[1]));
    ByteBuffer bb = ByteBuffer.allocate(1 << 26).order(ByteOrder.LITTLE_ENDIAN);
    float[] f = new float[4096];
    for (String line : lines) {
      String[] p = line.trim().split("\\s+");
      for (int i = 0; i < Integer.parseInt(p[1]); i++) {
        L.updateAlert(p[0], 0);
        L.fill(f, 4096);
        for (float x : f) bb.putFloat(x);
      }
    }
    try (FileOutputStream o = new FileOutputStream(a[2])) { o.write(bb.array(), 0, bb.position()); }
    // critical: ramps 0.8 -> 1.0 in 4 s, switches to critical_max after 8 s, stops at the end of its loop
    AlertSoundLogic R = new AlertSoundLogic();
    for (Map.Entry<String, Object[]> e : AlertSoundLogic.SOUNDS.entrySet())
      R.setSound(e.getKey(), AlertSoundLogic.parseWav(Files.readAllBytes(Paths.get(a[0], (String) e.getValue()[0]))));
    R.setBaseVolume(0.8);
    R.updateAlert("warningImmediateSystem", 100.0);
    R.tick(100.0); check(Math.abs(R.currentVolume - 0.8) < 1e-9, "ramp start");
    R.tick(102.0); check(Math.abs(R.currentVolume - 0.9) < 1e-9, "ramp half");
    R.tick(105.0); check(Math.abs(R.currentVolume - 1.0) < 1e-9, "ramp full");
    R.tick(107.9); check(R.currentSound.equals("warningImmediateSystem"), "not max yet");
    R.tick(108.0); check(R.currentSound.equals("criticalMax"), "max sound after 8 s");
    R.fill(f, 4096);
    R.updateAlert("none", 109.0);
    for (int i = 0; i < 20; i++) R.fill(f, 4096);
    check(R.alert().equals("none"), "stops after its loop");
    R.tick(110.0); check(Math.abs(R.currentVolume - 0.8) < 1e-9, "back to the setting");
    check(AlertSoundLogic.parseWav("version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 97120\n".getBytes()) == null, "lfs pointer");
    check(AlertSoundLogic.allowed("warningImmediateSystem", false, true).equals("none"), "critical off");
    check(AlertSoundLogic.allowed("warningSoft", false, true).equals("none"), "soft critical off");
    check(AlertSoundLogic.allowed("warningImmediateUser", false, true).equals("none"), "user critical off");
    check(AlertSoundLogic.allowed("promptRepeat", false, true).equals("promptRepeat"), "prompts stay");
    check(AlertSoundLogic.allowed("engage", false, true).equals("engage"), "engage stays");
    check(AlertSoundLogic.allowed("warningImmediateSystem", true, true).equals("warningImmediateSystem"), "critical on");
    check(AlertSoundLogic.allowed("promptRepeat", true, false).equals("none"), "warning off");
    check(AlertSoundLogic.allowed("preAlert", true, false).equals("none"), "pre-alert off");
    check(AlertSoundLogic.allowed("promptDistracted", false, false).equals("none"), "distracted off");
    check(AlertSoundLogic.allowed("disengage", false, false).equals("disengage"), "disengage stays");
    check(AlertSoundLogic.allowed("refuse", false, false).equals("refuse"), "refuse stays");
    check(AlertSoundLogic.allowed("warningSoft", true, false).equals("warningSoft"), "critical independent");
    System.out.println("java checks ok");
  }
  static void check(boolean ok, String what) { if (!ok) throw new RuntimeException("FAIL " + what); }
}
