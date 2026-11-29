#!/usr/bin/env python3
"""
S20 HUD link: openpilot (오파, S20 FE) -> the HUD phone's Remote HUD app (S20 허드), the same way g_blinker's EON
fed its S9 (selfdrive/eon_cluster/remote_hud.py + remote_hud_s9.py, telemetry protocol v6), so the existing app
works unchanged:
  - UDP 7210: one JSON telemetry packet per tick (10 Hz; 2 Hz with EonClusterHudFps 0), broadcast until the app
    answers "HUD1", then unicast to it (with a 1 Hz broadcast probe once its acks stop for 1.5 s). "HUDNAV1 ..."
    replies are the app's nav-app button (NavSelectionSync) and set S20NaviApp.
  - TCP 7211 (server, the app connects): MAP1 / TBT1 / TBT2 / TBT3 / XRD1 / LANE / SIG1 picture frames
    (tag + >I length + payload) from /dev/shm/carrot_navi_*; without them the app shows the driving scene and an
    empty map. The map is re-sent every 2.5 s (the app drops the link after 4 s of silence).
Inputs re-sourced from openpilot master: selfdriveState (enabled, alerts), carState, modelV2, radarState
(leadOne.present), longitudinalPlan, carControl, lateralTorqueParameters, vehicleParameters, deviceState,
the navigation guide / limiter files of s20navid / planner_hook, and s20tpmsd. Fields the master or this car does
not have are sent with the app's "unknown" values (-1 / -1000 / null). Every field is read defensively: a renamed
field shows as unknown instead of stopping the link. On only with S20Hud (settings -> 내비, default off).
"""
import base64, json, math, os, socket, struct, threading, time, uuid

from s20.navi import params_extra
from s20.ui.tune_view import applied_tune
from s20.ui.glb_alerts import words

PORT, MAP_PORT = 7210, 7211
SHM = os.getenv("S20_NAVI_DIR", "/dev/shm")
GUIDE_FILE, CTRL_FILE = os.path.join(SHM, "s20navi_guide.json"), os.path.join(SHM, "s20navi_ctrl.json")
TPMS_FILE, STATUS_FILE = os.path.join(SHM, "s20_tpms.json"), os.path.join(SHM, "s20hud.json")
ASSET_DIR = SHM
MAP_MAX_BYTES, OVERLAY_MAX_BYTES = 2 * 1024 * 1024, 512 * 1024
MAP_KEEPALIVE_S, ASSET_SEND_TIMEOUT_S = 2.5, 3.0
MAX_TELEMETRY_FPS, PAUSED_TELEMETRY_FPS = 10, 2
HUD_UNICAST_HOLD_S, HUD_PROBE_AFTER_S, HUD_PROBE_INTERVAL_S = 30.0, 1.5, 1.0
NAVI_MAX_AGE_MS, NAVI_GUIDANCE_MAX_AGE_MS, NAVI_FUTURE_TOLERANCE_MS = 35000, 3000, 5000
MAP_IDLE_JPEG = base64.b64decode(
  "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABALDA4MChAODQ4SERATGCgaGBYWGDEjJR0oOjM9PDkzODdASFxOQERXRTc4UG1RV19iZ2hnPk1xeXBkeFxlZ2P/2wBDARESEhgVGC8aGi9jQjhCY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2P/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDz+iiigD//2Q==")
REMOTE_LAYOUT = {  # g_blinker remote_hud.py: element offsets the app reads; rpmRedline for the DH 3.8
  "lightsDx": 0, "lightsDy": 0, "lightsScale": 1.0, "junctionDx": 0, "junctionDy": 0, "junctionScale": 1.0,
  "etaDx": 0, "etaDy": 0, "etaScale": 1.0, "systemDx": 0, "systemDy": 0, "systemScale": 1.0,
  "tbt1Dx": 0, "tbt1Dy": 0, "tbt1Scale": 1.0, "tbt2Dx": 0, "tbt2Dy": 0, "tbt2Scale": 1.0,
  "laneDx": 0, "laneDy": 0, "laneScale": 1.0, "rpmRedline": 6500,
}
# app settings riding in every packet: (packet key, param, default, min, max), as remote_hud_s9.py; the values live in
# params_extra.HUD_DEFAULTS (settings app / APM). hudNaviLayout is the layout in effect (NaviLayout), not the setting.
_PACKET_KEYS = ("Fps", "MapFps", "Brightness", "DayBrightness", "NightBrightness", "JpegQuality", "ScreenMode", "InfoBox",
                "Theme", "Orientation", "Mirror", "Language", "RadarInfo", "RoadZ", "NavRoute", "PitchDyn", "OutputMode",
                "LayoutMode", "Guardrail", "Haze", "TmapIcon", "Junction")
