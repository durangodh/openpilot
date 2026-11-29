package ai.s20.ui;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The phone's GNSS for openpilot: every fix goes to /data/s20pilot/share/gps.json, which s20gpsd in the Ubuntu chroot
 * publishes as gpsLocationExternal (what ubloxd does on a comma device). The location permission is granted and
 * location turned on by s20/android/autostart.sh (root); until then this retries every 5 s.
 */
final class GpsBridge implements LocationListener {
  private static final File OUT = new File("/data/s20pilot/share/gps.json");
  private static final File STATUS = new File("/data/s20pilot/share/gps_status.json");  // satellites, also without a fix
  private final Context ctx;
  private final Handler h = new Handler(Looper.getMainLooper());
  private boolean started;
  private volatile int satsUsed = -1, satsSeen = -1;

  GpsBridge(Context ctx) { this.ctx = ctx; }

  void start() {
    if (started) return;
    LocationManager lm = ctx.getSystemService(LocationManager.class);
    if (lm == null || ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
      h.postDelayed(this::start, 5000);
      return;
    }
    try {
      lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 100, 0f, this, Looper.getMainLooper());
      lm.registerGnssStatusCallback(new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus s) {
          int used = 0, heard = 0; float best = 0;
          for (int i = 0; i < s.getSatelliteCount(); i++) {
            if (s.usedInFix(i)) used++;
            float cn0 = s.getCn0DbHz(i);
            if (cn0 > 0) heard++;
            best = Math.max(best, cn0);
          }
          satsUsed = used; satsSeen = s.getSatelliteCount();
          // also without a fix: are satellites heard at all, and how strong (dB-Hz; ~30+ is good, <20 indoors)
          write(STATUS, String.format(Locale.US, "{\"t\":%d,\"seen\":%d,\"heard\":%d,\"used\":%d,\"best_cn0\":%.1f}",
              android.os.SystemClock.elapsedRealtimeNanos(), satsSeen, heard, used, best));
        }
        @Override public void onStarted() { write(STATUS, "{\"engine\":\"started\"}"); }
      }, h);
      started = true;
    } catch (Exception e) {
      h.postDelayed(this::start, 5000);
    }
  }

  @Override public void onLocationChanged(Location l) {
    String json = String.format(Locale.US,
        "{\"t\":%d,\"unix_ms\":%d,\"lat\":%.8f,\"lon\":%.8f,\"alt\":%.2f,\"speed\":%.3f,\"bearing\":%.2f,"
        + "\"acc\":%.2f,\"vacc\":%.2f,\"sacc\":%.3f,\"bacc\":%.2f,\"has_speed\":%b,\"has_bearing\":%b,\"sats\":%d,\"sats_seen\":%d}",
        l.getElapsedRealtimeNanos(), l.getTime(), l.getLatitude(), l.getLongitude(), l.hasAltitude() ? l.getAltitude() : 0.0,
        l.hasSpeed() ? l.getSpeed() : 0f, l.hasBearing() ? l.getBearing() : 0f, l.hasAccuracy() ? l.getAccuracy() : 0f,
        l.hasVerticalAccuracy() ? l.getVerticalAccuracyMeters() : 0f,
        l.hasSpeedAccuracy() ? l.getSpeedAccuracyMetersPerSecond() : 0f,
        l.hasBearingAccuracy() ? l.getBearingAccuracyDegrees() : 180f, l.hasSpeed(), l.hasBearing(), satsUsed, satsSeen);
    write(OUT, json);
  }

  private static void write(File out, String json) {
    try {
      File tmp = new File(out.getPath() + ".tmp");
      try (FileOutputStream f = new FileOutputStream(tmp)) { f.write(json.getBytes(StandardCharsets.UTF_8)); }
      tmp.setReadable(true, false);
      tmp.renameTo(out);
    } catch (Exception ignored) {
      // share folder missing (autostart not installed): nothing to do
    }
  }

  @Override public void onProviderEnabled(String p) {}
  @Override public void onProviderDisabled(String p) {}
}
