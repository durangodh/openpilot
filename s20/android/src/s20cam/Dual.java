package s20cam;

import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Surface;

import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Diagnostic: can two cameras stream at the same time? Opens camera a, then b (each with a small YUV stream), waits
 * and reports for each: opened / error code / evicted, and frames per second while the other one runs.
 *   dual [a=0] [b=2] [secs=4]
 * Error codes (CameraDevice.StateCallback): 1 in use, 2 max cameras in use, 3 disabled, 4 device, 5 service.
 */
final class Dual {
  private Dual() {}

  static final class One {
    final String id;
    volatile CameraDevice dev;
    volatile String state = "not opened";
    final AtomicInteger frames = new AtomicInteger();
    ImageReader reader;
    One(String id) { this.id = id; }
  }

  static int fixFps = 0;        // >0: ask both for exactly this frame rate (CONTROL_AE_TARGET_FPS_RANGE)
  static int wantW = 640;       // stream width asked for (closest YUV size)

  static void run(CameraManager cm, String a, String b, int secs) throws Exception {
    HandlerThread t = new HandlerThread("dual");
    t.start();
    Handler h = new Handler(t.getLooper());
    Executor ex = h::post;
    One[] cams = {new One(a), new One(b)};
    for (One c : cams) {
      open(cm, c, h, ex);
      for (int i = 0; i < 30 && c.dev == null && !c.state.startsWith("error"); i++) Thread.sleep(100);
      Log.i("camera " + c.id + ": " + c.state);
      if (c.dev != null) stream(cm, c, h);
      Thread.sleep(800);
      for (One o : cams) if (o != c && o.dev != null || o.state.startsWith("evicted")) Log.i("  camera " + o.id + " now: " + o.state);
    }
    for (One c : cams) c.frames.set(0);
    long t0 = System.nanoTime();
    Thread.sleep(secs * 1000L);
    double dt = (System.nanoTime() - t0) / 1e9;
    boolean both = true;
    for (One c : cams) {
      double fps = c.frames.get() / dt;
      both &= fps > 5;
      Log.i(String.format("RESULT camera %s: %s, %.1f fps while both were asked for", c.id, c.state, fps));
    }
    Log.i(both ? "RESULT: BOTH CAMERAS STREAM AT ONCE" : "RESULT: not both at once");
    for (One c : cams) if (c.dev != null) c.dev.close();
  }