HUD_PARAMS = tuple(("hud" + k, "EonClusterHud" + k, *params_extra.HUD_DEFAULTS["EonClusterHud" + k]) for k in _PACKET_KEYS)
LAYOUT_FILE = os.path.join(SHM, "hud_navi_layout")  # navid tells the nav modules to capture a wide map (hud_wide_map)
AUTO_RELEASE_S = 5.0


class NaviLayout:
  """g_blinker navi_layout.NaviLayout: 0 driving, 1 navi mode (map 8 : drive 2); setting 2 = navi mode while guiding,
  back 5 s after the guidance ends (so a reroute does not flip it)."""
  def __init__(self):
    self.active, self.last_guiding, self.last_written, self.last_write_time = False, 0.0, None, 0.0

  def update(self, setting, guiding, now=None):
    now = time.monotonic() if now is None else now
    if guiding:
      self.last_guiding = now
    if setting == 1:
      self.active = True
    elif setting == 2:
      self.active = guiding or (self.active and now - self.last_guiding < AUTO_RELEASE_S)
    else:
      self.active = False
    return 1 if self.active else 0

  def publish(self, value, now=None):
    now = time.monotonic() if now is None else now
    if value == self.last_written and now - self.last_write_time < 1.0:
      return
    try:
      with open(LAYOUT_FILE + ".tmp", "w") as fh:
        fh.write(str(value))
      os.replace(LAYOUT_FILE + ".tmp", LAYOUT_FILE)
      self.last_written, self.last_write_time = value, now
    except OSError:
      pass


_navi_layout = NaviLayout()
_raw_cache: dict = {}


def raw_int(key, default, lo, hi):
  """A plain param file (any name, like APM writes it), cached for 1 s."""
  now = time.monotonic()
  c = _raw_cache.get(key)
  if c and now - c[0] < 1.0:
    return c[1]
  try:
    with open(os.path.join(params_extra.params_dir(), key)) as f:
      v = int(float(f.read().strip()))
  except (OSError, ValueError):
    v = default
  v = max(lo, min(hi, v))
  _raw_cache[key] = (now, v)
  return v


def f(obj, *names, default=None):
  """obj.a.b..., or default when a name is missing on this schema"""
  try:
    for n in names:
      obj = getattr(obj, n)
    return obj
  except Exception:
    return default


def fin(v, default=0.0):
  try:
    v = float(v)
    return v if math.isfinite(v) else default
  except (TypeError, ValueError):
    return default


def line_points(pos, limit=33, with_z=False, flip_y=True):
  """model points as [x, y_left(, z)]: the wire uses left-positive Y (hud_geometry.normalize_geometry)"""
  xs, ys = list(f(pos, "x", default=[]) or []), list(f(pos, "y", default=[]) or [])
  zs = list(f(pos, "z", default=[]) or []) if with_z else []
  n = min(len(xs), len(ys), limit)
  if n < 2:
    return []
  s = -1.0 if flip_y else 1.0
  if with_z and len(zs) >= n:
    return [[round(fin(xs[i]), 2), round(s * fin(ys[i]), 2), round(fin(zs[i]), 2)] for i in range(n)]
  return [[round(fin(xs[i]), 2), round(s * fin(ys[i]), 2)] for i in range(n)]


def model_lines(model, name, conf_name, conf_default, invert=False, preserve=False):
  lines, confs = list(f(model, name, default=[]) or []), list(f(model, conf_name, default=[]) or [])
  out = []
  for i in range(min(4, max(len(lines), len(confs)))):
    pts = line_points(lines[i]) if i < len(lines) else []
    c = confs[i] if i < len(confs) else conf_default
    if invert:
      c = 1.0 - fin(c, 1.0)
    c = round(max(0.0, min(1.0, fin(c, conf_default))), 2)
    if len(pts) < 2:
      if preserve:
        out.append({"p": [], "c": 0.0})
      continue
    out.append({"p": pts, "c": c})
  return out


