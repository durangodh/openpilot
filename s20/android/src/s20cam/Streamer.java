package s20cam;

import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;

import java.util.List;
import java.util.concurrent.Executor;

final class Streamer {
  static final class Spec {
    final Plan plan; final String file; final boolean flip, required;
    final Split split; final String splitFile;  // optional: the road frame from a second output of this camera
    Spec(Plan plan, String file, boolean flip, boolean required) { this(plan, file, flip, required, null, null); }
    Spec(Plan plan, String file, boolean flip, boolean required, Split split, String splitFile) {
      this.plan = plan; this.file = file; this.flip = flip; this.required = required;
      this.split = split; this.splitFile = splitFile;
    }
  }

  private final CameraManager cm;
  private final List<Spec> specs;
  private final int fps;
  private final int pickFps;  // >0: write only the frames on this rate's grid (Picker)
  private boolean pickRoadOnly;  // pick only the road camera's frames (the required spec); the others write every frame
  private boolean pickPair;      // two cameras: the road frames on the 20 Hz grid, the wide frame closest to each of them
  private Picker roadPicker;     // the road camera's picker (made first: the road spec comes first), for PairPicker
  private final boolean ctrlOff;  // CONTROL_MODE_OFF: some HALs only honour SENSOR_FRAME_DURATION with all 3A off
  private final boolean manualTemplate;  // TEMPLATE_MANUAL instead of TEMPLATE_RECORD
  private final Range<Integer> aeRange;  // also send this AE fps range with manual exposure (HAL may clamp to it)
  private final Handler handler;
  private final Executor executor;

  Streamer(CameraManager cm, List<Spec> specs, int fps, int pickFps, boolean ctrlOff, boolean manualTemplate, Range<Integer> aeRange) {
    this.pickFps = pickFps;
    this.ctrlOff = ctrlOff;
    this.manualTemplate = manualTemplate;
    this.aeRange = aeRange;
    this.cm = cm;
    this.specs = specs;
    this.fps = fps;
    HandlerThread t = new HandlerThread("s20cam");
    t.start();
    handler = new Handler(t.getLooper());
    executor = handler::post;
  }

  /** two cameras: only the road frames are picked here, every wide frame is kept so s20camerad can pair the closest */
  Streamer pickRoadOnly() { pickRoadOnly = true; return this; }

  /** two cameras like comma's: one road and one wide frame per 50 ms, the wide one closest in time (PairPicker) */
  Streamer pickPair() { pickPair = true; return this; }

  void start() throws Exception {
    for (Spec s : specs) {
      try { open(s); } catch (Exception e) { problem(s, "open", e); }
    }
  }

  /** One camera: ImageReader -> ring, capture session, and (when needed) our own exposure loop at a fixed frame time. */
  private final class Cam {
    final Spec s; final Plan pl; final CameraCharacteristics ch; final RingWriter ring; final ImageReader reader;
    RingWriter ring2; ImageReader reader2;  // Spec.split: the road frame, written on its own thread
    final Picker picker;  // null: every frame is written (unless pair)
    final PairPicker pair;  // the wide camera of a pair: only the frame closest to each taken road frame
    CameraCaptureSession session; CaptureRequest.Builder rb;
    Exposure ae;  // null: the camera's AE runs at an exact [fps, fps] range
    long t0 = System.nanoTime(), n0 = 0, m0 = 0;
    volatile long lastFrameDuration, lastExposure;  // as reported by the HAL
    String focusWant = "";                            // the focus file's text the request was set from
    volatile float lastFocus = -1;                    // lens focus distance the HAL reports (diopters, 1/m)

