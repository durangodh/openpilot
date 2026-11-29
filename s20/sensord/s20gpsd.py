#!/usr/bin/env python3
"""
GPS for the Galaxy S20 FE: the screen app (GpsBridge.java) writes every Android GNSS fix to /s20share/gps.json; this
publishes it as gpsLocationExternal, what ubloxd does on a comma device. A fix older than 2 s is sent with hasFix
false (once a second), so consumers see the GPS drop out instead of an old position.
"""
import json, math, os, time

from openpilot.cereal import log

SHARE = os.getenv("S20_SHARE", "/s20share")
GPS_FILE = os.path.join(SHARE, "gps.json")
FIX_MAX_AGE_NS = 2_000_000_000


def boottime_ns() -> int:
  return time.clock_gettime_ns(time.CLOCK_BOOTTIME)


def to_msg(g: dict, now_ns: int):
  from openpilot.cereal import messaging
  dat = messaging.new_message("gpsLocationExternal", valid=True)
  fill(dat.gpsLocationExternal, g, now_ns)
  return dat


def fill(gps, g: dict, now_ns: int):
  """gpsLocationExternal fields from one gps.json record (Android Location fields)."""
  fresh = 0 <= now_ns - int(g["t"]) < FIX_MAX_AGE_NS
  gps.source = log.GpsLocationData.SensorSource.android
  gps.hasFix = fresh
  gps.flags = 1 if fresh else 0
  gps.latitude, gps.longitude, gps.altitude = float(g["lat"]), float(g["lon"]), float(g["alt"])
  gps.speed = float(g["speed"])
  gps.bearingDeg = float(g["bearing"])
  gps.horizontalAccuracy = float(g["acc"])
  gps.verticalAccuracy = float(g["vacc"])
  gps.speedAccuracy = float(g["sacc"])
  gps.bearingAccuracyDeg = float(g["bacc"]) if g.get("has_bearing") else 180.0
  gps.unixTimestampMillis = int(g["unix_ms"])
  b = math.radians(gps.bearingDeg)
  gps.vNED = [gps.speed * math.cos(b), gps.speed * math.sin(b), 0.0] if g.get("has_bearing") else [0.0, 0.0, 0.0]
  gps.satelliteCount = max(-1, min(127, int(g.get("sats", -1))))
  return gps


def main():
  from openpilot.cereal import messaging
  pm = messaging.PubMaster(["gpsLocationExternal"])
  last_t, last_sent, g = None, 0.0, None
  while True:
    try:
      with open(GPS_FILE) as f:
        g = json.load(f)
    except (OSError, ValueError):
      pass  # no fix yet / being replaced
    now = time.monotonic()
    if g is not None and (g["t"] != last_t or now - last_sent >= 1.0):
      pm.send("gpsLocationExternal", to_msg(g, boottime_ns()))
      last_t, last_sent = g["t"], now
    time.sleep(0.05)


if __name__ == "__main__":
  main()