def lead(rs, name):
  ld = f(rs, name)
  if not f(ld, "present", default=False):
    return None
  return {"d": round(max(0.0, fin(f(ld, "dRel"))), 1), "y": round(fin(f(ld, "yRel")), 2),
          "v": round(fin(f(ld, "vRel")) * 3.6, 1), "a": round(fin(f(ld, "aLeadK")), 2),
          "src": "R" if f(ld, "radar", default=False) else "V",
          "p": round(max(0.0, min(1.0, fin(f(ld, "modelProb")))), 2)}


def gear(cs):
  v = str(f(cs, "gearShifter", default="") or "").split(".")[-1].lower()
  return {"park": "P", "reverse": "R", "neutral": "N", "drive": "D", "sport": "S", "low": "L", "brake": "B"}.get(v, "--")


def alert(ss):
  t1, t2 = str(f(ss, "alertText1", default="") or ""), str(f(ss, "alertText2", default="") or "")
  t1, t2 = words(str(f(ss, "alertType", default="") or ""), t1, t2)  # g_blinker's wording, as on the S20 screen
  size = str(f(ss, "alertSize", default=""))
  if not (t1 or t2) or "none" in size.lower():
    return None
  return {"text1": t1[:64], "text2": t2[:64], "status": str(f(ss, "alertStatus", default="")), "size": size}


def read_json(path):
  try:
    with open(path) as fh:
      return json.load(fh)
  except (OSError, ValueError):
    return None


def navigation_is_active(status, guide, remain_distance, guidance_live):
  """g_blinker remote_hud._navigation_is_active"""
  meaningful = False
  if isinstance(guide, dict):
    gd, gt = fin(guide.get("distance_m")), int(fin(guide.get("turn_type")))
    meaningful = gd > 0 or gt > 0 or bool(str(guide.get("main_text") or guide.get("road_name") or "").strip())
  if isinstance(status, dict) and "guidance_active" in status:
    return (status.get("guidance_active") is True and status.get("route_present", True) is not False
            and str(status.get("mode", "")).lower() != "idle" and (remain_distance > 0 or (guidance_live and meaningful)))
  inactive = False
  if isinstance(status, dict):
    for k in ("active", "is_active", "isActive", "navigating", "is_navigating", "isNavigating", "route_active", "routeActive"):
      if k in status and not bool(status.get(k)):
        inactive = True
    if str(status.get("state", status.get("status", "")) or "").lower() in ("idle", "inactive", "off", "stopped", "ended", "none"):
      inactive = True
  if inactive:
    return bool(guidance_live and meaningful)
  return remain_distance > 0 or bool(guidance_live and meaningful)


def navi_summary(state):
  """g_blinker remote_hud._read_navi_summary on the s20navid guide file (no map scene)"""
  if not isinstance(state, dict):
    return {}
  now_ms = int(time.time() * 1000)
  updated = int(fin(state.get("updated_at_ms")))
  if updated <= 0 or abs(now_ms - updated) > NAVI_MAX_AGE_MS:
    return {}
  route, guide = state.get("route") or {}, state.get("guidance_current") or {}
  vehicle, times = state.get("vehicle") or {}, state.get("stream_updated_at_ms") or {}
  g_at = int(fin(times.get("guidance_current", updated)))
  live = -NAVI_FUTURE_TOLERANCE_MS <= now_ms - g_at <= NAVI_GUIDANCE_MAX_AGE_MS
  remain = fin(route.get("remain_distance_m"))
  if not navigation_is_active(state.get("navigation_status") or {}, guide, remain, live):
    return {"active": False}
  out = {"active": True, "guidanceLive": bool(live), "turnType": int(fin(guide.get("turn_type"))),
         "turnDist": max(0, int(round(fin(guide.get("distance_m"))))), "remainTime": max(0, int(fin(route.get("remain_time_sec")))),
         "remainDist": max(0, int(round(remain))),
         "title": str(guide.get("main_text") or guide.get("road_name") or vehicle.get("road_name") or "")[:48]}
  nxt = state.get("guidance_next") or {}
  if nxt:
    nd = int(round(fin(nxt.get("display_distance_m", nxt.get("distance_m")), -1)))
    if nd >= 0:
      out["next"] = {"turnType": int(fin(nxt.get("turn_type"))), "turnDist": nd,
                     "title": str(nxt.get("main_text") or nxt.get("road_name") or "")[:48]}
  levels = route.get("congestion")
  if isinstance(levels, str):
    lv = "".join(c for c in levels[:200] if c in "0123")
    if lv:
      out["congestion"] = lv
  return out


