package s20cam;

/**
 * The second camera of a pair (the ultra-wide next to the main road camera), like comma's cameras that are triggered
 * together and give the model one road and one wide frame per 50 ms: only the wide frame closest in time to each road
 * frame the road Picker takes is written (20 Hz instead of all 30), the others are not copied at all.
 * The S20 FE's two sensors are not triggered together; both run at 30 fps with a slowly drifting offset. A wide frame
 * within half a frame (+1 ms) of a taken road frame is written; when the road frame already got one at least as close
 * (the earlier neighbour, at the edge) the later one is not. The road frame may arrive before or after its wide frame:
 * road frames not seen yet are predicted on the Picker's grid (Picker.takenNear).
 */
final class PairPicker {
  private final Picker road;
  private long prev = Long.MIN_VALUE, frameNs = 33_333_333L;
  private long lastR = Picker.NONE, lastD;  // the road frame the last written wide frame stands next to, and how close

  PairPicker(Picker road) { this.road = road; }

  synchronized boolean take(long t) {
    if (prev != Long.MIN_VALUE && t - prev > 0 && t - prev < 200_000_000L) frameNs = (frameNs * 7 + (t - prev)) / 8;
    prev = t;
    long r = road.takenNear(t, frameNs / 2 + 1_000_000L);
    if (r == Picker.NONE) return false;
    long d = Math.abs(t - r);
    // the road frame already has a wide frame at least as close (the earlier neighbour, at the edge): not this one too
    if (lastR != Picker.NONE && Math.abs(r - lastR) < 5_000_000L && d >= lastD) return false;
    lastR = r; lastD = d;
    return true;
  }
}
