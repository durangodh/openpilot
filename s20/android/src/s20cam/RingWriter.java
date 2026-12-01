package s20cam;

import android.media.Image;
import android.os.SystemClock;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/**
 * Frame ring in a shared file, read by s20camerad in the Ubuntu chroot (s20/camerad/ring.py has the same layout).
 * Little endian. Header (4096 bytes):
 *   0 u32 magic 'S20C'   4 u32 version=1   8 u32 width   12 u32 height   16 u32 frame_size (NV12, w*h*3/2)
 *  20 u32 slots          24 u64 latest frame id (+1, 0 = none yet)
 *  32 f32 focal length of the frame (px)   36 u32 flags (bit0: rotated 180, bit1: already picked at 20 Hz)
 *  64 + 32*i  slot i: u64 seq (frame id + 1 when complete, 0 while writing)  u64 frame id
 *                     u64 sensor timestamp ns (Image.getTimestamp)  u64 written at ns (CLOCK_BOOTTIME)
 * Frames: NV12 (Y plane width*height, then interleaved U,V rows) at 4096 + i*frame_size.
 * The camera image (capW x capH) is placed at (offX, offY) inside the frame; the border stays black.
 */
final class RingWriter {
  static final int MAGIC = 0x43303253;  // "S20C"
  static final int SLOTS = 4;
  static final int HEADER = 4096;

  private final MappedByteBuffer buf;
  private final int width, height, frameSize, capW, capH, offX, offY;
  private int srcX, srcY;  // where the copied capW x capH part starts in the camera image (a larger capture is cut)
  private final boolean flip;
  private final byte[] row, urow, vrow;
  private long frameId = 0;
  private Split split;  // set: the frame is cut and scaled from the image (road frame from the ultra-wide)
  private byte[] src;
  private int[] ha, hb, ua, ub, va, vb;  // writeSplit: two horizontally scaled source rows per plane
  private byte[] wy, wu, wv;  // writeWarp: compact copies of the source rectangle per plane
  static boolean useGpu = true;  // Main: gpu=0 keeps the road frame on the CPU
  private GpuSplit gpu;          // the road frame on the GPU (made on the writing thread at its first frame)
  private boolean gpuFailed;
  private long cpuNs, cpuN;      // CPU path time, for the log
  private long copyNs, copyN;    // write() time, for the log (copyStats)
  private long yNs;              // of that, the Y plane (copyFast)
  private String layout = "-";   // how the last frame was copied
  private java.nio.LongBuffer rowLongs;  // row as 64-bit words (swapPairs)
  private static java.lang.reflect.Field addressField;
  private static boolean addressWarned;

  /** the road frame cut from a larger output of the camera (Split); rotation is in the lookup tables */
  static RingWriter split(String path, Split sp, boolean picked) throws Exception {
    RingWriter w = new RingWriter(path, sp.outW, sp.outH, sp.outW, sp.outH, 0, 0, sp.focal, false, picked);
    w.split = sp;
    return w;
  }