def speed_fields(ctrl, guide_state):
  """camera / bump / section fields of the packet (remote_hud_s9._apply_naver_speed) from the navi limiter"""
  out = {"limit": 0, "camera": 0, "cameraDist": 0, "cameraSection": False, "cameraSectionAvg": 0,
         "cameraRear": False, "cameraRearHold": False, "bumpDist": 0}
  if isinstance(ctrl, dict) and time.time() - fin(ctrl.get("t")) < 2:
    out["limit"] = max(0, int(round(fin(ctrl.get("road_limit_kph")))))
    src, dist, lim = ctrl.get("source") or "", max(0, int(round(fin(ctrl.get("dist"))))), max(0, int(round(fin(ctrl.get("limit")))))
    if src == "bump":
      out["bumpDist"] = dist
    elif src == "cam":
      out.update(camera=lim, cameraDist=dist, cameraRear=bool(ctrl.get("rear")), cameraRearHold=bool(ctrl.get("rear_hold")))
    elif src in ("section", "boost"):
      out.update(camera=lim, cameraDist=dist, cameraSection=lim > 0 and dist > 0, cameraSectionAvg=max(0, int(round(fin(ctrl.get("section_avg"))))))
    return out
  # planner not running (offroad): the road limit straight from the guide file
  sp = (guide_state or {}).get("speed") if isinstance(guide_state, dict) else None
  if isinstance(sp, dict):
    out["limit"] = max(0, int(round(fin(sp.get("road_limit_kph")))))
  return out


class TripReport:
  """g_blinker trip_report.py (carrot cluster_trip_report thresholds), reset when going onroad"""
  def __init__(self):
    self.onroad = None
    self.reset()

  def reset(self):
    self.last_t, self.duration_s, self.moving_s, self.distance_m, self.auto_distance_m = None, 0.0, 0.0, 0.0, 0.0
    self.max_speed_kph = self.max_accel = self.max_decel = 0.0
    self.events = {"hardAccel": [False, 0, -1e9], "hardBrake": [False, 0, -1e9], "hardCorner": [False, 0, -1e9]}

  def _event(self, key, t, trig, held):
    e = self.events[key]
    if trig and not e[0] and t - e[2] >= 1.5:
      e[0], e[1], e[2] = True, e[1] + 1, t
    elif not held:
      e[0] = False

  def update(self, t, onroad, speed, accel, enabled, curvature):
    if onroad and self.onroad is False:
      self.reset()
    self.onroad = onroad
    if not onroad:
      return
    speed, accel, curvature = max(0.0, fin(speed)), fin(accel), fin(curvature)
    if self.last_t is None or t <= self.last_t:
      self.last_t = t if self.last_t is None else self.last_t
      return
    dt = min(t - self.last_t, 0.5)
    self.last_t = t
    self.duration_s += dt
    self.distance_m += speed * dt
    if speed >= 0.3:
      self.moving_s += dt
      if enabled:
        self.auto_distance_m += speed * dt
    self.max_speed_kph, self.max_accel, self.max_decel = max(self.max_speed_kph, speed * 3.6), max(self.max_accel, accel), min(self.max_decel, accel)
    self._event("hardAccel", t, accel >= 2.5, accel >= 2.0)
    self._event("hardBrake", t, accel <= -3.0, accel <= -2.4)
    lat, fast = abs(speed * speed * curvature), speed >= 5.5
    self._event("hardCorner", t, fast and lat >= 3.0, fast and lat >= 2.4)

  def snapshot(self):
    return {"time": int(self.duration_s), "dist": round(self.distance_m),
            "avg": round(self.distance_m / self.moving_s * 3.6, 1) if self.moving_s > 0 else 0.0,
            "max": round(self.max_speed_kph, 1), "auto": round(self.auto_distance_m / self.distance_m * 100.0) if self.distance_m > 0 else 0,
            "maxAccel": round(self.max_accel, 2), "maxDecel": round(self.max_decel, 2),
            "hardAccel": self.events["hardAccel"][1], "hardBrake": self.events["hardBrake"][1], "hardCorner": self.events["hardCorner"][1]}


