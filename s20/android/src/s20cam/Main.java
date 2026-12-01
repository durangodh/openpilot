package s20cam;

import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Looper;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Camera bridge for the S20 FE port (stage 6). Runs on the Android side with app_process as the shell user:
 *
 *   list                                       print every camera: facing, focal length, sensor, intrinsics, YUV sizes
 *   auto [road=0] [wide=none|2] [dir=...] [fps=20] [flip=1] [dry]
 *                                              stream the road and wide cameras into ring files as comma-like frames
 *   dual [a=0] [b=2] [secs=4] [fps=20] [w=1920] diagnostic: can two cameras stream at once (Dual.java)
 *   halauto [road=0] [wide=2]                  road + wide straight from the camera HAL, 20 Hz pairs (HalAuto.java)
 *   hal [cam=0] [w=1920] [h=1440] [rate=20] [secs=0] one camera straight from the camera HAL, frames to the chroot
 *                                              as dma-bufs on @s20cam-hal-<cam> (hal/HalCam.java)
 *   dual phys=52 [secs=4]                      diagnostic: two lenses at once through a logical multi-camera
 *   auto road=2 wide=2 [srcf=900] [undistort=1] [gpu=1] both frames from the ultra-wide alone (road = its middle,
 *                                              scaled up, corrected for the lens distortion; on the GPU unless gpu=0)
 */
public final class Main {
  private Main() {}
  private static Sensors imu;  // held for the life of the process (GC would stop the sensor listeners)