  /**
   * The other way to two lenses at once: a logical multi-camera (several lenses behind one camera id, e.g. Samsung's
   * hidden 52) streams each lens separately when every output names its physical camera. Opens id, adds one small YUV
   * output per physical lens and counts the frames of each.
   */
  static void runPhys(CameraManager cm, String id, int secs) throws Exception {
    CameraCharacteristics ch = Cam.chars(cm, id);
    java.util.Set<String> phys = ch.getPhysicalCameraIds();
    int[] caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
    boolean logical = false;
    for (int c : caps) logical |= c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA;
    Log.i("camera " + id + ": logical multi-camera " + logical + ", physical ids " + phys + ", focal "
          + java.util.Arrays.toString(ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)));
    for (String p : phys) {
      try {
        CameraCharacteristics pc = Cam.chars(cm, p);
        Log.i("  physical " + p + ": focal " + java.util.Arrays.toString(pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS))
              + ", intrinsics " + java.util.Arrays.toString(pc.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)));
      } catch (Throwable t) { Log.i("  physical " + p + ": " + t); }
    }
    if (phys.isEmpty()) { Log.i("RESULT camera " + id + ": no physical lenses behind it"); return; }
    HandlerThread t = new HandlerThread("phys");
    t.start();
    Handler h = new Handler(t.getLooper());
    One c = new One(id);
    open(cm, c, h, h::post);
    for (int i = 0; i < 30 && c.dev == null && !c.state.startsWith("error"); i++) Thread.sleep(100);
    Log.i("camera " + id + ": " + c.state);
    if (c.dev == null) return;
    java.util.List<android.hardware.camera2.params.OutputConfiguration> outs = new java.util.ArrayList<>();
    java.util.Map<String, AtomicInteger> frames = new java.util.LinkedHashMap<>();
    java.util.List<Surface> surfaces = new java.util.ArrayList<>();
    for (String p : phys) {
      Size best = null;
      try {
        StreamConfigurationMap map = Cam.chars(cm, p).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        for (Size s : map.getOutputSizes(ImageFormat.YUV_420_888))
          if (best == null || Math.abs(s.getWidth() - 640) < Math.abs(best.getWidth() - 640)) best = s;
      } catch (Throwable e) { best = new Size(640, 480); }
      AtomicInteger n = new AtomicInteger();
      frames.put(p, n);
      ImageReader r = ImageReader.newInstance(best.getWidth(), best.getHeight(), ImageFormat.YUV_420_888, 4);
      r.setOnImageAvailableListener(rr -> { Image im = rr.acquireLatestImage(); if (im != null) { n.incrementAndGet(); im.close(); } }, h);
      android.hardware.camera2.params.OutputConfiguration oc = new android.hardware.camera2.params.OutputConfiguration(r.getSurface());
      oc.setPhysicalCameraId(p);
      outs.add(oc);
      surfaces.add(r.getSurface());
      Log.i("  output for physical " + p + ": " + best);
    }
    try {
      c.dev.createCaptureSessionByOutputConfigurations(outs, new CameraCaptureSession.StateCallback() {
        @Override public void onConfigured(CameraCaptureSession sess) {
          try {
            CaptureRequest.Builder rb = c.dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            for (Surface s : surfaces) rb.addTarget(s);
            sess.setRepeatingRequest(rb.build(), null, h);
            c.state = "streaming all physical outputs";
          } catch (Exception e) { c.state = "request failed: " + e; }
        }
        @Override public void onConfigureFailed(CameraCaptureSession sess) { c.state = "session with physical outputs refused"; }
      }, h);
    } catch (Throwable e) { c.state = "session failed: " + e; }
    for (int i = 0; i < 30 && !c.state.startsWith("streaming") && !c.state.contains("refused") && !c.state.contains("failed"); i++) Thread.sleep(100);
    Log.i("camera " + id + ": " + c.state);
    for (AtomicInteger n : frames.values()) n.set(0);
    long t0 = System.nanoTime();
    Thread.sleep(secs * 1000L);
    double dt = (System.nanoTime() - t0) / 1e9;
    int ok = 0;
    for (java.util.Map.Entry<String, AtomicInteger> e : frames.entrySet()) {
      double fps = e.getValue().get() / dt;
      if (fps > 5) ok++;
      Log.i(String.format("RESULT physical %s: %.1f fps", e.getKey(), fps));
    }
    Log.i(ok >= 2 ? "RESULT: TWO LENSES STREAM AT ONCE through camera " + id : "RESULT: not two lenses at once through camera " + id);
    c.dev.close();
  }

  private static void open(CameraManager cm, One c, Handler h, Executor ex) throws Exception {
    Cam.open(cm, c.id, ex, new CameraDevice.StateCallback() {
      @Override public void onOpened(CameraDevice d) { c.dev = d; c.state = "opened"; }
      @Override public void onDisconnected(CameraDevice d) { c.state = "evicted (disconnected)"; c.dev = null; d.close(); }
      @Override public void onError(CameraDevice d, int e) { c.state = "error " + e; c.dev = null; d.close(); }
    });
  }

  private static void stream(CameraManager cm, One c, Handler h) throws Exception {
    CameraCharacteristics ch = Cam.chars(cm, c.id);
    StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    Size best = null;
    for (Size s : map.getOutputSizes(ImageFormat.YUV_420_888))
      if (best == null || Math.abs(s.getWidth() - wantW) < Math.abs(best.getWidth() - wantW)) best = s;
    final Size size = best;
    c.reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 4);
    c.reader.setOnImageAvailableListener(r -> {
      Image im = r.acquireLatestImage();
      if (im != null) { c.frames.incrementAndGet(); im.close(); }
    }, h);
    Surface s = c.reader.getSurface();
    c.dev.createCaptureSession(Collections.singletonList(s), new CameraCaptureSession.StateCallback() {
      @Override public void onConfigured(CameraCaptureSession sess) {
        try {
          CaptureRequest.Builder rb = c.dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
          rb.addTarget(s);
          if (fixFps > 0) rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new android.util.Range<>(fixFps, fixFps));
          sess.setRepeatingRequest(rb.build(), null, h);
          c.state = "streaming " + size;
        } catch (Exception e) { c.state = "request failed: " + e; }
      }
      @Override public void onConfigureFailed(CameraCaptureSession sess) { c.state = "session failed"; }
    }, h);
    for (int i = 0; i < 30 && !c.state.startsWith("streaming") && c.dev != null; i++) Thread.sleep(100);
  }
}
