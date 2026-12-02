package ai.s20.ui;

/** Maps road-camera frame pixels (1928x1208, image at (4,64) size 1920x1080) to the screen, cropping to fill it. */
final class Geometry {
  static final int FW = 1928, FH = 1208, IX = 4, IY = 64, IW = 1920, IH = 1080;
  float sx, sy, sw, sh, scale;  // visible frame rect and screen px per frame px

  // computed into locals first: the overlay reads these on the UI thread while the GL thread updates them
  void update(int screenW, int screenH) {
    float a = screenW / (float) screenH, w, h;
    if (IW / (float) IH < a) { w = IW; h = IW / a; } else { h = IH; w = IH * a; }
    sw = w; sh = h; sx = IX + (IW - w) / 2f; sy = IY + (IH - h) / 2f;
    scale = screenW / w;
  }
  float x(float fx) { return (fx - sx) * scale; }
  float y(float fy) { return (fy - sy) * scale; }
}
