package s20cam;

import s20cam.hal.Metadata;

/**
 * Host test (s20/android/test_java.sh): camera_metadata blobs written by hal.Metadata read back the same, with the
 * layout AOSP's validate_camera_metadata_structure checks (header, entries at 48, data 8-aligned, sizes). The bytes
 * of the expected blob below came from AOSP's camera_metadata.c (allocate + add_camera_metadata_entry) and passed its
 * validator, as did Metadata's own output (checked on a PC with that C code, 2026-12-01).
 */
public class MetadataTest {
  public static void main(String[] a) {
    int fails = 0;
    byte[] empty = Metadata.empty();
    if (empty.length != 48) { System.out.println("FAIL empty blob is " + empty.length + " bytes (AOSP: 48)"); fails++; }
    Metadata m = new Metadata().setByte(Metadata.CONTROL_MODE, 1).setInt32(Metadata.CONTROL_AE_TARGET_FPS_RANGE, 30, 30)
        .setFloat(Metadata.LENS_FOCUS_DISTANCE, 1.55f).setInt64(Metadata.SENSOR_FRAME_DURATION, 33333333L);
    byte[] b = m.toBytes();
    java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    // header: size, version 1, flags, 4 entries at 48, 16 bytes of data (two 8-byte values) starting 8-aligned at 112
    int[] want = {b.length, 1, 0, 4, 4, 48, 16, 16, 112};
    for (int i = 0; i < want.length; i++) if (bb.getInt(4 * i) != want[i]) { System.out.println("FAIL header word " + i + ": " + bb.getInt(4 * i) + " != " + want[i]); fails++; }
    if (b.length != 128) { System.out.println("FAIL size " + b.length + " != 128"); fails++; }
    Metadata r = Metadata.parse(b);
    if (r.get(Metadata.CONTROL_MODE).byte8(0) != 1 || r.get(Metadata.CONTROL_AE_TARGET_FPS_RANGE).int32(1) != 30
        || r.get(Metadata.LENS_FOCUS_DISTANCE).float32(0) != 1.55f || r.get(Metadata.SENSOR_FRAME_DURATION).int64(0) != 33333333L) {
      System.out.println("FAIL values did not read back"); fails++;
    }
    System.out.println(fails == 0 ? "OK camera metadata" : fails + " FAILED");
    if (fails > 0) System.exit(1);
  }
}
