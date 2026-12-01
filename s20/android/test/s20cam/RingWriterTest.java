package s20cam;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

/**
 * Host test (s20/android/test_java.sh): the fast frame copy (RingWriter.copyFast, straight memory copies) writes the
 * same ring bytes and luma as the per-pixel copy (copyLoop), for NV12- and NV21-backed camera planes like
 * ImageReader's (one interleaved chroma buffer, U and V one byte apart), with a cut and row padding.
 */
public class RingWriterTest {
  static int fails = 0;

  public static void main(String[] a) throws Exception {
    for (boolean nv12 : new boolean[]{true, false})
      for (int[] c : new int[][]{{1920, 1440, 1920, 1208, 0, 116, 4, 0}, {1928, 1208, 1928, 1208, 0, 0, 0, 0}, {1440, 1080, 1440, 1080, 0, 0, 244, 64}})
        check(nv12, c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7]);
    System.out.println(fails == 0 ? "OK" : fails + " FAILED");
    System.exit(fails == 0 ? 0 : 1);
  }

  static void check(boolean nv12, int imgW, int imgH, int capW, int capH, int cutX, int cutY, int offX, int offY) throws Exception {
    Random rnd = new Random(imgW * 31 + (nv12 ? 1 : 0));
    int stride = imgW + 64, cw = imgW / 2, ch = imgH / 2;
    ByteBuffer y = ByteBuffer.allocateDirect(stride * imgH);
    byte[] yb = new byte[y.capacity()]; rnd.nextBytes(yb); y.put(yb).clear();
    int planeLen = stride * (ch - 1) + 2 * cw - 1;  // as ImageReader: the last row ends at its last sample
    ByteBuffer uv = ByteBuffer.allocateDirect(planeLen + 1);
    byte[] ub = new byte[uv.capacity()]; rnd.nextBytes(ub); uv.put(ub).clear();
    ByteBuffer firstPlane = uv.duplicate().position(0).limit(planeLen).slice();
    ByteBuffer secondPlane = uv.duplicate().position(1).limit(planeLen + 1).slice();
    ByteBuffer u = nv12 ? firstPlane : secondPlane, v = nv12 ? secondPlane : firstPlane;
    File fa = File.createTempFile("ringA", ".ring"), fb = File.createTempFile("ringB", ".ring");
    RingWriter wa = new RingWriter(fa.getPath(), 1928, 1208, capW, capH, offX, offY, 2648f, false, true).cut(cutX, cutY);
    RingWriter wb = new RingWriter(fb.getPath(), 1928, 1208, capW, capH, offX, offY, 2648f, false, true).cut(cutX, cutY);
    long t0 = System.nanoTime();
    int la = wa.copyFast(y, stride, 1, u, stride, 2, v, stride, 2, RingWriter.HEADER);
    long t1 = System.nanoTime();
    int lb = wb.copyLoop(y, stride, 1, u, stride, 2, v, stride, 2, RingWriter.HEADER);
    long t2 = System.nanoTime();
    byte[] ra = Files.readAllBytes(fa.toPath()), rb = Files.readAllBytes(fb.toPath());
    boolean same = Arrays.equals(ra, rb) && la == lb && la >= 0;
    String name = (nv12 ? "nv12" : "nv21") + " " + imgW + "x" + imgH + " cut " + capW + "x" + capH + " at " + cutX + "," + cutY;
    System.out.printf("%s %s: luma %d/%d, fast %.1f ms, loop %.1f ms, %s%n", same ? "ok  " : "FAIL", name, la, lb,
                      (t1 - t0) / 1e6, (t2 - t1) / 1e6, wa.copyStats());
    if (!same) {
      fails++;
      for (int i = 0; i < ra.length; i++) if (ra[i] != rb[i]) { System.out.println("  first difference at byte " + i); break; }
    }
    fa.delete(); fb.delete();
  }
}
