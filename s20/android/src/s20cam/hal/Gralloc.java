package s20cam.hal;

import android.hardware.HardwareBuffer;
import android.hardware.common.NativeHandle;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Camera output buffers, allocated by the phone's gralloc (HardwareBuffer, like the camera service does for an
 * ImageReader), and their native handle: what the camera HAL writes into (StreamBuffer.buffer) and what goes to the
 * chroot (the dma-buf fd, mapped there without a copy).
 * The handle comes out of HardwareBuffer.writeToParcel, which writes the GraphicBuffer flattened (frameworks/native
 * GraphicBuffer::flatten): int32 length, int32 fd count, then 13 ints ('GB01', width, height, stride, format, layers,
 * usage low, id high, id low, generation, numFds, numInts, usage high), the handle's ints, and its fds.
 */
public final class Gralloc {
  private Gralloc() {}
  private static final int GB01 = 0x47423031;
  private static final int QCOM_MAGIC = 0x676d736d;  // 'gmsm': Qualcomm gralloc private_handle_t

  public static final class Buf {
    public HardwareBuffer hb;
    public ParcelFileDescriptor[] fds;
    public int[] ints;
    public int width, height, stride, format;
    public long usage;
    /** Qualcomm layout (private_handle_t ints): aligned height (rows before the chroma), buffer size; else derived */
    public int scanlines, size;

    /** the handle for the HAL (its own copies of the fds go over binder) */
    public NativeHandle handle() {
      NativeHandle h = new NativeHandle();
      h.fds = fds;
      h.ints = ints;
      return h;
    }

    public String describe() {
      StringBuilder sb = new StringBuilder();
      sb.append(String.format("%dx%d stride %d format %#x usage %#x, %d fds, %d ints, scanlines %d, size %d, ints:",
                              width, height, stride, format, usage, fds.length, ints.length, scanlines, size));
      for (int i = 0; i < Math.min(ints.length, 20); i++) sb.append(' ').append(ints[i]);
      return sb.toString();
    }

    public void close() {
      for (ParcelFileDescriptor f : fds) try { f.close(); } catch (Exception ignored) {}
      try { hb.close(); } catch (Exception ignored) {}
    }
  }

  public static Buf allocate(int w, int h, int format, long usage) throws Exception {
    HardwareBuffer hb;
    try {
      hb = HardwareBuffer.create(w, h, format, 1, usage);
    } catch (IllegalArgumentException e) {
      // a format the Java API does not list (a vendor YUV format the HAL asked for): the native call directly
      Method create = HardwareBuffer.class.getDeclaredMethod("nCreateHardwareBuffer", int.class, int.class, int.class, int.class, long.class);
      create.setAccessible(true);
      long native_ = (long) create.invoke(null, w, h, format, 1, usage);
      if (native_ == 0) throw new IllegalStateException("gralloc could not allocate " + w + "x" + h + " format " + format);
      Constructor<HardwareBuffer> c = HardwareBuffer.class.getDeclaredConstructor(long.class);
      c.setAccessible(true);
      hb = c.newInstance(native_);
    }
    Parcel p = Parcel.obtain();
    try {
      hb.writeToParcel(p, 0);
      p.setDataPosition(0);
      int len = p.readInt(), fdCount = p.readInt();
      int[] flat = new int[len / 4];
      for (int i = 0; i < flat.length; i++) flat[i] = p.readInt();
      if (flat.length < 13 || flat[0] != GB01)
        throw new IllegalStateException("unexpected GraphicBuffer layout (len " + len + ", magic " + (flat.length > 0 ? Integer.toHexString(flat[0]) : "-") + ")");
      Buf b = new Buf();
      b.hb = hb;
      b.width = flat[1]; b.height = flat[2]; b.stride = flat[3]; b.format = flat[4];
      b.usage = (flat[6] & 0xffffffffL) | ((long) flat[12] << 32);
      int numFds = flat[10], numInts = flat[11];
      if (numFds != fdCount || 13 + numInts != flat.length)
        throw new IllegalStateException("handle sizes do not match: " + numFds + " fds (" + fdCount + " sent), " + numInts + " ints");
      b.ints = new int[numInts];
      System.arraycopy(flat, 13, b.ints, 0, numInts);
      b.fds = new ParcelFileDescriptor[fdCount];
      for (int i = 0; i < fdCount; i++) b.fds[i] = p.readFileDescriptor();
      if (numInts > 13 && b.ints[0] == QCOM_MAGIC) {  // magic, flags, width, height(aligned), ..., size at [13]
        b.scanlines = b.ints[3];
        b.size = b.ints[13];
      } else {
        b.scanlines = b.height;
        b.size = (int) (b.fds.length > 0 ? b.fds[0].getStatSize() : 0);
      }
      return b;
    } finally {
      p.recycle();
    }
  }
}