    Cam(Spec s) throws Exception {
      this.s = s; this.pl = s.plan; this.ch = Cam.this.chars();
      picker = pickFps > 0 && (!(pickRoadOnly || pickPair) || s.required) ? new Picker(pickFps) : null;
      if (s.required && picker != null) roadPicker = picker;
      pair = pickPair && !s.required && roadPicker != null ? new PairPicker(roadPicker) : null;
      // the wide ring of a pair is not marked picked: s20camerad still pairs each road frame with the closest wide one
      ring = new RingWriter(s.file, pl.outW, pl.outH, pl.cutW, pl.cutH, pl.offX, pl.offY, pl.focal, s.flip, picker != null)
          .cut(pl.cutX, pl.cutY);
      reader = ImageReader.newInstance(pl.capW, pl.capH, ImageFormat.YUV_420_888, 4);
      reader.setOnImageAvailableListener(r -> {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        int luma;
        try {
          if (picker != null && !picker.take(img.getTimestamp())) return;
          if (pair != null && !pair.take(img.getTimestamp())) return;
          luma = ring.write(img);
        } finally { img.close(); }
        // the request builder belongs to the camera thread (focus poller, setup): the new exposure is sent from there
        if (ae != null && ae.update(luma)) handler.post(this::repeat);
        long now = System.nanoTime();
        if (now - t0 > 5_000_000_000L) {
          Log.i("camera " + pl.id + ": " + String.format("%.1f fps written" + (picker != null ? " (of 30, picked for the model)" : pair != null ? " (of 30, closest to the road frames)" : "") + ", luma %d", (ring.frames() - n0) * 1e9 / (now - t0), luma)
              + ", " + ring.copyStats()
              + (ae != null ? ", " + ae : "")
              + String.format(", HAL frame %.1f ms exp %.2f ms", lastFrameDuration / 1e6, lastExposure / 1e6)
              + (lastFocus > 0 ? String.format(", focus %.3f diopters (%.1f m)", lastFocus, 1 / lastFocus) : lastFocus == 0 ? ", focus infinity" : "")
              + (ring2 != null ? String.format(", road frame %.1f fps (%s)", (ring2.frames() - m0) * 1e9 / (now - t0), ring2.mode()) : ""));
          t0 = now; n0 = ring.frames(); m0 = ring2 != null ? ring2.frames() : 0;
        }
      }, readerHandler());
      if (s.split != null) {
        ring2 = RingWriter.split(s.splitFile, s.split, picker != null);
        reader2 = ImageReader.newInstance(s.split.srcW, s.split.srcH, ImageFormat.YUV_420_888, 4);
        HandlerThread t2 = new HandlerThread("s20cam-road");
        t2.start();
        reader2.setOnImageAvailableListener(r -> {
          Image img = r.acquireLatestImage();
          if (img == null) return;
          try { if (picker == null || picker.take(img.getTimestamp())) ring2.write(img); } finally { img.close(); }
        }, new Handler(t2.getLooper()));
      }
    }

    private CameraCharacteristics chars() throws Exception { return s20cam.Cam.chars(cm, s.plan.id); }

    /**
     * each camera's frames are copied on its own thread: with two cameras on one thread, a road frame waited while the
     * wide one was copied (both cameras' copies now run side by side on two cores)
     */
    private Handler readerHandler() {
      HandlerThread t = new HandlerThread("s20cam-" + pl.id);
      t.start();
      return new Handler(t.getLooper());
    }