  public static void main(String[] args) throws Exception {
    if (args.length > 0 && args[0].equals("hal")) {
      // hal [cam=0] [w=1920] [h=1440] [rate=20] [secs=0] ...: one camera straight from the camera HAL (hal/HalCam.java)
      java.util.Map<String, String> o = new java.util.HashMap<>();
      for (int i = 1; i < args.length; i++) { String[] kv = args[i].split("=", 2); o.put(kv[0], kv.length > 1 ? kv[1] : ""); }
      try {
        new s20cam.hal.HalCam(o).run();
      } catch (Throwable t) {
        Log.w("hal: " + t);
        t.printStackTrace();
        System.exit(1);
      }
      System.exit(0);
    }
    Workarounds.apply();
    Cam.disableLandscapeToPortrait();
    CameraManager cm = cameraManager();
    if (args.length == 0 || args[0].equals("list")) {
      list(cm);
      System.exit(0);
    } else if (args[0].equals("imu")) {
      // imu [dir=/data/s20pilot/share]: only the accelerometer and gyroscope
      String dir = args.length > 1 && args[1].startsWith("dir=") ? args[1].substring(4) : "/data/s20pilot/share";
      imu = new Sensors(dir + "/imu.ring");
      imu.start(10_000);
      Looper.loop();
    } else if (args[0].equals("dual")) {
      // dual [a=0] [b=2] [secs=4]: can two cameras stream at once? (diagnostic, Dual.java)
      java.util.Map<String, String> o = new java.util.HashMap<>();
      for (int i = 1; i < args.length; i++) { String[] kv = args[i].split("=", 2); o.put(kv[0], kv.length > 1 ? kv[1] : ""); }
      Dual.fixFps = Integer.parseInt(o.getOrDefault("fps", "0"));
      Dual.wantW = Integer.parseInt(o.getOrDefault("w", "640"));
      if (o.containsKey("phys")) Dual.runPhys(cm, o.get("phys"), Integer.parseInt(o.getOrDefault("secs", "4")));
      else Dual.run(cm, o.getOrDefault("a", "0"), o.getOrDefault("b", "2"), Integer.parseInt(o.getOrDefault("secs", "4")));
      System.exit(0);
    } else if (args[0].equals("halauto")) {
      // halauto [road=0] [wide=2]: both cameras straight from the camera HAL (HalAuto.java), frames as dma-bufs
      java.util.Map<String, String> o = new java.util.HashMap<>();
      for (int i = 1; i < args.length; i++) { String[] kv = args[i].split("=", 2); o.put(kv[0], kv.length > 1 ? kv[1] : ""); }
      HalAuto.run(cm, o);
      System.exit(0);
    } else if (args[0].equals("auto")) {
      // auto [road=0] [wide=2|none] [dir=/data/s20pilot/share] [fps=20] [flip=0|1] [out=1928x1208] [roadf=2648] [widef=567]
      // defaults make the frames match openpilot's comma 3 camera config (AR0231/OX03C10: 2648 px road, 567 px wide)
      java.util.Map<String, String> o = new java.util.HashMap<>();
      for (int i = 1; i < args.length; i++) { String[] kv = args[i].split("=", 2); o.put(kv[0], kv.length > 1 ? kv[1] : ""); }
      String[] out = o.getOrDefault("out", "1928x1208").split("x");
      int ow = Integer.parseInt(out[0]), oh = Integer.parseInt(out[1]);
      String dir = o.getOrDefault("dir", "/data/s20pilot/share");
      boolean flip = o.getOrDefault("flip", "0").equals("1");
      List<Streamer.Spec> specs = new ArrayList<>();
      // the S20 FE cannot open the ultra-wide (2) while the main camera (0) is open: wide is off unless asked for.
      // road=2 wide=2: both frames from the ultra-wide alone (wide straight from the camera, road cut from the middle)
      String road = o.getOrDefault("road", "0"), wide = o.getOrDefault("wide", "none");
      float roadf = Float.parseFloat(o.getOrDefault("roadf", "2648")), widef = Float.parseFloat(o.getOrDefault("widef", "567"));
      int fps = Integer.parseInt(o.getOrDefault("fps", "20"));
      // gpu=1 (default): the road frame cut from the ultra-wide is made on the GPU (GpuSplit); 0: on the CPU as before
      RingWriter.useGpu = !o.getOrDefault("gpu", "1").equals("0");
      if (wide.equals(road)) {
        CameraCharacteristics ch = Cam.chars(cm, wide);
        Plan wp = Plan.make(wide, ch, ow, oh, widef);
        // srcf: least focal length (px) the road frame's middle is cut at; the model sees the road frame at ~910 px
        // undistort=1 (default): the road frame is corrected for the lens distortion the camera reports (LENS_DISTORTION);
        // the wide frame is not (the comma 3 wide camera is a distorted lens too and the model learned it that way)
        Split sp = Split.make(wp, ch, ow, oh, roadf, Float.parseFloat(o.getOrDefault("srcf", "900")), Math.max(fps, 30), flip,
                              !o.getOrDefault("undistort", "1").equals("0"));
        specs.add(new Streamer.Spec(wp, dir + "/wide.ring", flip, true, sp, dir + "/road.ring"));
        Log.i("plan " + sp);
      } else {
        specs.add(new Streamer.Spec(Plan.make(road, Cam.chars(cm, road), ow, oh, roadf), dir + "/road.ring", flip, true));
        if (!wide.equals("none"))
          specs.add(new Streamer.Spec(Plan.make(wide, Cam.chars(cm, wide), ow, oh, widef), dir + "/wide.ring", flip, false));
      }
      for (Streamer.Spec sp : specs) Log.i("plan " + sp.plan);
      if (o.containsKey("dry")) System.exit(0);
      if (!o.getOrDefault("imu", "1").equals("0")) { imu = new Sensors(dir + "/imu.ring"); imu.start(10_000); }  // 100 Hz
      android.util.Range<Integer> aeRange = null;
      if (o.containsKey("aerange")) {  // e.g. aerange=7-30
        String[] r = o.get("aerange").split("-");
        aeRange = new android.util.Range<>(Integer.parseInt(r[0]), Integer.parseInt(r[1]));
      }
      // pick=20 (default): only the frames the model gets are written (the S20 FE runs at 30); pick=0 writes all;
      // pick=road (two cameras): the road frames at 20 Hz, every wide frame (s20camerad pairs the closest by time);
      // pick=pair (two cameras, like comma's): the road frames at 20 Hz and the wide frame closest to each of them
      String pick = o.getOrDefault("pick", "20");
      boolean two = pick.equals("road") || pick.equals("pair");
      Streamer st = new Streamer(cm, specs, fps, two ? 20 : Integer.parseInt(pick),
                                 o.getOrDefault("ctrl", "auto").equals("off"), o.getOrDefault("tmpl", "record").equals("manual"), aeRange);
      if (pick.equals("road")) st.pickRoadOnly();
      if (pick.equals("pair")) st.pickPair();
      st.start();
      Looper.loop();
    } else {
      throw new IllegalArgumentException("unknown command " + args[0]);
    }
  }

