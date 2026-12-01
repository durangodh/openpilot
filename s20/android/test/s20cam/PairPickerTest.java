package s20cam;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * Host test (s20/android/test_java.sh): two 30 fps cameras at any offset, frames arriving road-first or wide-first:
 * the road Picker takes 20 Hz, PairPicker about 20 Hz of the wide frames, and (almost) every road frame has a wide
 * frame within 20 ms (s20camerad pairs up to 40 ms).
 */
public class PairPickerTest {
  public static void main(String[] a) {
    int fails = 0;
    for (double off = 0; off < 33.4; off += 0.5) for (double drift : new double[]{0, 0.0001, 0.002}) for (int order = 0; order < 2; order++) {
      Random rnd = new Random((long) (off * 10) + order);
      Picker road = new Picker(20); PairPicker pp = new PairPicker(road);
      List<long[]> ev = new ArrayList<>();  // {arrival, sensor ts, camera}
      int n = 3000;
      for (int i = 0; i < n; i++) {
        long rt = (long) (1e9 + i * 33.333e6 + rnd.nextGaussian() * 0.3e6);
        long wt = (long) (1e9 + off * 1e6 + i * 33.333e6 * (1 + drift) + rnd.nextGaussian() * 0.3e6);
        ev.add(new long[]{rt + (order == 0 ? 5_000_000 : 25_000_000) + (long) (rnd.nextDouble() * 4e6), rt, 0});
        ev.add(new long[]{wt + 15_000_000 + (long) (rnd.nextDouble() * 4e6), wt, 1});
      }
      ev.sort(Comparator.comparingLong(x -> x[0]));
      List<Long> rs = new ArrayList<>(), ws = new ArrayList<>();
      for (long[] e : ev) { if (e[2] == 0) { if (road.take(e[1])) rs.add(e[1]); } else if (pp.take(e[1])) ws.add(e[1]); }
      int miss = 0, j = 0;
      for (long r : rs) {
        while (j + 1 < ws.size() && ws.get(j + 1) <= r) j++;
        long best = Long.MAX_VALUE;
        for (int k = Math.max(0, j - 1); k < Math.min(ws.size(), j + 3); k++) best = Math.min(best, Math.abs(ws.get(k) - r));
        if (best > 20_000_000) miss++;
      }
      boolean ok = Math.abs(rs.size() - 2 * n / 3) <= 2 && ws.size() <= 0.95 * n && ws.size() >= rs.size() - 5 && miss <= rs.size() / 50;
      if (!ok) {
        fails++;
        System.out.printf("FAIL offset %.1f ms drift %.4f %s: road %d, wide %d of %d, %d road frames without a wide one within 20 ms%n",
                          off, drift, order == 0 ? "road first" : "wide first", rs.size(), ws.size(), n, miss);
      }
    }
    System.out.println(fails == 0 ? "OK pair picking" : fails + " FAILED");
    if (fails > 0) System.exit(1);
  }
}
