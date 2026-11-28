package ai.s20.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

/**
 * Wi-Fi signal icon like the Samsung (One UI) Wi-Fi screen: a dot and three arcs, lit blue up to the signal level,
 * the band (5 / 6 GHz) as a small digit at the top right. No lock.
 */
final class WifiIcon {
  private WifiIcon() {}
  static final int ON = Color.rgb(62, 130, 247), OFF = Color.rgb(110, 110, 118);

  /** 0..4 from the RSSI (0 = no signal / unknown) */
  static int level(int rssi) {
    if (rssi == 0) return 0;
    return rssi >= -55 ? 4 : rssi >= -66 ? 3 : rssi >= -77 ? 2 : rssi >= -88 ? 1 : 0;
  }

  /** 0, 5 or 6 (GHz band digit) from the frequency in MHz */
  static int band(int mhz) { return mhz >= 5925 ? 6 : mhz >= 4900 ? 5 : 0; }

  static Drawable get(Context c, int level, int band) { return new Arcs(level, band); }

  static final class Arcs extends Drawable {
    private final int level, band;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    Arcs(int level, int band) { this.level = level; this.band = band; }

    @Override public void draw(Canvas c) {
      Rect b = getBounds();
      float w = b.width(), h = b.height();
      float cx = b.left + w * 0.42f, cy = b.top + h * 0.80f, stroke = w * 0.085f;
      int lit = Math.max(0, level - 1);
      float[] radii = {w * 0.20f, w * 0.33f, w * 0.46f};
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(stroke);
      p.setStrokeCap(Paint.Cap.ROUND);
      for (int i = 0; i < 3; i++) {
        float r = radii[i];
        p.setColor(i < lit ? ON : OFF);
        c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -135, 90, false, p);
      }
      p.setStyle(Paint.Style.FILL);
      p.setColor(level > 0 ? ON : OFF);
      c.drawCircle(cx, cy, stroke * 0.8f, p);
      if (band > 0) {
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(h * 0.30f);
        p.setColor(ON);
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(Integer.toString(band), b.left + w * 0.80f, b.top + h * 0.30f, p);
      }
    }

    @Override public void setAlpha(int a) {}
    @Override public void setColorFilter(ColorFilter f) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
  }
}
