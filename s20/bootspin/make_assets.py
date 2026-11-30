#!/usr/bin/env python3
"""
Pictures for s20spin (the early boot screen, s20spin.c): g_blinker's GENESIS boot logo with "openpilot booting" under
it, and the spinner track that turns around it, laid out for the landscape-mounted S20 FE (2400 x 1080 seen in the
car, phone top / camera on the left) and stored turned a quarter clockwise in the panel's portrait pixels.

  python3 s20/bootspin/make_assets.py [PREVIEW.png]   -> s20/bootspin/s20spin.dat (+ how it looks in the car)

s20spin.dat, little endian:
  "S20S" u32 version=1
  u32 cx, cy             spinner centre in portrait pixels, relative to the screen centre + 32768 (signed offsets)
  layer: u32 x, y (offset from the screen's top-left at 1080 x 2400, re-centred on other sizes), w, h, then w*h BGRA
         (premultiplied, over black): logo and text, drawn once
  track: u32 size, then size*size BGRA premultiplied: the spinner track, turned around its centre every frame
Needs Pillow (here, not on the phone).
"""
import os, struct, sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
CHARGER = os.path.join(HERE, "..", "ui", "charger")
FONT = "/usr/share/fonts/opentype/inter/Inter-Medium.otf"
LW, LH = 2400, 1080          # the screen as seen in the car
RING, RING_Y = 600, 470      # spinner diameter, centre height (landscape)
TEXT_Y, TEXT_PX = 900, 64


def landscape():
  """(layer RGBA 2400x1080 with logo + text, track RGBA RING x RING, spinner centre (x, y))"""
  logo = Image.open(os.path.join(CHARGER, "genesis_logo.png")).convert("RGBA")
  logo = logo.crop(logo.getbbox())
  r = RING / 2 * 0.86
  k = 0.9 * r / ((logo.width / 2) ** 2 + (logo.height / 2) ** 2) ** 0.5
  logo = logo.resize((int(logo.width * k), int(logo.height * k)), Image.LANCZOS)
  layer = Image.new("RGBA", (LW, LH), (0, 0, 0, 0))
  layer.alpha_composite(logo, ((LW - logo.width) // 2, RING_Y - logo.height // 2))
  d = ImageDraw.Draw(layer)
  d.text((LW / 2, TEXT_Y), "openpilot booting", font=ImageFont.truetype(FONT, TEXT_PX), fill=(255, 255, 255, 255), anchor="ms")
  track = Image.open(os.path.join(CHARGER, "spinner_track.png")).convert("RGBA").resize((RING, RING), Image.LANCZOS)
  return layer, track, (LW // 2, RING_Y)


def premul_bgra(a):
  a = a.astype(np.float32)
  rgb = a[..., :3] * a[..., 3:4] / 255.0
  return np.clip(np.concatenate([rgb[..., ::-1], a[..., 3:4]], axis=2) + 0.5, 0, 255).astype(np.uint8)


def main():
  layer, track, (cx, cy) = landscape()
  # quarter clockwise: portrait (px, py) = landscape (x = py, y = LH - 1 - px)
  P = np.rot90(np.array(layer), k=-1)
  T = np.rot90(np.array(track), k=-1)
  pcx, pcy = LH - 1 - cy, cx
  ys, xs = np.nonzero(P[..., 3] > 0)
  x0, y0, x1, y1 = xs.min(), ys.min(), xs.max() + 1, ys.max() + 1
  sub = premul_bgra(P[y0:y1, x0:x1])
  out = b"S20S" + struct.pack("<I", 1)
  out += struct.pack("<II", pcx - LH // 2 + 32768, pcy - LW // 2 + 32768)
  out += struct.pack("<IIII", x0, y0, x1 - x0, y1 - y0) + sub.tobytes()
  out += struct.pack("<I", RING) + premul_bgra(T).tobytes()
  with open(os.path.join(HERE, "s20spin.dat"), "wb") as f:
    f.write(out)
  prev = Image.new("RGBA", (LW, LH), (0, 0, 0, 255))
  prev.alpha_composite(layer)
  prev.alpha_composite(track, (cx - RING // 2, cy - RING // 2))
  if len(sys.argv) > 1:
    prev.convert("RGB").resize((LW // 2, LH // 2), Image.LANCZOS).save(sys.argv[1])
  print(f"s20spin.dat {len(out)} bytes: layer {x1 - x0}x{y1 - y0} at {x0},{y0}, track {RING}, centre {pcx},{pcy}")


if __name__ == "__main__":
  main()