  static CameraManager cameraManager() throws Exception {
    Constructor<CameraManager> ctor = CameraManager.class.getDeclaredConstructor(android.content.Context.class);
    ctor.setAccessible(true);
    return ctor.newInstance(FakeContext.get());
  }

  private static void list(CameraManager cm) throws Exception {
    String[] ids = cm.getCameraIdList();
    Log.i("camera ids: " + Arrays.toString(ids));
    try {
      Set<Set<String>> conc = cm.getConcurrentCameraIds();
      Log.i("concurrent camera sets: " + conc);
    } catch (Throwable t) { Log.i("concurrent camera sets: n/a (" + t + ")"); }
    List<String> all = new ArrayList<>(Arrays.asList(ids));
    // hidden cameras are often reachable by id without being listed: Samsung keeps logical multi-cameras (one camera
    // made of several lenses, e.g. main + ultra-wide streaming together) at ids like 20..23 or 50..61
    for (int i = 0; i < 100; i++) if (!all.contains(Integer.toString(i))) all.add(Integer.toString(i));
    int missing = 0;
    for (int k = 0; k < all.size(); k++) {
      String id = all.get(k);
      CameraCharacteristics c;
      try { c = Cam.chars(cm, id); } catch (Throwable t) { missing++; continue; }
      int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
      boolean logical = false;
      if (caps != null) for (int cap : caps) logical |= cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA;
      if (logical) {
        Log.i("=== camera " + id + " is a LOGICAL MULTI-CAMERA, physical ids " + c.getPhysicalCameraIds()
            + ", sync " + c.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE));
      }
      Integer facing = c.get(CameraCharacteristics.LENS_FACING);
      String f = facing == null ? "?" : facing == CameraCharacteristics.LENS_FACING_BACK ? "back"
               : facing == CameraCharacteristics.LENS_FACING_FRONT ? "front" : "external";
      Log.i("=== camera " + id + " (" + f + ")");
      Log.i("  focal lengths mm: " + Arrays.toString(c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)));
      SizeF phys = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
      Log.i("  sensor physical mm: " + phys);
      Log.i("  pixel array: " + c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
          + "  active: " + c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE));
      Log.i("  intrinsics [fx,fy,cx,cy,s]: " + Arrays.toString(c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)));
      Log.i("  distortion: " + Arrays.toString(c.get(CameraCharacteristics.LENS_DISTORTION)));
      Log.i("  pose translation: " + Arrays.toString(c.get(CameraCharacteristics.LENS_POSE_TRANSLATION))
          + "  rotation: " + Arrays.toString(c.get(CameraCharacteristics.LENS_POSE_ROTATION)));
      Log.i("  hw level: " + c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
          + "  timestamp source (0=unknown/monotonic 1=realtime/boottime): " + c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE));
      Log.i("  AF modes: " + Arrays.toString(c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES))
          + "  min focus dist: " + c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE));
      Log.i("  OIS modes: " + Arrays.toString(c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION))
          + "  distortion correction modes: " + Arrays.toString(c.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)));
      Range<Integer>[] fpsr = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
      Log.i("  fps ranges: " + Arrays.toString(fpsr));
      try {
        Set<String> physIds = c.getPhysicalCameraIds();
        if (!physIds.isEmpty()) {
          Log.i("  logical camera, physical ids: " + physIds);
          for (String p : physIds) if (!all.contains(p)) all.add(p);
        }
      } catch (Throwable t) { /* old API */ }
      StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
      if (map != null) {
        StringBuilder sb = new StringBuilder();
        Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
        if (sizes != null) for (Size s : sizes) {
          long ns = map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, s);
          sb.append(s).append(ns > 0 ? String.format("@%.0f ", 1e9 / ns) : " ");
        }
        Log.i("  YUV_420_888 sizes@maxfps: " + sb);
      }
    }
    Log.i("(ids 0..99 not available: " + missing + ")");
  }
}