def add_remote_blinker(pkt):
  """g_blinker: the Bluetooth remote's link / last command and the ESP32 blinker's link / last tap (s20/glb)"""
  try:
    from s20.glb.hud_remote import hud_status as remote_status
    from s20.glb.bcan_blinker_core import hud_status as blinker_status
    remote, blinker = remote_status(), blinker_status()
  except Exception:
    return
  if remote is not None:
    pkt["remote"] = remote
  if blinker is not None:
    pkt["blinker"] = blinker


def build_packet(sm, guide_state, ctrl, tpms, trip, nav_app):
  cs, ss, m, rs = sm["carState"], sm["selfdriveState"], sm["modelV2"], sm["radarState"]
  ds, lp, cc = sm["deviceState"], sm["longitudinalPlan"], sm["carControl"]
  ctl = sm["controlsState"]
  tune = applied_tune(sm)
  model_ok = bool(sm.seen["modelV2"] and sm.alive["modelV2"])
  car_ok = bool(sm.seen["carState"] and sm.alive["carState"])
  v_ego = fin(f(cs, "vEgoCluster")) or fin(f(cs, "vEgo"))
  cpu = list(f(ds, "cpuUsagePercent", default=[]) or [])
  temps = list(f(ds, "cpuTempC", default=[]) or [])
  enabled = bool(f(ss, "enabled", default=False))
  set_kph = fin(f(cs, "vCruiseCluster"))
  personality = int(fin(f(ss, "personality", "raw", default=1), 1))
  lane_lines = model_lines(m, "laneLines", "laneLineProbs", 0.0, preserve=True)
  lane_w = 3.5
  ll = list(f(m, "laneLines", default=[]) or [])
  if len(ll) >= 3 and len(f(ll[1], "y", default=[]) or []) and len(f(ll[2], "y", default=[]) or []):
    w = fin(ll[2].y[0]) - fin(ll[1].y[0])
    lane_w = round(w, 2) if 2.0 <= w <= 5.0 else 3.5
  orient_y = list(f(m, "orientation", "y", default=[]) or [])
  pkt = {
    "t": int(time.time() * 1000),
    "drivingValid": model_ok, "speedValid": car_ok or model_ok, "worldValid": model_ok,
    "speed": int(round(v_ego * 3.6)), "set": int(round(set_kph)) if 0 < set_kph < 255 else 0,
    "enabled": enabled, "gear": gear(cs), "gearStep": 0, "gap": max(1, min(4, personality + 1)), "drivingMode": 3,
    "e2eReason": 0,
    # g_blinker: the applied torque tune (learned once controlsd takes it, else the car's), applied steer ratio
    "latAccelFactor": round(fin(tune["laf"], -1), 3),
    "latFriction": round(fin(tune["friction"], -1), 3),
    "steerOut": round(fin(f(ctl, "lateralControlState", "torqueState", "output"), -1), 3),
    "steerRatio": round(fin(tune["sr_live"], -1), 2),
    "leftBsd": bool(f(cs, "leftBlindspot", default=False)), "rightBsd": bool(f(cs, "rightBlindspot", default=False)),
    "steer": round(fin(f(cs, "steeringAngleDeg")), 1),
    "accel": round(fin(f(cc, "actuators", "accel")), 2) if sm.seen["carControl"] else None,
    "planAccel": round(fin(lp.accels[0]), 2) if sm.seen["longitudinalPlan"] and len(f(lp, "accels", default=[]) or []) else None,
    "desiredDistance": 0,
    "cpu": int(sum(cpu) / len(cpu)) if cpu else 0, "temp": round(sum(temps) / len(temps), 1) if temps else 0.0,
    "leftBlinker": bool(f(cs, "leftBlinker", default=False)), "rightBlinker": bool(f(cs, "rightBlinker", default=False)),
    "brakeLights": bool(f(cs, "brakePressed", default=False)), "lowBeam": False, "highBeam": False, "frontFog": False,
    "wiperMode": 0, "seatbeltUnlatched": bool(f(cs, "seatbeltUnlatched", default=False)),
    "doors": {k: False for k in ("fl", "fr", "rl", "rr", "trunk", "hood")}, "windows": {k: False for k in ("fl", "fr", "rl", "rr")},
    "parkingBrake": False, "engineWarning": False, "airbagWarning": False, "batteryWarning": False, "oilPressureWarning": False,
    # the wheel's colour as g_blinker: red on an MDPS fault (its steerTempUnavailableSilent event: torque requested,
    # the MDPS not taking it for 0.5 s = s20MdpsNotSteering); steerFaultTemporary stays False as there
    "absWarning": False, "steerFaultTemporary": False,
    "steerFaultPermanent": bool(f(cs, "steerFaultPermanent", default=False) or f(cs, "s20MdpsNotSteering", default=False)
                                or f(cs, "steerFaultTemporary", default=False)),
    "stockFcw": bool(f(cs, "stockFcw", default=False)),
    "stockAeb": bool(f(cs, "stockAeb", default=False)), "aebSystemFault": False, "blindSpotSystemFault": False, "lowFuelWarning": False,
    "batteryVoltage": -1, "parkingSensors": {"valid": False},
    "outsideTemp": -1000, "distanceToEmpty": -1, "odometer": -1, "fuelLevel": -1, "rpm": -1,
    "tpms": {k: (tpms[i] if tpms else -1) for i, k in enumerate(("fl", "fr", "rl", "rr"))},
    "atcMode": 0, "nooMode": 0, "atcBlend": 0.0, "atcDirection": 0, "noo": {}, "pathOffset": 0.0,
    "pitch": round(fin(orient_y[0]), 4) if orient_y else 0.0,
    "calibPitch": round(max(-0.15, min(0.15, fin(f(sm["extrinsicsCalibration"], "rpyCalib", default=[0, 0, 0])[1])
                                       + math.radians(raw_int("EonClusterHudViewPitch", 0, -50, 50) * 0.1))), 4)
                  if len(f(sm["extrinsicsCalibration"], "rpyCalib", default=[]) or []) == 3 else 0.0,
    "laneWidth": lane_w, "lanePosition": {"n": 0, "cur": 0, "confidence": 0.0},
    "alert": alert(ss),
    "navi": navi_summary(guide_state),
    "path": line_points(f(m, "position"), with_z=True),
    "lanes": lane_lines, "edges": model_lines(m, "roadEdges", "roadEdgeStds", 1.0, invert=True),
    "lead": lead(rs, "leadOne"), "lead2": lead(rs, "leadTwo"),
    "layout": REMOTE_LAYOUT, "learn": [], "gearAnim": 1, "hudLateralFrame": "left",
    "hudPathFlip": raw_int("EonClusterHudPathFlip", 0, 0, 1), "hudNavApp": nav_app,
  }
  pkt["system"] = {"cpu": pkt["cpu"], "temp": pkt["temp"], "engineTemp": None, "coolantTemp": None}
  pkt.update(speed_fields(ctrl, guide_state))
  if isinstance(ctrl, dict) and ctrl.get("active") and set_kph > 0 and abs(fin(ctrl.get("cap_kph")) - set_kph) > 0.5:
    pkt["applySpeed"], pkt["applySource"] = int(round(fin(ctrl.get("cap_kph")))), str(ctrl.get("source") or "")[:8]
  for key, param, d, lo, hi in HUD_PARAMS:
    pkt[key] = raw_int(param, d, lo, hi)
  navi = pkt.get("navi")
  pkt["hudNaviLayout"] = _navi_layout.update(raw_int("EonClusterHudNaviLayout", 0, 0, 2),
                                             isinstance(navi, dict) and bool(navi.get("active", False)))
  _navi_layout.publish(pkt["hudNaviLayout"])
  trip.update(time.monotonic(), bool(f(ds, "started", default=False)), fin(f(cs, "vEgo")), fin(f(cs, "aEgo")), enabled,
              fin(f(ctl, "curvature")))
  pkt["trip"] = trip.snapshot()
  return pkt


