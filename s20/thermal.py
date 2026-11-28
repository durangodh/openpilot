"""
Temperatures of the Galaxy S20 FE for openpilot (hardwared's deviceState.cpuTempC / gpuTempC / memoryTempC).
openpilot runs as "pc" on the phone, whose thermal config is empty: no temperatures, no overheat protection.
The phone's sensors are the Android thermal zones (/sys/devices/virtual/thermal/thermal_zone*/type), e.g.
"cpu-0-0-usr", "gpuss-0-usr", "ddr-usr" on the Snapdragon 865. Zones are picked by name and checked once.
"""
import os
import re

from openpilot.common.hardware.base import ThermalConfig, ThermalZone

ZONES = "/sys/devices/virtual/thermal"


def _zones() -> list[tuple[str, float, float]]:
  """(type, scale, degrees C) of every readable zone"""
  out = []
  try:
    names = sorted(os.listdir(ZONES), key=lambda n: int(n.removeprefix("thermal_zone")) if n.startswith("thermal_zone") else 1 << 30)
  except OSError:
    return out
  for n in names:
    if not n.startswith("thermal_zone"):
      continue
    try:
      with open(os.path.join(ZONES, n, "type")) as f:
        typ = f.read().strip()
      with open(os.path.join(ZONES, n, "temp")) as f:
        raw = int(f.read().strip())
    except (OSError, ValueError):
      continue
    # millidegrees on Qualcomm; some vendor zones use tenths or degrees
    scale = 1000. if abs(raw) >= 1000 else 10. if abs(raw) >= 150 else 1.
    out.append((typ, scale, raw / scale))
  return out


def s20_thermal_config() -> ThermalConfig:
  cpu, gpu, mem, seen = [], [], None, set()
  for typ, scale, c in _zones():
    if typ in seen or not (-20 < c < 150):  # duplicates (ThermalZone finds the first) and broken sensors
      continue
    seen.add(typ)
    if re.match(r"^(cpu|cpuss)", typ):
      cpu.append(ThermalZone(typ, scale))
    elif re.match(r"^gpu", typ):
      gpu.append(ThermalZone(typ, scale))
    elif mem is None and re.match(r"^ddr", typ):
      mem = ThermalZone(typ, scale)
  return ThermalConfig(cpu=cpu or None, gpu=gpu or None, memory=mem)


def read_max() -> tuple[float, float]:
  """(hottest CPU, hottest GPU) in degrees C, read directly (for the screen when hardwared is not running)"""
  cpu, gpu, seen = [], [], set()
  for t, _, c in _zones():
    if t in seen or not (-20 < c < 150):  # same choice as s20_thermal_config
      continue
    seen.add(t)
    if re.match(r"^(cpu|cpuss)", t): cpu.append(c)
    elif re.match(r"^gpu", t): gpu.append(c)
  return max(cpu, default=0.), max(gpu, default=0.)


if __name__ == "__main__":
  for typ, scale, c in _zones():
    print(f"{typ:28s} {c:6.1f} C  (scale {scale:g})")
  cfg = s20_thermal_config()
  print("cpu:", [z.name for z in cfg.cpu or []], "gpu:", [z.name for z in cfg.gpu or []], "memory:", cfg.memory and cfg.memory.name)
