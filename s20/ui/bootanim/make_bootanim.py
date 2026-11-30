#!/usr/bin/env python3
"""
Boot animation (Android's, after the display HAL is up): g_blinker's GENESIS boot logo with the spinner turning and
"openpilot booting", the same full-screen picture as the early boot screen (s20/bootspin, from the same layout), so
nothing moves when one hands over to the other. Upright for the landscape-mounted phone (frames turned a quarter
clockwise in the panel's portrait pixels).
  python3 s20/ui/bootanim/make_bootanim.py   -> s20/ui/bootanim/bootanimation.zip
Installed by s20/android/autostart.sh (a Magisk module replacing /product/media/bootanimation.zip). Needs Pillow.
"""
import io, os, sys, zipfile

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "..", "bootspin"))
import make_assets as A  # noqa: E402

FPS = 30  # one turn per second


def main():
  layer, track, (cx, cy) = A.landscape()
  out = os.path.join(HERE, "bootanimation.zip")
  with zipfile.ZipFile(out, "w", zipfile.ZIP_STORED) as z:  # the boot animation player wants an uncompressed zip
    z.writestr("desc.txt", f"{A.LH} {A.LW} {FPS}\np 0 0 part0\n")
    for i in range(FPS):
      f = Image.new("RGBA", (A.LW, A.LH), (0, 0, 0, 255))
      f.alpha_composite(layer)
      f.alpha_composite(track.rotate(-360 * i / FPS, resample=Image.BICUBIC), (cx - A.RING // 2, cy - A.RING // 2))
      p = Image.fromarray(np.ascontiguousarray(np.rot90(np.array(f.convert("RGB")), k=-1)))  # portrait panel pixels
      b = io.BytesIO()
      p.save(b, "PNG", optimize=True)
      z.writestr(f"part0/{i:05d}.png", b.getvalue())
  print(f"wrote {out} ({os.path.getsize(out)} bytes)")


if __name__ == "__main__":
  main()