class NavSelectionSync:
  """the HUD app's nav buttons ("HUDNAV1 <session> <request> <app>") -> S20NaviApp; g_blinker nav_selection.py"""
  def __init__(self):
    self.session, self.ack, self.applied = uuid.uuid4().hex, "", {}

  @staticmethod
  def selected(guide_source):
    v = params_extra.get_int("S20NaviApp")
    if 0 <= v <= 3:
      return v
    return {"tmap": 1, "naver": 2, "kakao": 3}.get(guide_source or "", 1)  # 4 (any): the app that is sending

  def receive(self, data, address):
    if address[1] != PORT or len(data) > 128:
      return False
    try:
      kind, session, request, app = data.decode("ascii").split(" ")
    except (UnicodeDecodeError, ValueError):
      return False
    if (kind != "HUDNAV1" or session != self.session or app not in ("0", "1", "2", "3") or len(request) != 32
        or any(c not in "0123456789abcdef" for c in request)):
      return False
    if request not in self.applied:
      try:
        params_extra.put_int("S20NaviApp", int(app))
      except OSError:
        return False
      if len(self.applied) >= 32:
        del self.applied[next(iter(self.applied))]
      self.applied[request] = app
    elif self.applied[request] != app:
      return False
    self.ack = request
    return True

  def telemetry(self, guide_source):
    return {"hudNavSession": self.session, "hudNavRequestAck": self.ack, "hudNavApp": self.selected(guide_source)}


