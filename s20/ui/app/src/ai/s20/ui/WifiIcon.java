package ai.s20.ui;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** The phone's own Wi-Fi signal icon (the fan from the status bar), level 0..4; drawn the same way if not found. */
final class WifiIcon {
  private WifiIcon() {}

  static int level(int rssi) {
    if (rssi == 0) return 0;
    return rssi >= -55 ? 4 : rssi >= -66 ? 3 : rssi >= -77 ? 2 : rssi >= -88 ? 1 : 0;
  }

  static Drawable get(Context c, int level, int color) {
    Drawable d = null;
    try {
      int id = Resources.getSystem().getIdentifier("ic_wifi_signal_" + level, "drawable", "android");
      if (id != 0) d = Resources.getSystem().getDrawable(id, c.getTheme());
    } catch (Exception ignored) {}
    if (d == null) d = new Fan(level);
    d = d.mutate();
    d.setTint(color);
    return d;
  }

  /** a quarter circle like Android's Wi-Fi icon: grey, filled white up to the signal level */
  static final class Fan extends Drawable {
    private final int level;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int color = Color.WHITE;

    Fan(int level) { this.level = level; }

    @Override public void draw(Canvas c) {
      RectF b = new RectF(getBounds());
      float r = Math.min(b.width(), b.height() * 1.35f) / 1.0f;
      float cx = b.centerX(), cy = b.bottom - b.height() * 0.05f;
      p.setColor(Color.argb(80, Color.red(color), Color.green(color), Color.blue(color)));
      c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -135, 90, true, p);
      if (level > 0) {
        float rl = r * (0.25f + 0.75f * level / 4f);
        p.setColor(color);
        c.drawArc(new RectF(cx - rl, cy - rl, cx + rl, cy + rl), -135, 90, true, p);
      }
    }

    @Override public void setTint(int tint) { color = tint; invalidateSelf(); }
    @Override public void setAlpha(int a) {}
    @Override public void setColorFilter(ColorFilter f) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
  }
}