    void repeat() {
      try {
        if (ae != null) ae.apply(rb);
        session.setRepeatingRequest(rb.build(), new CameraCaptureSession.CaptureCallback() {
          @Override public void onCaptureCompleted(CameraCaptureSession ss, CaptureRequest req, android.hardware.camera2.TotalCaptureResult r) {
            Long fd = r.get(android.hardware.camera2.CaptureResult.SENSOR_FRAME_DURATION);
            Long ex = r.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME);
            if (fd != null) lastFrameDuration = fd;
            if (ex != null) lastExposure = ex;
            Float fo = r.get(android.hardware.camera2.CaptureResult.LENS_FOCUS_DISTANCE);
            if (fo != null) lastFocus = fo;
          }
        }, handler);
      } catch (Exception e) { problem(s, "repeating request", e); }
    }
  }

  private void open(Spec s) throws Exception {
    Cam c = new Cam(s);
    s20cam.Cam.open(cm, c.pl.id, executor, new CameraDevice.StateCallback() {
      @Override public void onOpened(CameraDevice dev) {
        try {
          c.rb = dev.createCaptureRequest(manualTemplate ? CameraDevice.TEMPLATE_MANUAL : CameraDevice.TEMPLATE_RECORD);
          c.rb.addTarget(c.reader.getSurface());
          List<OutputConfiguration> outs = new java.util.ArrayList<>();
          outs.add(new OutputConfiguration(c.reader.getSurface()));
          if (c.reader2 != null) { c.rb.addTarget(c.reader2.getSurface()); outs.add(new OutputConfiguration(c.reader2.getSurface())); }
          setup(c);
          c.rb.set(CaptureRequest.SCALER_CROP_REGION, c.pl.crop);
          SessionConfiguration sc = new SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, executor,
              new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession session) {
                  c.session = session;
                  c.repeat();
                  Log.i("streaming " + c.pl + (s.flip ? ", rotated 180" : "") + " -> " + s.file);
                  if (s.split != null) Log.i("streaming " + s.split + " -> " + s.splitFile);
                }
                @Override public void onConfigureFailed(CameraCaptureSession session) { problem(s, "configure", null); }
              });
          dev.createCaptureSession(sc);
        } catch (Exception e) { problem(s, "session", e); }
      }
      @Override public void onDisconnected(CameraDevice dev) { problem(s, "disconnected", null); dev.close(); }
      @Override public void onError(CameraDevice dev, int error) {
        problem(s, "error " + error + (error == ERROR_MAX_CAMERAS_IN_USE ? " (max cameras in use)" : ""), null);
        dev.close();
      }
    });
  }

  // focus. This HAL's focus distances are not real diopters (UNCALIBRATED: on the S20 FE main camera autofocus put a
  // scene 10+ m away at "1.43" and a TV 3 m away at "2.0"), so its "0 = infinity" is past the real infinity and
  // blurred, and its hyperfocal value was off too. Default: fixed at FAR_FOCUS (where autofocus puts far scenes, a
  // little towards near so 3 m stays sharp). focus.txt: "auto" (continuous autofocus), "<n>d" (that HAL value), "inf"
  static final float FAR_FOCUS = 1.55f;
  static final String FOCUS_FILE = "/data/s20pilot/share/focus.txt";

  private static String readFocus() {
    try { return new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(FOCUS_FILE))).trim(); }
    catch (Exception e) { return ""; }
  }

  private static void applyFocus(Cam c, String want) {
    CaptureRequest.Builder rb = c.rb;
    Float minFocus = c.ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
    Integer cal = c.ch.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION);
    String calName = cal == null ? "?" : cal == 0 ? "uncalibrated" : cal == 1 ? "approximate" : "calibrated";
    c.focusWant = want;
    if (want.equals("auto")) {
      rb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
      Log.i("camera " + c.pl.id + ": continuous autofocus (focus.txt), focus distances " + calName);
      return;
    }
    float d = FAR_FOCUS;
    if (want.equals("inf")) d = 0f;
    else if (want.endsWith("d")) { try { d = Float.parseFloat(want.substring(0, want.length() - 1)); } catch (Exception e) { d = FAR_FOCUS; } }
    d = Math.max(0f, Math.min(minFocus != null ? minFocus : 10f, d));
    rb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
    rb.set(CaptureRequest.LENS_FOCUS_DISTANCE, d);
    Log.i("camera " + c.pl.id + String.format(": focus fixed at %.2f (HAL units, %s; focus.txt: auto, <n>d or inf)", d, calName));
  }

  private void setup(Cam c) {
    CaptureRequest.Builder rb = c.rb;
    CameraCharacteristics ch = c.ch;
    // fixed geometry: no OIS, no stabilization, no distortion correction, focus at infinity when the lens allows it
    rb.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
    rb.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
    rb.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
    int[] dc = ch.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES);
    if (dc != null && dc.length > 0) rb.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CaptureRequest.DISTORTION_CORRECTION_MODE_OFF);
    Float minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
    if (minFocus != null && minFocus > 0) {
      applyFocus(c, readFocus());
      // live: the focus file (the app's setting S20CamFocus, mirrored by s20uid; or written over SSH) is read every
      // second and a change goes to the next repeating request
      handler.postDelayed(new Runnable() {
        @Override public void run() {
          String w = readFocus();
          if (!w.equals(c.focusWant) && c.session != null) { applyFocus(c, w); c.repeat(); }
          handler.postDelayed(this, 1000);
        }
      }, 1000);
    }
    Range<Integer>[] ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
    if (ranges != null) for (Range<Integer> r : ranges) {
      if (r.getLower() == fps && r.getUpper() == fps) {
        rb.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, r);
        Log.i("camera " + c.pl.id + ": camera AE at " + r);
        return;
      }
    }
    if (Exposure.supported(ch)) {
      // no exact range (S20 FE: 15, 24, 30 fixed): run the sensor at exactly 1/fps and do exposure ourselves
      c.ae = new Exposure(ch, 1_000_000_000L / fps);
      rb.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
      if (ctrlOff) rb.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_OFF);
      if (aeRange != null) rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, aeRange);
      Log.i("camera " + c.pl.id + ": manual exposure at " + fps + " fps" + (ctrlOff ? ", 3A off" : ""));
      return;
    }
    // last resort: the camera's AE with the closest range that contains fps
    Range<Integer> best = null;
    if (ranges != null) for (Range<Integer> r : ranges)
      if (r.contains(fps) && (best == null || r.getUpper() < best.getUpper())) best = r;
    rb.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
    if (best != null) rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, best);
    Log.w("camera " + c.pl.id + ": no exact " + fps + " fps and no manual sensor, camera AE at " + best);
  }

  private static void problem(Spec s, String what, Exception e) {
    Log.w("camera " + s.plan.id + ": FAIL " + what + (e != null ? ": " + e : ""));
    if (e != null) e.printStackTrace();
    if (s.required) System.exit(1);
    Log.w("camera " + s.plan.id + " is optional, continuing without it");
  }
}
