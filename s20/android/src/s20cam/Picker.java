package s20cam;

/**
 * Picks frames on a 50 ms grid (20 Hz, what openpilot's model runs at, like the comma cameras) from the S20 FE's fixed
 * 30 fps, so frames the model would never get are not copied or scaled at all. Same rule as s20camerad's picker: a frame
 * is taken once it is within a quarter frame of the next slot (2 of every 3). A quarter, not a half: at 30 fps a half
 * frame puts every third frame exactly on the edge (a coin flip with jitter); a quarter keeps every frame >= 8 ms from it.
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

  static final long NONE = Long.MIN_VALUE;
  private static final long AMBIG = 3_000_000L;  // a frame this close to the grid's edge may go either way (jitter)

  /**
   * The timestamp of a frame this picker took, or will take, within tol of t (PairPicker), the closest one; NONE if there
   * is none. Taken frames from the history and frames not seen yet, predicted on the grid from the newest one (both ways
   * where a frame sits on the grid's edge). t itself while there is nothing to go by (no frame yet, or the newest one
   * long ago): the other camera's frames are then kept rather than lost.
   */
  synchronized long takenNear(long t, long tol) {
    if (newest == Long.MIN_VALUE || Math.abs(t - newest) > 200_000_000L) return t;
    long best = predict(newest + frameNs, due, t, tol);
    for (int i = 0; i < Math.min(n, HIST); i++) if (took[i]) best = closer(t, ts[i], best, tol);
    return best;
  }

  private static long closer(long t, long r, long best, long tol) {
    if (r == NONE || Math.abs(r - t) > tol) return best;
    return best == NONE || Math.abs(r - t) < Math.abs(best - t) ? r : best;
  }

  /** the closest frame within tol of t among the frames still to come from r on, as take() will see them */
  private long predict(long r, long d, long t, long tol) {
    if (r > t + tol) return NONE;
    if (r - d > 2 * period) d = r;  // as take(): behind, the grid restarts
    long edge = d - frameNs / 4;
    boolean yes = r >= edge + AMBIG, maybe = !yes && r > edge - AMBIG;
    long best = NONE;
    if (yes || maybe) best = closer(t, predict(r + frameNs, d + period, t, tol), closer(t, r, NONE, tol), tol);
    if (!yes) best = closer(t, predict(r + frameNs, d, t, tol), best, tol);
    return best;
  }

  synchronized boolean take(long t) {
    for (int i = 0; i < Math.min(n, HIST); i++) if (ts[i] == t) return took[i];
    if (t <= newest) return false;  // an old frame the other output already moved past
    if (newest != Long.MIN_VALUE && t - newest > 0 && t - newest < 200_000_000L) frameNs = (frameNs * 7 + (t - newest)) / 8;
    newest = t;
    if (due == Long.MIN_VALUE || t - due > 2 * period) due = t;  // first frame, or behind: restart the grid
    boolean take = t >= due - frameNs / 4;
    if (take) due += period;
    ts[n % HIST] = t; took[n % HIST] = take; n++;
    return take;
  }
}
