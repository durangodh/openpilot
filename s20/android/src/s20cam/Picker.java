package s20cam;

/**
 * Picks frames on a 50 ms grid (20 Hz, what openpilot's model runs at, like the comma cameras) from the S20 FE's fixed
 * 30 fps, so frames the model would never get are not copied or scaled at all. Same rule as s20camerad's picker: a frame
 * is taken once it is within half a frame of the next slot (2 of every 3).
 * One picker per camera, shared by its outputs (wide + road frame from the ultra-wide, on two threads): a timestamp gets
 * one decision, so both rings hold the same frames and modeld can pair them.
 */
final class Picker {
  private static final int HIST = 8;
  private final long period;
  private final long[] ts = new long[HIST];
  private final boolean[] took = new boolean[HIST];
  private int n = 0;
  private long newest = Long.MIN_VALUE, due = Long.MIN_VALUE, frameNs = 33_333_333L;

  Picker(int fps) { period = 1_000_000_000L / fps; }

  synchronized boolean take(long t) {
    for (int i = 0; i < Math.min(n, HIST); i++) if (ts[i] == t) return took[i];
    if (t <= newest) return false;  // an old frame the other output already moved past
    if (newest != Long.MIN_VALUE && t - newest > 0 && t - newest < 200_000_000L) frameNs = (frameNs * 7 + (t - newest)) / 8;
    newest = t;
    if (due == Long.MIN_VALUE || t - due > 2 * period) due = t;  // first frame, or behind: restart the grid
    boolean take = t >= due - frameNs / 2;
    if (take) due += period;
    ts[n % HIST] = t; took[n % HIST] = take; n++;
    return take;
  }
}
