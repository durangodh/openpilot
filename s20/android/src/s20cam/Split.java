package s20cam;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Size;

/**
 * Both comma frames from one camera (the S20 FE ultra-wide; it cannot stream together with the main camera).
 * The wide frame is the camera's own output (Plan, the ISP scales). The road frame needs a narrower view than the
 * shared crop region, so it is cut in software from a second, larger output of the same capture: the middle part,
 * scaled up to outW x outH so that its focal length is exactly wantFocal with the optical center in the middle.
 * Scaled bilinearly (smooth, like a real lens at that resolution; nearest-neighbour gave visible blocks at x2.8).
 */
final class Split {
  final int srcW, srcH, outW, outH;
  final float srcFocal, focal;
  // bilinear tables: source index i (pixels i and i+1 are blended, -1 = outside the image: black) and the weight of
  // pixel i+1 in 1/256; xi/xf for luma columns, yi/yf rows, cxi/cxf and cyi/cyf for the half-size chroma planes
  final int[] xi, xf, yi, yf, cxi, cxf, cyi, cyf;
  final int x0, x1, cx0, cx1;  // range of source columns read (luma, chroma), both ends included

  private Split(int srcW, int srcH, int outW, int outH, float srcFocal, float focal, float ocx, float ocy, boolean flip) {
    this.srcW = srcW; this.srcH = srcH; this.outW = outW; this.outH = outH; this.srcFocal = srcFocal; this.focal = focal;
    float k = focal / srcFocal;  // output pixels per source pixel
    int[][] x = map(outW, srcW, ocx, k, flip), y = map(outH, srcH, ocy, k, flip);
    int[][] cx = map(outW / 2, srcW / 2, ocx / 2, k, flip), cy = map(outH / 2, srcH / 2, ocy / 2, k, flip);
    xi = x[0]; xf = x[1]; yi = y[0]; yf = y[1]; cxi = cx[0]; cxf = cx[1]; cyi = cy[0]; cyf = cy[1];
    int[] r = range(xi), cr = range(cxi);
    range(yi);
    x0 = r[0]; x1 = r[1]; cx0 = cr[0]; cx1 = cr[1];
  }

  /** out pixel i -> source position; the source optical center lands in the middle; rotated 180 when flip */
  private static int[][] map(int out, int src, float oc, float k, boolean flip) {
    int[] idx = new int[out], fr = new int[out];
    for (int i = 0; i < out; i++) {
      float u = (i + 0.5f - out / 2f) / k;
      float s = flip ? oc - u : oc + u;  // in source pixels, pixel j covers [j, j+1)
      if (s < 0 || s >= src) { idx[i] = -1; continue; }
      float p = s - 0.5f;  // between pixel centers
      if (p <= 0) { idx[i] = 0; fr[i] = 0; }
      else if (p >= src - 1) { idx[i] = src - 2; fr[i] = 256; }
      else { int j = (int) p; idx[i] = j; fr[i] = Math.round((p - j) * 256); }
    }
    return new int[][] {idx, fr};
  }

  private static int[] range(int[] m) {
    int lo = Integer.MAX_VALUE, hi = -1;
    for (int v : m) if (v >= 0) { lo = Math.min(lo, v); hi = Math.max(hi, v + 1); }
    if (hi < 0) throw new IllegalStateException("road frame falls outside the camera image");
    return new int[] {lo, hi};
  }

  /**
   * wide: the plan of the camera's own (wide) output, whose crop region the second output shares. The second output
   * is the smallest YUV size that runs at fps and gives at least minSrcFocal px in the road frame's middle (the model
   * looks at the road frame at about 910 px), or the sharpest one there is.
   */
  static Split make(Plan wide, CameraCharacteristics c, int outW, int outH, float wantFocal, float minSrcFocal, int fps,
                    boolean flip) {
    Rect act = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
    float[] in = Plan.intrinsics(c);
    float fx = in[0], cx = act.left + in[1], cy = act.top + in[2];  // sensor coordinates, like the crop region
    Rect crop = wide.crop;
    float ca = crop.width() / (float) crop.height();
    StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    Size best = null; float bestF = 0, bestL = 0, bestT = 0, bestW = 0;
    boolean bestOk = false;
    for (Size s : map.getOutputSizes(ImageFormat.YUV_420_888)) {
      if (s.getWidth() % 2 != 0 || s.getHeight() % 2 != 0) continue;
      long ns = map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, s);
      if (ns > 0 && ns > 1_000_000_000L / fps) continue;
      // an output whose aspect ratio differs from the crop region gets the middle of it (Camera2 rule)
      float sa = s.getWidth() / (float) s.getHeight();
      float rw = sa > ca ? crop.width() : crop.height() * sa, rh = sa > ca ? crop.width() / sa : crop.height();
      float rl = crop.left + (crop.width() - rw) / 2, rt = crop.top + (crop.height() - rh) / 2;
      float f = fx * s.getWidth() / rw;
      boolean ok = f >= minSrcFocal;
      long area = (long) s.getWidth() * s.getHeight();
      boolean better = best == null || (ok && !bestOk) || (ok ? area < (long) best.getWidth() * best.getHeight() : !bestOk && f > bestF);
      if (better) { best = s; bestF = f; bestL = rl; bestT = rt; bestW = rw; bestOk = ok; }
    }
    if (best == null) throw new IllegalStateException("camera " + wide.id + ": no YUV size at " + fps + " fps for the road frame");
    float per = best.getWidth() / bestW;  // source pixels per sensor pixel
    return new Split(best.getWidth(), best.getHeight(), outW, outH, bestF, wantFocal, (cx - bestL) * per, (cy - bestT) * per, flip);
  }

  @Override public String toString() {
    return String.format("road frame cut from a %dx%d output (%.0f px focal there, columns %d..%d), scaled x%.2f (bilinear) to %dx%d, focal %.1f px",
        srcW, srcH, srcFocal, x0, x1, focal / srcFocal, outW, outH, focal);
  }
}
