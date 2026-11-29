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

  // lens distortion correction (warp != null): radial + tangential distortion is not separable by rows and columns, so
  // every output pixel gets its own source position: an index into a compact copy of the source rectangle that is read
  // (luma: rx0, ry0, rw x rh; chroma per plane: crx0, cry0, crw x crh) and two weights packed as (wx << 9) | wy, 0..256
  final float[] dist;  // LENS_DISTORTION k1, k2, k3, p1, p2 (null: none)
  final int[] wIdx, wWt, cIdx, cWt;
  final int rx0, ry0, rw, rh, crx0, cry0, crw, crh;
  final float maxShift;  // largest correction in road frame pixels
  // the same mapping for the GPU (GpuSplit): output px per source px, optical center in source luma px, rotated 180,
  // and the distortion model {per, L, T, pcx, pcy, nx, ny, k1, k2, k3, p1, p2} of make()'s warp (null: none)
  final float k, ocx, ocy;
  final boolean flip;
  float[] gl;
  // source pixels the road frame reads, for uploading only those to the GPU: {x, y, w, h} luma then chroma, 2 px of
  // margin (the GPU's bilinear rounding may touch the neighbour), clamped to the planes
  final int[] used;

  /** source position (continuous luma pixels of the second output) where the undistorted point (x, y) really is */
  interface Warp { void apply(float[] xy); }

  private Split(int srcW, int srcH, int outW, int outH, float srcFocal, float focal, float ocx, float ocy, boolean flip,
                float[] dist, Warp warp) {
    this.srcW = srcW; this.srcH = srcH; this.outW = outW; this.outH = outH; this.srcFocal = srcFocal; this.focal = focal;
    float k = focal / srcFocal;  // output pixels per source pixel
    this.k = k; this.ocx = ocx; this.ocy = ocy; this.flip = flip;
    int[][] x = map(outW, srcW, ocx, k, flip), y = map(outH, srcH, ocy, k, flip);
    int[][] cx = map(outW / 2, srcW / 2, ocx / 2, k, flip), cy = map(outH / 2, srcH / 2, ocy / 2, k, flip);
    xi = x[0]; xf = x[1]; yi = y[0]; yf = y[1]; cxi = cx[0]; cxf = cx[1]; cyi = cy[0]; cyf = cy[1];
    int[] r = range(xi), cr = range(cxi);
    range(yi);
    x0 = r[0]; x1 = r[1]; cx0 = cr[0]; cx1 = cr[1];
    this.dist = warp != null ? dist : null;
    if (warp == null) {
      wIdx = wWt = cIdx = cWt = null;
      rx0 = ry0 = rw = rh = crx0 = cry0 = crw = crh = 0;
      maxShift = 0;
      int[] ry = range(yi), cry = range(cyi);
      used = concat(pad(x0, ry[0], x1 - x0 + 1, ry[1] - ry[0] + 1, srcW, srcH),
                    pad(cx0, cry[0], cx1 - cx0 + 1, cry[1] - cry[0] + 1, srcW / 2, srcH / 2));
      return;
    }
    // luma: positions in source pixels; chroma: the same points in half-size planes
    float[][] lp = positions(outW, outH, ocx, ocy, k, flip, 1, warp), cp = positions(outW / 2, outH / 2, ocx, ocy, k, flip, 2, warp);
    int[] lr = rect(lp, srcW, srcH), crr = rect(cp, srcW / 2, srcH / 2);
    rx0 = lr[0]; ry0 = lr[1]; rw = lr[2]; rh = lr[3];
    crx0 = crr[0]; cry0 = crr[1]; crw = crr[2]; crh = crr[3];
    int[][] lt = tables(lp, srcW, srcH, lr), ct = tables(cp, srcW / 2, srcH / 2, crr);
    wIdx = lt[0]; wWt = lt[1]; cIdx = ct[0]; cWt = ct[1];
    maxShift = lp[2][0] * k;
    used = concat(pad(rx0, ry0, rw, rh, srcW, srcH), pad(crx0, cry0, crw, crh, srcW / 2, srcH / 2));
  }

  /** {x, y, w, h} grown by 2 px on every side, inside a w x h plane */
  private static int[] pad(int x, int y, int w, int h, int pw, int ph) {
    int x0 = Math.max(0, x - 2), y0 = Math.max(0, y - 2), x1 = Math.min(pw, x + w + 2), y1 = Math.min(ph, y + h + 2);
    return new int[] {x0, y0, x1 - x0, y1 - y0};
  }

  private static int[] concat(int[] a, int[] b) {
    int[] r = java.util.Arrays.copyOf(a, a.length + b.length);
    System.arraycopy(b, 0, r, a.length, b.length);
    return r;
  }

  /**
   * where output pixel (i, j) samples the source, in that plane's continuous pixels (sub = 1 luma, 2 chroma), as
   * {xs, ys, {largest shift}}; NaN outside the source image
   */
  private static float[][] positions(int w, int h, float ocx, float ocy, float k, boolean flip, int sub, Warp warp) {
    float[] xs = new float[w * h], ys = new float[w * h], xy = new float[2];
    float shift = 0;
    for (int j = 0; j < h; j++) {
      for (int i = 0; i < w; i++) {
        float u = (i + 0.5f - w / 2f) * sub / k, v = (j + 0.5f - h / 2f) * sub / k;  // in luma source pixels
        xy[0] = flip ? ocx - u : ocx + u; xy[1] = flip ? ocy - v : ocy + v;
        float ux = xy[0], uy = xy[1];
        warp.apply(xy);
        shift = Math.max(shift, (float) Math.hypot(xy[0] - ux, xy[1] - uy));
        xs[j * w + i] = xy[0] / sub; ys[j * w + i] = xy[1] / sub;
      }
    }
    return new float[][] {xs, ys, {shift}};
  }

  /** {x0, y0, width, height} of the source pixels the positions read (each blends pixel i, i+1 and row j, j+1) */
  private static int[] rect(float[][] p, int sw, int sh) {
    int xlo = Integer.MAX_VALUE, ylo = Integer.MAX_VALUE, xhi = -1, yhi = -1;
    for (int n = 0; n < p[0].length; n++) {
      int[] c = cell(p[0][n], p[1][n], sw, sh);
      if (c == null) continue;
      xlo = Math.min(xlo, c[0]); ylo = Math.min(ylo, c[1]); xhi = Math.max(xhi, c[0] + 1); yhi = Math.max(yhi, c[1] + 1);
    }
    if (xhi < 0) throw new IllegalStateException("road frame falls outside the camera image");
    return new int[] {xlo, ylo, xhi - xlo + 1, yhi - ylo + 1};
  }

  /** top-left pixel of the 2x2 blend and the weights of the right / lower pixels (0..256); null outside the image */
  private static int[] cell(float xs, float ys, int sw, int sh) {
    if (!(xs >= 0 && xs < sw && ys >= 0 && ys < sh)) return null;
    float px = Math.max(0f, Math.min(sw - 1f, xs - 0.5f)), py = Math.max(0f, Math.min(sh - 1f, ys - 0.5f));
    int ix = Math.min((int) px, sw - 2), iy = Math.min((int) py, sh - 2);
    return new int[] {ix, iy, Math.round((px - ix) * 256), Math.round((py - iy) * 256)};
  }

  private static int[][] tables(float[][] p, int sw, int sh, int[] r) {
    int n = p[0].length;
    int[] idx = new int[n], wt = new int[n];
    for (int q = 0; q < n; q++) {
      int[] c = cell(p[0][q], p[1][q], sw, sh);
      if (c == null) { idx[q] = -1; continue; }
      idx[q] = (c[1] - r[1]) * r[2] + (c[0] - r[0]);
      wt[q] = (c[2] << 9) | c[3];
    }
    return new int[][] {idx, wt};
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
                    boolean flip, boolean undistort) {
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
    float[] d = undistort ? c.get(CameraCharacteristics.LENS_DISTORTION) : null;
    Warp warp = null;
    if (d != null && d.length >= 5 && (d[0] != 0 || d[1] != 0 || d[2] != 0 || d[3] != 0 || d[4] != 0)) {
      // Camera2 LENS_DISTORTION: for a corrected (pinhole) point x_i, y_i the camera image has it at
      //   x_c = x_i (1 + k1 r^2 + k2 r^4 + k3 r^6) + 2 p1 x_i y_i + p2 (r^2 + 2 x_i^2), y_c likewise (p1 <-> p2)
      // with x, y relative to the optical center and scaled so the farther sensor edge is 1 (each axis on its own),
      // in the coordinates of the intrinsics (the pre-correction active array)
      Rect pre = c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
      if (pre == null) pre = act;
      float pcx = pre.left + in[1], pcy = pre.top + in[2];
      float nx = Math.max(in[1], pre.width() - in[1]), ny = Math.max(in[2], pre.height() - in[2]);
      final float k1 = d[0], k2 = d[1], k3 = d[2], p1 = d[3], p2 = d[4], L = bestL, T = bestT;
      warp = xy -> {
        float xi = ((xy[0] / per + L) - pcx) / nx, yi = ((xy[1] / per + T) - pcy) / ny;  // source px -> sensor -> normalized
        float r2 = xi * xi + yi * yi, rad = 1 + r2 * (k1 + r2 * (k2 + r2 * k3));
        float xc = xi * rad + 2 * p1 * xi * yi + p2 * (r2 + 2 * xi * xi);
        float yc = yi * rad + 2 * p2 * xi * yi + p1 * (r2 + 2 * yi * yi);
        xy[0] = (pcx + xc * nx - L) * per; xy[1] = (pcy + yc * ny - T) * per;
      };
    }
    Split sp = new Split(best.getWidth(), best.getHeight(), outW, outH, bestF, wantFocal, (cx - bestL) * per, (cy - bestT) * per, flip,
        d, warp);
    if (warp != null) {
      Rect pre = c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
      if (pre == null) pre = act;
      float pcx = pre.left + in[1], pcy = pre.top + in[2];
      sp.gl = new float[] {per, bestL, bestT, pcx, pcy, Math.max(in[1], pre.width() - in[1]), Math.max(in[2], pre.height() - in[2]),
                           d[0], d[1], d[2], d[3], d[4]};
    }
    return sp;
  }

  @Override public String toString() {
    return String.format("road frame cut from a %dx%d output (%.0f px focal there, columns %d..%d), scaled x%.2f (bilinear) to %dx%d, focal %.1f px",
        srcW, srcH, srcFocal, x0, x1, focal / srcFocal, outW, outH, focal)
        + (dist != null ? String.format(", lens distortion corrected (k1 %.4f k2 %.4f k3 %.4f p1 %.5f p2 %.5f, up to %.1f px at the edges)",
                                         dist[0], dist[1], dist[2], dist[3], dist[4], maxShift)
                        : ", no lens distortion correction");
  }
}