class MapFrameServer:
  """TCP 7211: forward the nav app's own compressed pictures without decoding (g_blinker MapFrameServer)"""
  ASSETS = ((b"MAP1", "carrot_navi_map.jpg", MAP_MAX_BYTES, MAP_IDLE_JPEG),
            (b"TBT1", "carrot_navi_tbt_current_full.png", OVERLAY_MAX_BYTES, b""),
            (b"TBT2", "carrot_navi_tbt_next.png", OVERLAY_MAX_BYTES, b""),
            (b"TBT3", "carrot_navi_tbt_current_compact.png", OVERLAY_MAX_BYTES, b""),
            (b"XRD1", "carrot_navi_crossroad.png", OVERLAY_MAX_BYTES, b""),
            (b"LANE", "carrot_navi_lane_bottom.png", OVERLAY_MAX_BYTES, b""),
            (b"SIG1", "carrot_navi_traffic_signal.png", OVERLAY_MAX_BYTES, b""))

  def __init__(self, port=MAP_PORT):
    self.listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    self.listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    self.listener.bind(("0.0.0.0", port))
    self.listener.listen(1)
    self.listener.setblocking(False)
    self.client, self.signatures = None, {}
    self.cached = {tag: fb for tag, _, _, fb in self.ASSETS}
    self.pending = {tag for tag, _, _, _ in self.ASSETS}
    self.last_send, self.poll_interval, self.next_poll = 0.0, 0.2, 0.0

  def drop(self):
    if self.client is not None:
      try:
        self.client.close()
      except OSError:
        pass
    self.client, self.last_send = None, 0.0
    self.pending = {tag for tag, _, _, _ in self.ASSETS}

  @staticmethod
  def valid(data):
    if not data:
      return False
    return data.endswith(b"\xff\xd9") if data.startswith(b"\xff\xd8") else data.startswith(b"\x89PNG\r\n\x1a\n")

  def refresh(self, tag, name, maximum, fallback):
    path = os.path.join(ASSET_DIR, name)
    try:
      st = os.stat(path)
    except OSError:
      if self.signatures.get(tag) is not None or self.cached.get(tag, fallback) != fallback:
        self.signatures[tag], self.cached[tag] = None, fallback
        self.pending.add(tag)
      return
    sig = (st.st_mtime_ns, st.st_size)
    if sig == self.signatures.get(tag) or st.st_size <= 4 or st.st_size > maximum:
      return
    try:
      with open(path, "rb") as fh:
        data = fh.read()
    except OSError:
      return
    if self.valid(data):
      self.signatures[tag], self.cached[tag] = sig, data
      self.pending.add(tag)

  def poll(self):
    now = time.monotonic()
    if now < self.next_poll:
      return
    self.next_poll += self.poll_interval
    if self.next_poll <= now:
      self.next_poll = now + self.poll_interval
    if self.client is None:
      try:
        self.client, _ = self.listener.accept()
        self.client.settimeout(ASSET_SEND_TIMEOUT_S)
        self.last_send, self.pending = 0.0, {tag for tag, _, _, _ in self.ASSETS}
      except BlockingIOError:
        return
    for a in self.ASSETS:
      self.refresh(*a)
    if now - self.last_send >= MAP_KEEPALIVE_S:
      self.pending.add(b"MAP1")
    if not self.pending:
      return
    try:
      for tag, _, _, _ in self.ASSETS:
        if tag in self.pending:
          payload = self.cached.get(tag, b"")
          self.client.sendall(tag + struct.pack(">I", len(payload)) + payload)
      self.pending.clear()
      self.last_send = now
    except OSError:
      self.drop()

  def run(self, running, active, lock):
    while running[0]:
      if active[0]:
        try:
          with lock:
            if active[0]:
              self.poll()
        except Exception as e:
          print(f"s20hud: asset forward failed: {e}", flush=True)
          with lock:
            self.drop()
          time.sleep(0.25)
      time.sleep(0.01)


