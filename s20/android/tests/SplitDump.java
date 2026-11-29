package s20cam;

import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;

/**
 * test_gpu_split.py: Split's CPU tables for a made-up camera (args: out file, srcW srcH outW outH k ocx ocy flip warp),
 * and the used source rectangles (Split.used, last), written as little-endian int32 arrays so the test can redo RingWriter.writeSplit / writeWarp and compare the shader.
 * Runs on a desktop JVM (only Split's constructor, no Android calls).
 */
public final class SplitDump {
  public static void main(String[] a) throws Exception {
    int sw = Integer.parseInt(a[1]), sh = Integer.parseInt(a[2]), ow = Integer.parseInt(a[3]), oh = Integer.parseInt(a[4]);
    float k = Float.parseFloat(a[5]), ocx = Float.parseFloat(a[6]), ocy = Float.parseFloat(a[7]);
    boolean flip = a[8].equals("1"), warpOn = a[9].equals("1");
    float[] g = new float[12];
    for (int i = 0; i < 12; i++) g[i] = Float.parseFloat(a[10 + i]);
    // the same formula as Split.make's warp, with the parameters Split.gl carries
    Split.Warp warp = !warpOn ? null : xy -> {
      float per = g[0], L = g[1], T = g[2], pcx = g[3], pcy = g[4], nx = g[5], ny = g[6];
      float k1 = g[7], k2 = g[8], k3 = g[9], p1 = g[10], p2 = g[11];
      float xi = ((xy[0] / per + L) - pcx) / nx, yi = ((xy[1] / per + T) - pcy) / ny;
      float r2 = xi * xi + yi * yi, rad = 1 + r2 * (k1 + r2 * (k2 + r2 * k3));
      float xc = xi * rad + 2 * p1 * xi * yi + p2 * (r2 + 2 * xi * xi);
      float yc = yi * rad + 2 * p2 * xi * yi + p1 * (r2 + 2 * yi * yi);
      xy[0] = (pcx + xc * nx - L) * per; xy[1] = (pcy + yc * ny - T) * per;
    };
    Constructor<Split> c = Split.class.getDeclaredConstructor(int.class, int.class, int.class, int.class, float.class, float.class,
        float.class, float.class, boolean.class, float[].class, Split.Warp.class);
    c.setAccessible(true);
    Split s = c.newInstance(sw, sh, ow, oh, 1000f, 1000f * k, ocx, ocy, flip, new float[] {g[7], g[8], g[9], g[10], g[11]}, warp);
    try (DataOutputStream o = new DataOutputStream(new FileOutputStream(a[0]))) {
      int[][] arrays = warpOn ? new int[][] {s.wIdx, s.wWt, s.cIdx, s.cWt,
                                             {s.rx0, s.ry0, s.rw, s.rh, s.crx0, s.cry0, s.crw, s.crh}, s.used}
                              : new int[][] {s.xi, s.xf, s.yi, s.yf, s.cxi, s.cxf, s.cyi, s.cyf, s.used};
      for (int[] arr : arrays) {
        o.writeInt(Integer.reverseBytes(arr.length));
        for (int v : arr) o.writeInt(Integer.reverseBytes(v));
      }
    }
  }
}
