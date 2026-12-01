package s20cam.hal;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A camera_metadata_t blob (the format the camera HAL takes and returns: AOSP system/media camera_metadata.c), read
 * into entries, changed, and written back. Layout (little endian): a 48-byte header, then 16-byte entries (tag, count,
 * value or data offset, type), then the data area (8-byte aligned) holding every value larger than 4 bytes, each
 * 8-byte aligned. Values of 4 bytes or less sit in the entry itself. Checked against AOSP's
 * validate_camera_metadata_structure on a PC (android/test_java.sh).
 */
public final class Metadata {
  public static final int TYPE_BYTE = 0, TYPE_INT32 = 1, TYPE_FLOAT = 2, TYPE_INT64 = 3, TYPE_DOUBLE = 4, TYPE_RATIONAL = 5;
  private static final int[] TYPE_SIZE = {1, 4, 4, 8, 8, 8};
  private static final int HEADER = 48, ENTRY = 16;

  // tags (system/media camera_metadata_tags.h)
  public static final int CONTROL_AE_ANTIBANDING_MODE = 0x10000, CONTROL_AE_MODE = 0x10003, CONTROL_AE_TARGET_FPS_RANGE = 0x10005,
      CONTROL_AF_MODE = 0x10007, CONTROL_AWB_MODE = 0x1000b, CONTROL_CAPTURE_INTENT = 0x1000d, CONTROL_MODE = 0x1000f,
      CONTROL_VIDEO_STABILIZATION_MODE = 0x10011, EDGE_MODE = 0x30000, LENS_FOCUS_DISTANCE = 0x80003,
      LENS_OPTICAL_STABILIZATION_MODE = 0x80004, LENS_INFO_MINIMUM_FOCUS_DISTANCE = 0x90005, NOISE_REDUCTION_MODE = 0xa0000, REQUEST_PIPELINE_MAX_DEPTH = 0xc000a,
      REQUEST_PARTIAL_RESULT_COUNT = 0xc000b, SCALER_AVAILABLE_STREAM_CONFIGURATIONS = 0xd000a,
      SENSOR_EXPOSURE_TIME = 0xe0000, SENSOR_FRAME_DURATION = 0xe0001, SENSOR_SENSITIVITY = 0xe0002,
      SENSOR_TIMESTAMP = 0xe0010, STATISTICS_FACE_DETECT_MODE = 0x110000, INFO_SUPPORTED_BUFFER_MANAGEMENT_VERSION = 0x150002;

  public static final class Entry {
    public final int type, count;
    public final byte[] data;  // count * type size bytes, little endian
    Entry(int type, int count, byte[] data) { this.type = type; this.count = count; this.data = data; }
    public int int32(int i) { return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(4 * i); }
    public long int64(int i) { return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getLong(8 * i); }
    public float float32(int i) { return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getFloat(4 * i); }
    public int byte8(int i) { return data[i] & 0xff; }
  }

  public final Map<Integer, Entry> entries = new LinkedHashMap<>();
  public long vendorId = -1L;  // CAMERA_METADATA_INVALID_VENDOR_ID

  public static Metadata parse(byte[] blob) {
    Metadata m = new Metadata();
    if (blob == null || blob.length < HEADER) return m;
    ByteBuffer b = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
    int count = b.getInt(12), entriesStart = b.getInt(20), dataStart = b.getInt(32);
    m.vendorId = b.getLong(40);
    for (int i = 0; i < count; i++) {
      int e = entriesStart + ENTRY * i;
      int tag = b.getInt(e), n = b.getInt(e + 4), type = blob[e + 12] & 0xff;
      if (type >= TYPE_SIZE.length) continue;
      int bytes = n * TYPE_SIZE[type];
      byte[] d = new byte[bytes];
      if (bytes <= 4) System.arraycopy(blob, e + 8, d, 0, bytes);
      else System.arraycopy(blob, dataStart + b.getInt(e + 8), d, 0, bytes);
      m.entries.put(tag, new Entry(type, n, d));
    }
    return m;
  }

  public Entry get(int tag) { return entries.get(tag); }

  public Metadata set(int tag, int type, byte[] data) {
    entries.put(tag, new Entry(type, data.length / TYPE_SIZE[type], data));
    return this;
  }
  public Metadata setByte(int tag, int v) { return set(tag, TYPE_BYTE, new byte[]{(byte) v}); }
  public Metadata setInt32(int tag, int... v) {
    ByteBuffer b = ByteBuffer.allocate(4 * v.length).order(ByteOrder.LITTLE_ENDIAN);
    for (int x : v) b.putInt(x);
    return set(tag, TYPE_INT32, b.array());
  }
  public Metadata setInt64(int tag, long v) {
    return set(tag, TYPE_INT64, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array());
  }
  public Metadata setFloat(int tag, float v) {
    return set(tag, TYPE_FLOAT, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array());
  }

  private static int align(int x, int a) { return (x + a - 1) / a * a; }

  public byte[] toBytes() {
    int n = entries.size();
    int dataBytes = 0;
    for (Entry e : entries.values()) if (e.data.length > 4) dataBytes += align(e.data.length, 8);
    int dataStart = align(HEADER + ENTRY * n, 8);
    int size = align(dataStart + dataBytes, 8);
    ByteBuffer b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0, size).putInt(4, 1).putInt(8, 0)          // size, version, flags (not sorted)
     .putInt(12, n).putInt(16, n).putInt(20, HEADER)     // entry count / capacity / start
     .putInt(24, dataBytes).putInt(28, dataBytes).putInt(32, dataStart)
     .putInt(36, 0).putLong(40, vendorId);
    int i = 0, off = 0;
    for (Map.Entry<Integer, Entry> me : entries.entrySet()) {
      Entry e = me.getValue();
      int p = HEADER + ENTRY * i++;
      b.putInt(p, me.getKey()).putInt(p + 4, e.count);
      if (e.data.length <= 4) {
        for (int k = 0; k < e.data.length; k++) b.put(p + 8 + k, e.data[k]);
      } else {
        b.putInt(p + 8, off);
        for (int k = 0; k < e.data.length; k++) b.put(dataStart + off + k, e.data[k]);
        off += align(e.data.length, 8);
      }
      b.put(p + 12, (byte) e.type);
    }
    return b.array();
  }

  /** an empty, valid blob (session parameters with nothing in them) */
  public static byte[] empty() { return new Metadata().toBytes(); }
}
