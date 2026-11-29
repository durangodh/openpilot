#!/usr/bin/env python3
"""
The off-mode charging screen as g_blinker's boot screen: the spinner track (selfdrive/assets/img_spinner_track.png)
turning around the GENESIS boot logo, "openpilot booting" under it. Android's charger shows battery_scale.png frame by
frame (animation.txt); every frame covers 0..100 % so the spinner turns whatever the battery level.

  python3 s20/ui/charger/make_spinner.py OUT_DIR [--percent]

  --percent   a counter after the text ("openpilot booting 42%"), going 0..99 % over one turn of the animation (the
              charger knows nothing of the real boot; its own battery percent would be drawn sideways on the
              landscape phone, so it is off)
OUT_DIR gets battery_scale.png + animation.txt (for /product/etc/res/{images,values}/charger/) and preview.gif (as
seen on the phone in the car). Frames are stored turned a quarter clockwise: the charger draws in portrait, the phone
sits in landscape with its top (camera) on the left. Needs Pillow (run here, not on the phone).
"""
import os, sys

from PIL import Image, ImageDraw, ImageFont, PngImagePlugin

HERE = os.path.dirname(os.path.abspath(__file__))
FONT = "/usr/share/fonts/opentype/inter/Inter-Medium.otf"
W, H = 720, 560          # one frame as seen in the car (landscape)
RING, RING_Y = 380, 205  # spinner diameter and centre height
TEXT_Y = 470
SPIN_FRAMES, SPIN_MS = 30, 33       # one turn per second
PCT_FRAMES, PCT_MS, PCT_TURNS = 100, 40, 4


def logo_img(size):
  logo = Image.open(os.path.join(HERE, "genesis_logo.png")).convert("RGBA")
  logo = logo.crop(logo.getbbox())
  r = size / 2 * 0.86  # inside the track
  k = 0.9 * r / ((logo.width / 2) ** 2 + (logo.height / 2) ** 2) ** 0.5
  return logo.resize((int(logo.width * k), int(logo.height * k)), Image.LANCZOS)


def frames(percent):
  track = Image.open(os.path.join(HERE, "spinner_track.png")).convert("RGBA").resize((RING, RING), Image.LANCZOS)
  logo = logo_img(RING)
  font = ImageFont.truetype(FONT, 40)
  n = PCT_FRAMES if percent else SPIN_FRAMES
  turns = PCT_TURNS if percent else 1
  out = []
  for i in range(n):
    f = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    t = track.rotate(-360 * turns * i / n, resample=Image.BICUBIC)
    f.alpha_composite(t, ((W - RING) // 2, RING_Y - RING // 2))
    f.alpha_composite(logo, ((W - logo.width) // 2, RING_Y - logo.height // 2))
    text = f"openpilot booting {i * 100 // n}%" if percent else "openpilot booting" + "." * (1 + (i * 3 // n))
    d = ImageDraw.Draw(f)
    # dots / digits change width: keep "openpilot booting" in place (left edge fixed at the plain text's centred spot)
    base = d.textlength("openpilot booting", font=font)
    d.text(((W - base) / 2 - (d.textlength(" 00%", font=font) / 2 if percent else 0), TEXT_Y), text, font=font,
           fill=(255, 255, 255, 255), anchor="ls")
    out.append(f)
  return out, (PCT_MS if percent else SPIN_MS)


def main():
  out_dir = sys.argv[1]
  percent = "--percent" in sys.argv
  os.makedirs(out_dir, exist_ok=True)
  fr, ms = frames(percent)
  fr[0].save(os.path.join(out_dir, "preview.gif"), save_all=True, append_images=fr[1:], duration=ms, loop=0)
  stored = [f.rotate(-90, expand=True) for f in fr]  # quarter clockwise (portrait storage)
  sw, sh = stored[0].size
  n = len(stored)
  big = Image.new("RGBA", (sw, sh * n))
  px = [s.load() for s in stored]
  bp = big.load()
  for y in range(sh * n):  # minui: PNG row y is row y // n of frame y % n
    src, row = px[y % n], y // n
    for x in range(sw):
      bp[x, y] = src[x, row]
  info = PngImagePlugin.PngInfo()
  info.add_text("Frames", str(n))
  big.save(os.path.join(out_dir, "battery_scale.png"), pnginfo=info, optimize=True)
  with open(os.path.join(out_dir, "animation.txt"), "w") as f:
    f.write("# s20: g_blinker's boot screen (s20/ui/charger/make_spinner.py), every frame at every battery level\n")
    f.write("# animation: num_cycles, first_frame_repeats, animation_file\n")
    f.write("animation: 120 1 charger/battery_scale\n\nfail: charger/battery_fail\n\n# frame: disp_time min_level max_level\n")
    f.writelines(f"frame: {ms} 0 100\n" for _ in range(n))
  print(f"{n} frames {sw}x{sh} (stored), {ms} ms each, {os.path.getsize(os.path.join(out_dir, 'battery_scale.png'))} bytes")


if __name__ == "__main__":
  main()