def write_status(connected, ip):
  try:
    with open(STATUS_FILE + ".tmp", "w") as fh:
      json.dump({"t": time.time(), "connected": connected, "ip": ip or ""}, fh)
    os.replace(STATUS_FILE + ".tmp", STATUS_FILE)
  except OSError:
    pass


def main(target=None, sm=None, map_port=MAP_PORT, max_loops=None):
  """target: send to this address instead of broadcast (tests)"""
  if sm is None:
    from openpilot.cereal import messaging
    sm = messaging.SubMaster(["carState", "carControl", "controlsState", "selfdriveState", "deviceState", "modelV2",
                              "radarState", "longitudinalPlan", "extrinsicsCalibration", "lateralTorqueParameters",
                              "vehicleParameters", "carParams"], ignore_alive=True)
  sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
  sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
  sock.setblocking(False)
  bcast = target or "255.255.255.255"
  running, active, lock = [True], [False], threading.Lock()
  maps = MapFrameServer(map_port)
  threading.Thread(target=maps.run, args=(running, active, lock), daemon=True).start()
  nav, trip = NavSelectionSync(), TripReport()
  last_ack, hud_ip, next_probe, last_status, loops = 0.0, None, 0.0, 0.0, 0
  while running[0]:
    start = time.monotonic()
    if not params_extra.get_int("S20Hud"):
      active[0] = False
      with lock:
        maps.drop()
      last_ack, hud_ip = 0.0, None
      write_status(False, None)
      time.sleep(0.5)
      continue
    active[0] = True
    fps = raw_int("EonClusterHudFps", 10, 0, 15)
    fps = PAUSED_TELEMETRY_FPS if fps == 0 else min(MAX_TELEMETRY_FPS, fps)
    maps.poll_interval = 1.0 / fps
    sm.update(0)
    try:
      guide = read_json(GUIDE_FILE)
      tp = read_json(TPMS_FILE)
      tpms = tp["psi"] if isinstance(tp, dict) and time.time() - fin(tp.get("t")) < 5 else None
      pkt = build_packet(sm, guide, read_json(CTRL_FILE), tpms, trip, nav.selected((guide or {}).get("source")))
      add_remote_blinker(pkt)
      pkt.update(nav.telemetry((guide or {}).get("source")))
      data = json.dumps(pkt, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
      since = time.monotonic() - last_ack
      unicast = hud_ip is not None and since < HUD_UNICAST_HOLD_S
      sock.sendto(data, (hud_ip if unicast else bcast, PORT))
      if unicast and since >= HUD_PROBE_AFTER_S and start >= next_probe:
        sock.sendto(data, (bcast, PORT))
        next_probe = start + HUD_PROBE_INTERVAL_S
      for _ in range(64):
        try:
          reply, addr = sock.recvfrom(2048)
        except (BlockingIOError, OSError):
          break
        if reply == b"HUD1":
          last_ack, hud_ip = time.monotonic(), addr[0]
        elif nav.receive(reply, addr):
          last_ack = time.monotonic()
    except Exception as e:
      print(f"s20hud: send failed: {e}", flush=True)
    if start - last_status >= 1.0:
      last_status = start
      write_status(time.monotonic() - last_ack < 2.0, hud_ip)
    loops += 1
    if max_loops is not None and loops >= max_loops:
      running[0] = False
      break
    remaining = 1.0 / fps - (time.monotonic() - start)
    if remaining > 0:
      time.sleep(remaining)
  maps.drop()
  maps.listener.close()
  sock.close()


if __name__ == "__main__":
  main()
