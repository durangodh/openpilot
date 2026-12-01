#!/usr/bin/env python3
"""Camera view for the screen app while openpilot does not run its camera process (manager mode, offroad preview) in
the HAL bridge mode: the road camera's frames -> road.ring, as s20camerad does when it runs. The bridge takes one
client per camera and the newest wins, so s20camerad starting up takes the camera from this one, which then exits
(halpreview.sh starts it again only while s20camerad is not running)."""
import os, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ring import RingWriter  # noqa: E402
from s20camerad import SHARE, HalSource  # noqa: E402


def main():
  road = HalSource("0", "narrowRoadCameraState", None)
  preview = RingWriter(os.path.join(SHARE, "road.ring"), road.width, road.height, road.focal)
  print(f"halpreview: road camera {road.width}x{road.height} -> road.ring")
  while True:
    try:
      f = road.next()
    except (ConnectionError, OSError) as e:
      print(f"halpreview: camera gone ({e})")
      return
    ts = f.sensor_ts
    road.fill(f)
    preview.write(road.y[:, :road.width], road.uv[:, :road.width], ts)


if __name__ == "__main__":
  main()
