#!/usr/bin/env python3
"""
TPMS for the S20 screen, as g_blinker did it (selfdrive/car/hyundai/carstate.py): the body controller's TPMS11
(0x593, 6 bytes) carries the four tyre pressures. master's carState has no TPMS, so instead of changing the car
interface this reads the frame from openpilot's `can` stream and writes /dev/shm/s20_tpms.json once a second
(s20uid puts it in ui.json -> the driving screen's TPMS box).
TPMS11: UNIT bits 11-12, PRESSURE_FL / FR / RL / RR bytes 2..5; g_blinker scale: UNIT > 0 -> x 0.725 x UNIT, else x 1 (psi).
"""
import json, os, time

TPMS11 = 0x593
OUT = os.path.join(os.getenv("S20_NAVI_DIR", "/dev/shm"), "s20_tpms.json")


def decode(dat: bytes):
  """[fl, fr, rl, rr] in psi from a TPMS11 payload, or None"""
  if len(dat) < 6:
    return None
  unit = (dat[1] >> 3) & 0x3
  f = unit * 0.725 if unit > 0 else 1.0
  return [round(dat[i] * f, 1) for i in range(2, 6)]


def main():
  from openpilot.cereal import messaging
  sock = messaging.sub_sock("can", timeout=1000)
  last, last_write = None, 0.0
  while True:
    for m in messaging.drain_sock(sock, wait_for_one=True):
      for c in m.can:
        if c.address == TPMS11 and c.src < 3:
          last = decode(bytes(c.dat)) or last
    now = time.monotonic()
    if last is not None and now - last_write >= 1.0:
      last_write = now
      try:
        with open(OUT + ".tmp", "w") as f:
          json.dump({"t": time.time(), "psi": last}, f)
        os.replace(OUT + ".tmp", OUT)
      except OSError:
        pass


if __name__ == "__main__":
  main()
