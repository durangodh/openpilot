#!/usr/bin/env python3
"""
First check with the red panda in the car (read only: listens, sends nothing). Run with openpilot running
(manager mode) and the ignition on:
  bash /root/openpilot/s20/tests/panda_check.sh [seconds=10]
Prints and saves (/s20share/log/panda_check_<time>.txt, raw frames can_<time>.csv):
  - the panda: type, harness, ignition, safety mode, voltage, per-bus speed / errors
  - per bus 0/1/2: every address with its rate, named from the Hyundai C-CAN / M-CAN DBCs
  - wiring checks for this car (Genesis DH): radar SCC on bus 2 only, camera LKAS11 on bus 2, chassis on bus 0, M-CAN on 1
  - what openpilot made of the car (carParams): fingerprint, flags, longitudinal
"""
import os, re, sys, time
from collections import defaultdict

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DBC_DIR = os.path.join(ROOT, "opendbc_repo", "opendbc", "dbc")

SCC11, SCC12, SCC14, LKAS11 = 0x420, 0x421, 0x389, 0x340
CHASSIS = {0x251: "MDPS12", 0x386: "WHL_SPD11", 0x4F1: "CLU11", 0x2B0: "SAS11", 0x260: "EMS16"}


def dbc_names(name: str) -> dict[int, str]:
  out = {}
  try:
    for line in open(os.path.join(DBC_DIR, name), errors="replace"):
      m = re.match(r"BO_ (\d+) (\w+):", line)
      if m and int(m.group(1)) < 0x800:
        out[int(m.group(1))] = m.group(2)
  except OSError:
    pass
  return out


def summarize(frames, secs: float, ccan: dict[int, str], mcan: dict[int, str]):
  """frames: (bus, address) pairs heard in `secs` seconds -> (report lines, {check: ok})."""
  rate = defaultdict(lambda: defaultdict(int))
  for bus, addr in frames:
    if bus < 3:
      rate[bus][addr] += 1
  hz = {b: {a: n / secs for a, n in rate[b].items()} for b in range(3)}
  lines, checks = [], {}

  def on(bus, addr, min_hz=1.0):
    return hz[bus].get(addr, 0.0) >= min_hz

  for b in range(3):
    names = mcan if b == 1 else ccan
    total = sum(hz[b].values())
    lines.append(f"bus {b}: {len(hz[b])} addresses, {total:.0f} msgs/s" + (" (M-CAN)" if b == 1 else ""))
    for a, f in sorted(hz[b].items()):
      lines.append(f"    0x{a:03X} {names.get(a, ''):24s} {f:6.1f} Hz")

  lines.append("---- checks")
  scc2, scc0 = on(2, SCC12), on(0, SCC12)
  checks["radar SCC12 (0x421) on bus 2 only"] = scc2 and not scc0
  if scc0:
    lines.append("SCC12 is on bus 0: the radar is not moved to bus 2 (harness mod?) -> no CAMERA_SCC, alpha long stays off")
  elif not scc2:
    lines.append("no SCC12 on any bus: radar not heard (is it powered / on this bus?)")
  checks["radar SCC11 (0x420) on bus 2"] = on(2, SCC11)
  checks["camera LKAS11 (0x340) on bus 2"] = on(2, LKAS11)
  if on(0, LKAS11) and not on(2, LKAS11):
    lines.append("LKAS11 on bus 0, not 2: the harness does not sit between camera and car (or it is flipped)")
  for a, n in CHASSIS.items():
    checks[f"{n} (0x{a:03X}) on bus 0"] = on(0, a)
  checks["M-CAN messages on bus 1"] = sum(hz[1].values()) > 0
  if not hz[1]:
    lines.append("nothing on bus 1: M-CAN not connected (tap / CANBridge-LS converter?), or the panda firmware is not the S20 one "
                 "(bus 1 must be 100 kbps listen-only, panda_s20.patch)")
  for k, ok in checks.items():
    lines.append(f"{'OK  ' if ok else 'FAIL'} {k}")
  return lines, checks


