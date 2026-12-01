package s20cam;

import android.hardware.camera2.CameraManager;
import android.os.SystemClock;

import java.util.Map;

import s20cam.hal.HalCam;

/**
 * The road and wide cameras straight from the camera HAL (hal/HalCam.java), like comma's: one road and one wide frame
 * every 50 ms, the two requests sent together, so the HAL makes only the frames the model gets and each pair starts
 * within one sensor frame (33 ms) of each other. No camera service, no frame copies on this side: the chroot maps the
 * buffers (s20/camerad/s20camerad.py, hal mode). Placement in the comma-like frame comes from Plan, as for the
 * camera2 bridge.
 *
 *   halauto [road=0] [wide=2] [roadf=2648] [widef=567] [out=1928x1208]
 */
final class HalAuto {
  private HalAuto() {}
  static final String FOCUS_FILE = "/data/s20pilot/share/focus.txt";

  static HalCam.Geometry geometry(Plan p) {
    HalCam.Geometry g = new HalCam.Geometry();
    g.outW = p.outW; g.outH = p.outH;
    g.cutX = p.cutX; g.cutY = p.cutY; g.cutW = p.cutW; g.cutH = p.cutH;
    g.offX = p.offX; g.offY = p.offY;
    g.focal = p.focal;
    return g;
  }

  private static String readFocus() {
    try { return new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(FOCUS_FILE))).trim(); }
    catch (Exception e) { return ""; }
  }

  static void run(CameraManager cm, Map<String, String> o) throws Exception {
    String road = o.getOrDefault("road", "0"), wide = o.getOrDefault("wide", "2");
    String[] out = o.getOrDefault("out", "1928x1208").split("x");
    int ow = Integer.parseInt(out[0]), oh = Integer.parseInt(out[1]);
    Plan rp = Plan.make(road, Cam.chars(cm, road), ow, oh, Float.parseFloat(o.getOrDefault("roadf", "2648")));
    Plan wp = Plan.make(wide, Cam.chars(cm, wide), ow, oh, Float.parseFloat(o.getOrDefault("widef", "567")));
    Log.i("plan " + rp);
    Log.i("plan " + wp);
    HalCam r = new HalCam(road, rp.capW, rp.capH, geometry(rp));
    HalCam w = new HalCam(wide, wp.capW, wp.capH, geometry(wp));
    r.open();
    w.open();
    Log.i("streaming cameras " + road + " (road) and " + wide + " (wide) from the HAL, 20 requests a second each");
    long next = SystemClock.uptimeMillis(), tFocus = 0, tLog = SystemClock.uptimeMillis();
    try {
      while (true) {
        r.submitNext();
        w.submitNext();
        long now = SystemClock.uptimeMillis();
        if (now - tFocus > 1000) { r.setFocus(readFocus()); tFocus = now; }
        if (now - tLog > 10_000) { Log.i(r.stats()); Log.i(w.stats()); tLog = now; }
        next += 50;
        if (next < now - 100) next = now;  // fell behind (a slow call): start the grid again
        if (next > now) SystemClock.sleep(next - now);
      }
    } finally {
      r.close();
      w.close();
    }
  }
}