  /** picked: only the frames the model gets (Picker) are written; s20camerad then sends every one */
  RingWriter(String path, int width, int height, int capW, int capH, int offX, int offY, float focal, boolean flip,
             boolean picked) throws Exception {
    this.width = width; this.height = height; this.capW = capW; this.capH = capH;
    this.flip = flip;
    // rotated 180 degrees: the image also moves to the mirrored position in the frame
    this.offX = (flip ? width - offX - capW : offX) & ~1;
    this.offY = (flip ? height - offY - capH : offY) & ~1;
    if (this.offX < 0 || this.offY < 0 || this.offX + capW > width || this.offY + capH > height)
      throw new IllegalArgumentException("capture " + capW + "x" + capH + " at " + offX + "," + offY + " does not fit " + width + "x" + height);
    this.frameSize = width * height * 3 / 2;
    this.row = new byte[capW];
    this.urow = new byte[2 * capW];
    this.vrow = new byte[2 * capW];
    File f = new File(path);
    RandomAccessFile raf = new RandomAccessFile(f, "rw");
    long size = HEADER + (long) SLOTS * frameSize;
    raf.setLength(size);
    buf = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, size);
    buf.order(ByteOrder.LITTLE_ENDIAN);
    buf.putInt(0, 0);
    for (int i = 0; i < SLOTS; i++) buf.putLong(64 + 32 * i, 0);
    // black frames: Y=16, U=V=128
    byte[] y = new byte[width * height], uv = new byte[width * height / 2];
    Arrays.fill(y, (byte) 16); Arrays.fill(uv, (byte) 128);
    for (int i = 0; i < SLOTS; i++) { put(HEADER + i * frameSize, y, y.length); put(HEADER + i * frameSize + y.length, uv, uv.length); }
    buf.putLong(24, 0);
    buf.putInt(4, 1);
    buf.putInt(8, width);
    buf.putInt(12, height);
    buf.putInt(16, frameSize);
    buf.putInt(20, SLOTS);
    buf.putFloat(32, focal);
    buf.putInt(36, (flip ? 1 : 0) | (picked ? 2 : 0));
    buf.putInt(0, MAGIC);
    f.setReadable(true, false);
  }

  long frames() { return frameId; }

  /** copy the capW x capH part of a larger camera image that starts at (x, y) (even) */
  RingWriter cut(int x, int y) { srcX = x & ~1; srcY = y & ~1; return this; }

  /** Writes the frame; returns its mean luma (0..255, sampled every 16 px) for the exposure loop. */
  int write(Image img) {
    if (split != null) {
      if (useGpu && !gpuFailed && writeGpu(img)) return 0;
      long t0 = System.nanoTime();
      int r = split.wIdx != null ? writeWarp(img) : writeSplit(img);
      cpuNs += System.nanoTime() - t0; cpuN++;
      return r;
    }
    long id = frameId++;
    int slot = (int) (id % SLOTS);
    int meta = 64 + 32 * slot;
    buf.putLong(meta, 0);  // writing
    int base = HEADER + slot * frameSize;
    Image.Plane[] p = img.getPlanes();
    long t0 = System.nanoTime();
    int luma = flip ? -1 : writeFast(p, base);
    if (luma < 0) luma = writeLoop(p, base);
    copyNs += System.nanoTime() - t0; copyN++;
    done(meta, id, img);
    return luma;
  }

  /**
   * The frame as straight memory copies (no per-pixel Java): Y rows camera buffer -> ring directly; the U,V rows from
   * one plane when the camera's U and V planes are one interleaved buffer (NV12: copied as they are; NV21: the V,U
   * pairs swapped 8 bytes at a time). -1 when the camera's layout is something else (writeLoop then).
   */
  private int writeFast(Image.Plane[] p, int base) {
    return copyFast(p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride(), p[1].getBuffer(), p[1].getRowStride(),
                    p[1].getPixelStride(), p[2].getBuffer(), p[2].getRowStride(), p[2].getPixelStride(), base);
  }

  /** writeFast on the planes' buffers (also for test_ringwriter: no android.media.Image needed) */
  int copyFast(ByteBuffer ys, int yrs, int yps, ByteBuffer u, int urs, int ups, ByteBuffer v, int vrs, int vps, int base) {
    if (yps != 1 || ups != 2 || vps != 2 || urs != vrs || !ys.isDirect() || !u.isDirect() || !v.isDirect()) return -1;
    long ua = address(u), va = address(v);
    boolean nv12 = ua != 0 && va == ua + 1, nv21 = va != 0 && ua == va + 1;
    if (!nv12 && !nv21) return -1;
    layout = nv12 ? "nv12" : "nv21";
    long fastT0 = System.nanoTime();
    long lumaSum = 0; int lumaN = 0;
    for (int y = 0; y < capH; y++) {
      int off = (y + srcY) * yrs + srcX, n = Math.min(capW, ys.capacity() - off);
      ys.limit(off + n).position(off);
      buf.position(base + (offY + y) * width + offX);
      buf.put(ys);
      if ((y & 15) == 0) for (int x = 0; x < n; x += 16) { lumaSum += ys.get(off + x) & 0xff; lumaN++; }
    }
    ys.clear();
    yNs += System.nanoTime() - fastT0;
    int cw = capW / 2, ch = capH / 2, sy = srcY / 2, sx = srcX / 2 * 2;
    int uvBase = base + width * height;
    ByteBuffer first = nv12 ? u : v, second = nv12 ? v : u;  // first: the plane whose bytes start each pair in memory
    for (int y = 0; y < ch; y++) {
      int fo = (y + sy) * urs + sx, n = Math.min(2 * cw - 1, first.capacity() - fo);
      int dst = uvBase + (offY / 2 + y) * width + offX;
      if (nv12) {
        first.limit(fo + n).position(fo);
        buf.position(dst);
        buf.put(first);
        buf.put(dst + 2 * cw - 1, second.get((y + sy) * vrs + sx + 2 * (cw - 1)));  // the last V (past U's end)
      } else {
        first.position(fo);
        first.get(row, 0, n);
        row[2 * cw - 1] = second.get((y + sy) * urs + sx + 2 * (cw - 1));
        swapPairs(row, 2 * cw);
        put(dst, row, 2 * cw);
      }
    }
    first.clear();
    return lumaN > 0 ? (int) (lumaSum / lumaN) : 0;
  }

  /** V,U -> U,V in place: byte pairs swapped in 64-bit words (the byte order of the view does not matter for this) */
  private void swapPairs(byte[] a, int n) {
    if (rowLongs == null) rowLongs = ByteBuffer.wrap(row).asLongBuffer();
    int words = n / 8;
    for (int i = 0; i < words; i++) {
      long x = rowLongs.get(i);
      rowLongs.put(i, ((x & 0x00FF00FF00FF00FFL) << 8) | ((x >>> 8) & 0x00FF00FF00FF00FFL));
    }
    for (int i = words * 8; i + 1 < n; i += 2) { byte t = a[i]; a[i] = a[i + 1]; a[i + 1] = t; }
  }

  /** native address of a direct buffer (java.nio.Buffer.address, as scrcpy-style app_process code may read), 0 if not */
  private static long address(ByteBuffer b) {
    try {
      if (addressField == null) {
        addressField = java.nio.Buffer.class.getDeclaredField("address");
        addressField.setAccessible(true);
      }
      return addressField.getLong(b);
    } catch (Throwable t) {
      if (!addressWarned) { addressWarned = true; Log.w("frame copy: no buffer address (" + t + "), per-pixel copy"); }
      return 0;
    }
  }

  /** how the frames were copied since the last call, for the log: "copy 2.1 ms (nv21)" */
  String copyStats() {
    String r = String.format("copy %.1f ms (%s%s)", copyN > 0 ? copyNs / 1e6 / copyN : 0.0, layout,
                             yNs > 0 && copyN > 0 ? String.format(", Y %.1f ms", yNs / 1e6 / copyN) : "");
    copyNs = 0; copyN = 0; yNs = 0;
    return r;
  }

  /** the frame with per-pixel Java (any pixel stride / layout, and the 180 degree rotation) */
  private int writeLoop(Image.Plane[] p, int base) {
    return copyLoop(p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride(), p[1].getBuffer(), p[1].getRowStride(),
                    p[1].getPixelStride(), p[2].getBuffer(), p[2].getRowStride(), p[2].getPixelStride(), base);
  }

  int copyLoop(ByteBuffer ys, int yrs, int yps, ByteBuffer u, int urs, int ups, ByteBuffer v, int vrs, int vps, int base) {
    layout = flip ? "loop, rotated" : "loop";
    long lumaSum = 0; int lumaN = 0;
    for (int y = 0; y < capH; y++) {
      int off = (y + srcY) * yrs + srcX * yps;
      if (yps == 1) { ys.position(off); ys.get(row, 0, Math.min(capW, ys.capacity() - off)); }
      else for (int x = 0; x < capW; x++) row[x] = ys.get(off + x * yps);
      if ((y & 15) == 0) for (int x = 0; x < capW; x += 16) { lumaSum += row[x] & 0xff; lumaN++; }
      if (flip) reverse(row, capW, 1);
      int dy = flip ? capH - 1 - y : y;
      put(base + (offY + dy) * width + offX, row, capW);
    }
    // NV12: interleave U and V row by row (works for any pixel stride, NV21- or NV12-backed buffers alike)
    int cw = capW / 2, ch = capH / 2;
    int uvBase = base + width * height;
    int sy = srcY / 2, sxu = srcX / 2 * ups, sxv = srcX / 2 * vps;
    for (int y = 0; y < ch; y++) {
      int uo = (y + sy) * urs + sxu, vo = (y + sy) * vrs + sxv;
      int un = Math.min((cw - 1) * ups + 1, u.capacity() - uo), vn = Math.min((cw - 1) * vps + 1, v.capacity() - vo);
      u.position(uo); u.get(urow, 0, un);
      v.position(vo); v.get(vrow, 0, vn);
      for (int x = 0; x < cw; x++) { row[2 * x] = urow[x * ups]; row[2 * x + 1] = vrow[x * vps]; }
      if (flip) reverse(row, capW, 2);
      int dy = flip ? ch - 1 - y : y;
      put(uvBase + (offY / 2 + dy) * width + offX, row, capW);
    }
    return lumaN > 0 ? (int) (lumaSum / lumaN) : 0;
  }

  /** the road frame on the GPU (GpuSplit); false after a GL failure, and from then on the CPU path is used */
  private boolean writeGpu(Image img) {
    try {
      if (gpu == null) {
        gpu = new GpuSplit(split);
        Log.i("road frame on the GPU (" + split.outW + "x" + split.outH + (split.gl != null ? ", lens corrected" : "") + ")");
      }
      long id = frameId;
      int slot = (int) (id % SLOTS), meta = 64 + 32 * slot, base = HEADER + slot * frameSize;
      buf.putLong(meta, 0);  // writing
      ByteBuffer nv12 = buf.duplicate();
      nv12.position(base);
      gpu.render(img, nv12.slice());
      frameId++;
      done(meta, id, img);
      return true;
    } catch (Throwable t) {
      Log.w("road frame: GPU failed, back to the CPU: " + t);
      gpuFailed = true;
      if (gpu != null) { try { gpu.release(); } catch (Throwable ignored) {} gpu = null; }
      return false;
    }
  }

  /** how the road frame is made, for the log: "gpu 3.1 ms" / "cpu 41.0 ms" (means since the last call) */
  String mode() {
    if (split == null) return "";
    if (gpu != null) return gpu.stats();
    String s = String.format("cpu %.1f ms", cpuN > 0 ? cpuNs / 1e6 / cpuN : 0.0);
    cpuNs = 0; cpuN = 0;
    return s;
  }

  private void done(int meta, long id, Image img) {
    buf.putLong(meta + 8, id);
    buf.putLong(meta + 16, img.getTimestamp());
    buf.putLong(meta + 24, SystemClock.elapsedRealtimeNanos());
    buf.putLong(meta, id + 1);
    buf.putLong(24, id + 1);
  }

  /**
   * bilinear cut + scale (Split): each source row is scaled horizontally once (into ha / hb, x256) and kept while the
   * output rows between it and the next one are blended from the pair
   */
  private int writeSplit(Image img) {
    Split m = split;
    long id = frameId++;
    int slot = (int) (id % SLOTS);
    int meta = 64 + 32 * slot;
    buf.putLong(meta, 0);  // writing
    int base = HEADER + slot * frameSize;
    Image.Plane[] p = img.getPlanes();
    int cw = width / 2;
    if (ha == null) { ha = new int[width]; hb = new int[width]; ua = new int[cw]; ub = new int[cw]; va = new int[cw]; vb = new int[cw]; }
    // luma
    ByteBuffer ys = p[0].getBuffer();
    int yrs = p[0].getRowStride(), yps = p[0].getPixelStride();
    int ra = -1, rb = -1;
    for (int y = 0; y < height; y++) {
      int sy = m.yi[y];
      if (sy < 0) Arrays.fill(row, 0, width, (byte) 16);
      else {
        if (ra != sy) {
          if (rb == sy) { int[] t = ha; ha = hb; hb = t; rb = ra; }
          else hrow(ys, yrs, yps, sy, m.xi, m.xf, m.x0, m.x1, ha, 16);
          ra = sy;
        }
        if (rb != sy + 1) { hrow(ys, yrs, yps, sy + 1, m.xi, m.xf, m.x0, m.x1, hb, 16); rb = sy + 1; }
        int f = m.yf[y], g = 256 - f;
        for (int x = 0; x < width; x++) row[x] = (byte) ((ha[x] * g + hb[x] * f + 32768) >> 16);
      }
      put(base + y * width, row, width);
    }
    // chroma: U and V planes, interleaved into NV12 rows
    ByteBuffer u = p[1].getBuffer(), v = p[2].getBuffer();
    int urs = p[1].getRowStride(), ups = p[1].getPixelStride(), vrs = p[2].getRowStride(), vps = p[2].getPixelStride();
    int uvBase = base + width * height;
    ra = -1; rb = -1;
    for (int y = 0; y < height / 2; y++) {
      int sy = m.cyi[y];
      if (sy < 0) Arrays.fill(row, 0, width, (byte) 128);
      else {
        if (ra != sy) {
          if (rb == sy) { int[] t = ua; ua = ub; ub = t; t = va; va = vb; vb = t; rb = ra; }
          else { hrow(u, urs, ups, sy, m.cxi, m.cxf, m.cx0, m.cx1, ua, 128); hrow(v, vrs, vps, sy, m.cxi, m.cxf, m.cx0, m.cx1, va, 128); }
          ra = sy;
        }
        if (rb != sy + 1) {
          hrow(u, urs, ups, sy + 1, m.cxi, m.cxf, m.cx0, m.cx1, ub, 128);
          hrow(v, vrs, vps, sy + 1, m.cxi, m.cxf, m.cx0, m.cx1, vb, 128);
          rb = sy + 1;
        }
        int f = m.cyf[y], g = 256 - f;
        for (int x = 0; x < cw; x++) {
          row[2 * x] = (byte) ((ua[x] * g + ub[x] * f + 32768) >> 16);
          row[2 * x + 1] = (byte) ((va[x] * g + vb[x] * f + 32768) >> 16);
        }
      }
      put(uvBase + y * width, row, width);
    }
    done(meta, id, img);
    return 0;
  }

  /** lens-corrected cut + scale (Split with distortion tables): a per-pixel bilinear lookup in the source rectangle */
  private int writeWarp(Image img) {
    Split m = split;
    long id = frameId++;
    int slot = (int) (id % SLOTS);
    int meta = 64 + 32 * slot;
    buf.putLong(meta, 0);  // writing
    int base = HEADER + slot * frameSize;
    Image.Plane[] p = img.getPlanes();
    if (wy == null) { wy = new byte[m.rw * m.rh]; wu = new byte[m.crw * m.crh]; wv = new byte[m.crw * m.crh]; }
    copyRect(p[0], m.rx0, m.ry0, m.rw, m.rh, wy);
    copyRect(p[1], m.crx0, m.cry0, m.crw, m.crh, wu);
    copyRect(p[2], m.crx0, m.cry0, m.crw, m.crh, wv);
    int[] idx = m.wIdx, wt = m.wWt;
    int rw = m.rw;
    for (int y = 0, q = 0; y < height; y++) {
      for (int x = 0; x < width; x++, q++) {
        int i = idx[q];
        row[x] = i < 0 ? 16 : blend(wy, i, rw, wt[q]);
      }
      put(base + y * width, row, width);
    }
    idx = m.cIdx; wt = m.cWt;
    int crw = m.crw, cw = width / 2, uvBase = base + width * height;
    for (int y = 0, q = 0; y < height / 2; y++) {
      for (int x = 0; x < cw; x++, q++) {
        int i = idx[q];
        row[2 * x] = i < 0 ? (byte) 128 : blend(wu, i, crw, wt[q]);
        row[2 * x + 1] = i < 0 ? (byte) 128 : blend(wv, i, crw, wt[q]);
      }
      put(uvBase + y * width, row, width);
    }
    done(meta, id, img);
    return 0;
  }

  private static byte blend(byte[] a, int i, int stride, int w) {
    int wx = w >>> 9, wy = w & 511;
    int top = (a[i] & 0xff) * (256 - wx) + (a[i + 1] & 0xff) * wx;
    int bot = (a[i + stride] & 0xff) * (256 - wx) + (a[i + stride + 1] & 0xff) * wx;
    return (byte) ((top * (256 - wy) + bot * wy + 32768) >> 16);
  }

  /** the source rectangle of one plane into a compact array (pixel stride removed) */
  private void copyRect(Image.Plane pl, int x0, int y0, int w, int h, byte[] out) {
    ByteBuffer b = pl.getBuffer();
    int rs = pl.getRowStride(), ps = pl.getPixelStride();
    int n = (w - 1) * ps + 1;
    if (ps == 1) {
      for (int y = 0; y < h; y++) {
        int off = (y0 + y) * rs + x0;
        b.position(off); b.get(out, y * w, Math.min(w, b.capacity() - off));
      }
      return;
    }
    if (src == null || src.length < n) src = new byte[n];
    for (int y = 0; y < h; y++) {
      int off = (y0 + y) * rs + x0 * ps;
      b.position(off); b.get(src, 0, Math.min(n, b.capacity() - off));
      for (int x = 0, o = y * w; x < w; x++) out[o + x] = src[x * ps];
    }
  }

  /** one source row scaled horizontally into out (values x256); columns outside the image get `black` */
  private void hrow(ByteBuffer b, int rs, int ps, int sy, int[] xi, int[] xf, int lo, int hi, int[] out, int black) {
    int n = (hi - lo) * ps + 1, off = sy * rs + lo * ps;
    if (src == null || src.length < n) src = new byte[n];
    b.position(off);
    b.get(src, 0, Math.min(n, b.capacity() - off));
    for (int x = 0; x < out.length; x++) {
      int i = xi[x];
      if (i < 0) { out[x] = black << 8; continue; }
      int j = (i - lo) * ps, f = xf[x];
      out[x] = (src[j] & 0xff) * (256 - f) + (src[j + ps] & 0xff) * f;
    }
  }

  // reverse a row in units of `unit` bytes (1 for Y, 2 for UV pairs)
  private static void reverse(byte[] a, int n, int unit) {
    for (int i = 0, j = n - unit; i < j; i += unit, j -= unit) {
      for (int k = 0; k < unit; k++) { byte t = a[i + k]; a[i + k] = a[j + k]; a[j + k] = t; }
    }
  }

  private void put(int pos, byte[] data, int n) {
    buf.position(pos);
    buf.put(data, 0, n);
  }
}