def main():
  secs = float(sys.argv[1]) if len(sys.argv) > 1 else 10.0
  from openpilot.cereal import messaging
  sm = messaging.SubMaster(["pandaStates", "carParams"])
  can = messaging.sub_sock("can", timeout=100)
  ccan, mcan = dbc_names("hyundai_2015_ccan.dbc"), dbc_names("hyundai_2015_mcan.dbc")
  stamp = time.strftime("%Y%m%d_%H%M%S")
  logdir = os.getenv("S20_LOGDIR", "/s20share/log")
  os.makedirs(logdir, exist_ok=True)
  raw = open(os.path.join(logdir, f"can_{stamp}.csv"), "w")
  raw.write("t,bus,addr,data\n")
  print(f"listening {secs:.0f} s (nothing is sent)...")
  frames, t0 = [], time.monotonic()
  while time.monotonic() - t0 < secs:
    for m in messaging.drain_sock(can, wait_for_one=True):
      t = (m.logMonoTime / 1e9)
      for c in m.can:
        frames.append((c.src, c.address))
        if c.src < 3:
          raw.write(f"{t:.4f},{c.src},0x{c.address:X},{bytes(c.dat).hex()}\n")
    sm.update(0)
  raw.close()

  out = [f"panda check {stamp}, {secs:.0f} s"]
  if sm.seen["pandaStates"] and len(sm["pandaStates"]):
    for i, p in enumerate(sm["pandaStates"]):
      out.append(f"panda {i}: {p.pandaType}, harness {p.harnessStatus}, ignition line {p.ignitionLine} can {p.ignitionCan}, "
                 f"safety {p.safetyModel} param {p.safetyParam}, controlsAllowed {p.controlsAllowed}, {p.voltage / 1000:.2f} V, "
                 f"faults {list(p.faults)}")
      for b, cs in enumerate((p.canState0, p.canState1, p.canState2)):
        out.append(f"  bus {b}: {cs.canSpeed} kbps, rx {cs.totalRxCnt}, errors {cs.totalErrorCnt}, busOff {cs.busOff}, "
                   f"last error {cs.lastError}")
      if p.canState1.canSpeed != 100:
        out.append(f"  FAIL bus 1 is {p.canState1.canSpeed} kbps, not 100: the panda runs a firmware without panda_s20.patch "
                   "(M-CAN must stay 100 kbps listen-only). Unplug bus 1 until the S20 firmware is flashed")
  else:
    out.append("no pandaStates: is the panda plugged in, and openpilot (pandad) running?")
  if not frames:
    out.append("no CAN frames at all: panda not connected / ignition off / pandad not running")
  lines, _ = summarize(frames, secs, ccan, mcan)
  out += lines
  out.append("---- openpilot's view of the car (carParams, after the ignition is on)")
  if sm.seen["carParams"]:
    cp = sm["carParams"]
    flags = cp.flags
    try:
      from opendbc.car.hyundai.values import HyundaiFlags
      flags = [f.name for f in HyundaiFlags if cp.flags & f.value]
    except Exception:
      pass
    out.append(f"car {cp.carFingerprint}, flags {flags}, radarUnavailable {cp.radarUnavailable}, "
               f"openpilotLongitudinal {cp.openpilotLongitudinalControl}, alphaLongitudinalAvailable {cp.alphaLongitudinalAvailable}, "
               f"minSteerSpeed {cp.minSteerSpeed:.1f} m/s, steerControlType {cp.steerControlType}")
  else:
    out.append("no carParams yet (ignition off, or the car is not recognized: see the fingerprint in openpilot.log)")
  path = os.path.join(logdir, f"panda_check_{stamp}.txt")
  with open(path, "w") as f:
    f.write("\n".join(out) + "\n")
  print("\n".join(out))
  print(f"\nsaved: {path} and can_{stamp}.csv")


if __name__ == "__main__":
  main()
