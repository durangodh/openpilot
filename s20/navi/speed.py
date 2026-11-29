"""
Speed cap from the navigation apps' safety data (speed cameras, speed bumps, section enforcement), ported from
g_blinker (controls/lib/cruise_helper.py cal_max_speed, navigation_route.speed_events, rear_camera.py,
eon_cluster/section_average.py) without its Hyundai cluster / SCC button parts: the result is a cap on the cruise
set speed (km/h) plus the deceleration it planned with, for the longitudinal planner (S20NaviSpeedCtrl).

Input: the guide file s20navid writes (/dev/shm/s20navi_guide.json), "speed" stream:
  {"road_limit_kph":60, "sdi":{"type":1,"distance_m":420,"speed_limit_kph":60,"rear":false,
   "block_type":2,"block_speed_kph":80,"block_distance_m":3100}, "sdi_secondary":{...},
   "section":{"active":true,"speed_limit_kph":80,"remaining_distance_m":3100,"average_speed_kph":76,"suspended":false}}
SDI types (TMAP codes): 0 signal+speed, 1 speed, 2 section start, 3 section end, 22 speed bump.
"""
import json, math, os, time

KPH_TO_MS, MS_TO_KPH = 1 / 3.6, 3.6
STALE_TIMEOUT = 3.0               # s, speed stream older than this is ignored
NAVI_DISTANCE_HOLD_TIME = 1.0     # s, keep a camera through a short dropout
NAVI_DISTANCE_MAX_DT = 0.2        # s, clamp of the countdown step
BUMP_PASS_HOLD_DIST = 12.0        # m, keep the bump speed after it (rear wheels)
BUMP_MIN_SAFE_TIME = 2.0          # s
BUMP_LOST_ARM_DIST = 30.0         # m, guidance lost this close to a bump: treat as passing it
REAR_CAMERA_HOLD_DIST = 150.0     # m, rear cameras photograph from behind: keep the limit after passing
REAR_CAMERA_LOST_ARM_DIST = 60.0  # m
SECTION_BOOST_AVG_MARGIN_KPH = 2.0
SECTION_AVG_MIN_TIME_S, SECTION_AVG_MAX_DT_S, SECTION_RESTART_JUMP_M = 3.0, 0.5, 300.0
SECTION_BOOST_MIN_TIME_S, SECTION_BOOST_DEADBAND_KPH = 10.0, 1.0
MIN_APPLY_KPH = 10.0
GUIDE_FILE = os.path.join(os.getenv("S20_NAVI_DIR", "/dev/shm"), "s20navi_guide.json")


def _number(value, default=-1.0):
  try:
    n = float(value)
    return n if math.isfinite(n) else default
  except (TypeError, ValueError):
    return default


def _first(data, names, default=None):
  if not isinstance(data, dict):
    return default
  for n in names:
    if n in data and data[n] is not None:
      return data[n]
  return default


def speed_events(root: dict, now_wall: float) -> dict:
  """Fresh camera / bump and section from the guide file (g_blinker NavigationRouteData.speed_events)."""
  result = {"camera": None, "section": None, "road_limit_kph": 0.0}
  if not isinstance(root, dict):
    return result
  times = root.get("stream_updated_at_ms") or {}
  age = now_wall - _number(times.get("speed", root.get("updated_at_ms")), 0.0) / 1000.0
  status = root.get("navigation_status") or {}
  off_route = bool(_first(status, ("off_route", "offRoute"), False))
  speed = root.get("speed")
  if not (-5.0 <= age <= STALE_TIMEOUT) or off_route or not isinstance(speed, dict):
    return result
  result["road_limit_kph"] = _number(_first(speed, ("road_limit_kph", "limit_speed", "roadLimitKph")), 0.0)

  section = speed.get("section")
  if isinstance(section, dict):
    active = bool(_first(section, ("active", "section_active", "sectionActive"), False))
    suspended = bool(_first(section, ("suspended", "section_suspended", "sectionSuspended"), False))
    sec_off = bool(_first(section, ("off_route", "offRoute"), False))
    limit = _number(_first(section, ("speed_limit_kph", "limit_kph", "section_speed_limit_kph", "sectionSpeedLimitKph")), 0.0)
    dist = _number(_first(section, ("remaining_distance_m", "distance_m", "section_remaining_distance_m",
                                    "sectionRemainingDistanceM")), -1.0)
    avg = max(0.0, _number(_first(section, ("average_speed_kph", "section_average_speed_kph", "sectionAverageSpeedKph",
                                            "average_kph")), 0.0))
    if active and not suspended and not sec_off and limit > 0.0 and dist > 0.0:
      result["section"] = {"distance": dist, "limit": limit, "average": avg}

  def sdi(d):
    return (int(_number(_first(d, ("type", "sdi_type", "sdiType")), -1)),
            _number(_first(d, ("distance_m", "sdi_distance_m", "sdiDistanceM")), -1.0),
            _number(_first(d, ("speed_limit_kph", "limit_kph", "sdi_speed_limit_kph", "sdiSpeedLimitKph")), 0.0))

  primary = speed.get("sdi") if isinstance(speed.get("sdi"), dict) else speed
  typ, dist, limit = sdi(primary)
  block_type = int(_number(_first(primary, ("block_type", "sdi_block_type", "sdiBlockType")), -1))
  block_dist = _number(_first(primary, ("block_distance_m", "sdi_block_distance_m", "sdiBlockDistanceM")), -1.0)
  block_limit = _number(_first(primary, ("block_speed_kph", "sdi_block_speed_kph", "sdiBlockSpeedKph")), 0.0)
  if result["section"] is None and block_type in (2, 3) and block_dist > 0.0:
    lim = block_limit if block_limit > 0.0 else limit
    if lim > 0.0:
      result["section"] = {"distance": block_dist, "limit": lim, "average": 0.0}
  if result["section"] is None:
    cand = [(primary, typ, dist, limit)]
    sec = speed.get("sdi_secondary")
    if isinstance(sec, dict):
      cand.append((sec, *sdi(sec)))
    for d, t, di, li in cand:  # NAVER may put a notice first and the camera second
      if t >= 0 and di > 0.0 and (li > 0.0 or t == 22):
        result["camera"] = {"type": t, "distance": di, "limit": li, "rear": bool(d.get("rear", False))}
        break
  return result


def calculate_navi_speed(left_dist, safe_speed_kph, safe_time, decel):
  """Highest speed (km/h) that still slows to safe_speed_kph, safe_time s before the point, at decel m/s^2."""
  safe = safe_speed_kph * KPH_TO_MS
  decel_dist = left_dist - safe * safe_time
  if decel_dist <= 0.0:
    return safe_speed_kph
  return max(safe_speed_kph, min(250.0, math.sqrt(max(0.0, safe ** 2 + 2.0 * decel * decel_dist)) * MS_TO_KPH))


def section_boost_speed(average_kph, elapsed_s, remaining_m, target_avg_kph):
  """Speed (km/h) that brings the section average up to target_avg_kph over the rest; 0 when not needed / unsure."""
  if average_kph <= 0.0 or target_avg_kph <= 0.0 or remaining_m <= 0.0 or elapsed_s < SECTION_BOOST_MIN_TIME_S:
    return 0.0
  if average_kph >= target_avg_kph - SECTION_BOOST_DEADBAND_KPH:
    return 0.0
  avg, target = average_kph / 3.6, target_avg_kph / 3.6
  time_left = (avg * elapsed_s + remaining_m) / target - elapsed_s
  if time_left <= 0.0:
    return float("inf")
  return remaining_m / time_left * 3.6


class SectionAverage:
  """Section average speed: the app's value, else distance driven since the section appeared / time."""
  def __init__(self):
    self.reset()

  def reset(self):
    self.started_at = self.last_at = None
    self.distance_m = self.limit = self.remaining_m = 0.0

  def update(self, section, v_ego, now):
    if not isinstance(section, dict):
      self.reset()
      return 0.0
    remaining, limit, reported = float(section["distance"]), float(section["limit"]), float(section.get("average", 0.0))
    if self.started_at is None or abs(limit - self.limit) > 0.5 or remaining > self.remaining_m + SECTION_RESTART_JUMP_M:
      self.started_at = self.last_at = now
      self.distance_m = 0.0
    else:
      self.distance_m += max(float(v_ego), 0.0) * min(max(now - self.last_at, 0.0), SECTION_AVG_MAX_DT_S)
      self.last_at = now
    self.limit, self.remaining_m = limit, remaining
    if reported > 0.0:
      return reported
    elapsed = self.elapsed(now)
    return 0.0 if elapsed < SECTION_AVG_MIN_TIME_S else self.distance_m / elapsed * 3.6

  def elapsed(self, now):
    return 0.0 if self.started_at is None else max(0.0, now - self.started_at)


class RearCameraHold:
  """Hold a rear camera's limit for REAR_CAMERA_HOLD_DIST after passing it."""
  def __init__(self):
    self.remaining = self.limit = 0.0
    self._clear()

  def _clear(self):
    self.approach_limit = self.approach_dist = self.approach_raw = 0.0
    self.passed = False

  def arm(self, limit, extra=0.0):
    self.remaining, self.limit = REAR_CAMERA_HOLD_DIST + max(0.0, extra), float(limit)

  def update(self, camera, traveled):
    if self.remaining > 0.0:
      self.remaining = max(0.0, self.remaining - traveled)
    if self.approach_limit > 0.0 and not self.passed:
      self.approach_dist = max(0.0, self.approach_dist - traveled)
    if isinstance(camera, dict) and camera.get("rear") and camera["distance"] > 0.0 and camera["limit"] > 0.0:
      limit, raw = float(camera["limit"]), float(camera["distance"])
      if self.approach_limit <= 0.0 or abs(limit - self.approach_limit) > 0.1 or raw > self.approach_raw + 100.0:
        self.approach_dist, self.passed = raw, False
      elif not self.passed:
        self.approach_dist = min(self.approach_dist, raw)
      self.approach_raw, self.approach_limit = raw, limit
      if not self.passed and self.approach_dist <= 0.0:
        self.arm(limit)
        self.passed = True
    elif self.approach_limit > 0.0:
      if not self.passed and self.approach_dist <= REAR_CAMERA_LOST_ARM_DIST:
        self.arm(self.approach_limit, self.approach_dist)
      self._clear()
    if self.remaining <= 0.0:
      self.limit = 0.0
    return self.remaining > 0.0


class NaviSpeed:
  """cap(...) -> (cap_kph or None, decel m/s^2, info). Call at the planner rate (20 Hz)."""
  def __init__(self, settings: dict):
    self.set(settings)
    self.cam_dist_est = self.cam_raw_dist = self.cam_limit_est = 0.0
    self.cam_type_est, self.cam_rear_est, self.cam_passed, self.cam_last_valid = -1, False, False, 0.0
    self.sec_dist_est = self.sec_raw_dist = self.sec_limit_est = 0.0
    self.sec_passed, self.sec_last_valid = False, 0.0
    self.bump_hold = 0.0
    self.rear = RearCameraHold()
    self.section_average = SectionAverage()
    self.last_t = None

  def set(self, s: dict):
    self.ctrl_end = float(s["AutoNaviSpeedCtrlEnd"])
    self.bump_time = float(s["AutoNaviSpeedBumpTime"])
    self.bump_speed = float(s["AutoNaviSpeedBumpSpeed"])
    self.factor = float(s["AutoNaviSpeedSafetyFactor"]) * 0.01
    self.section_boost = float(s["AutoNaviSectionBoost"])
    self.decel = float(s["AutoNaviSpeedDecelRate"]) * 0.01
    self.release_dist = float(s["AutoNaviSpeedReleaseDist"])

  def cap(self, ev: dict, v_ego: float, now: float):
    dt = 0.0 if self.last_t is None else min(max(now - self.last_t, 0.0), NAVI_DISTANCE_MAX_DT)
    self.last_t = now
    traveled = max(v_ego, 0.0) * dt
    cam, sec = ev.get("camera"), ev.get("section")
    cam_type, cam_dist, cam_limit = (cam["type"], cam["distance"], cam["limit"]) if cam else (0, 0.0, 0.0)
    cam_rear = bool(cam and cam.get("rear"))
    sec_dist, sec_limit = (sec["distance"], sec["limit"]) if sec else (0.0, 0.0)
    if cam_type == 22 and cam_dist > 0.0:
      cam_limit = self.bump_speed

    if self.bump_hold > 0.0:
      self.bump_hold = max(0.0, self.bump_hold - traveled)
    rear_holding = self.rear.update(cam, traveled)

    # camera / bump countdown (the app's distance lags and jumps; count down ourselves, take the smaller)
    if self.cam_dist_est > 0.0 and not self.cam_passed:
      self.cam_dist_est = max(0.0, self.cam_dist_est - traveled)
      is_bump = self.cam_type_est == 22
      if self.cam_dist_est <= (0.0 if (is_bump or self.cam_rear_est) else self.release_dist):
        self.cam_passed = True
        if is_bump:
          self.bump_hold = BUMP_PASS_HOLD_DIST
    if cam_dist > 0.0 and cam_limit > 0.0:
      new = (self.cam_type_est < 0 or cam_type != self.cam_type_est or abs(cam_limit - self.cam_limit_est) > 0.1 or
             cam_dist > self.cam_raw_dist + 100.0)
      if new:
        self.cam_dist_est, self.cam_passed = cam_dist, False
      elif not self.cam_passed:
        self.cam_dist_est = cam_dist if self.cam_dist_est <= 0.0 else min(self.cam_dist_est, cam_dist)
      self.cam_raw_dist, self.cam_limit_est, self.cam_type_est, self.cam_rear_est = cam_dist, cam_limit, cam_type, cam_rear
      self.cam_last_valid = now
      cam_dist = 0.0 if self.cam_passed else self.cam_dist_est
    elif self.cam_limit_est > 0.0 and now - self.cam_last_valid <= NAVI_DISTANCE_HOLD_TIME:
      cam_dist = 0.0 if self.cam_passed else self.cam_dist_est
      cam_limit, cam_type = self.cam_limit_est, self.cam_type_est
    else:
      if self.cam_type_est == 22 and not self.cam_passed and 0.0 < self.cam_dist_est <= BUMP_LOST_ARM_DIST:
        self.bump_hold = BUMP_PASS_HOLD_DIST + self.cam_dist_est
      self.cam_dist_est = self.cam_raw_dist = self.cam_limit_est = self.cam_last_valid = 0.0
      self.cam_type_est, self.cam_rear_est, self.cam_passed = -1, False, False
      cam_dist = cam_limit = 0.0

    # section countdown
    if self.sec_dist_est > 0.0 and not self.sec_passed:
      self.sec_dist_est = max(0.0, self.sec_dist_est - traveled)
      self.sec_passed = self.sec_dist_est <= 0.0
    if sec_dist > 0.0 and sec_limit > 0.0:
      if self.sec_limit_est <= 0.0 or abs(sec_limit - self.sec_limit_est) > 0.1 or sec_dist > self.sec_raw_dist + 100.0:
        self.sec_dist_est, self.sec_passed = sec_dist, False
      elif not self.sec_passed:
        self.sec_dist_est = sec_dist if self.sec_dist_est <= 0.0 else min(self.sec_dist_est, sec_dist)
      self.sec_raw_dist, self.sec_limit_est, self.sec_last_valid = sec_dist, sec_limit, now
      sec_dist = 0.0 if self.sec_passed else self.sec_dist_est
    elif self.sec_limit_est > 0.0 and now - self.sec_last_valid <= NAVI_DISTANCE_HOLD_TIME:
      sec_dist, sec_limit = (0.0 if self.sec_passed else self.sec_dist_est), self.sec_limit_est
    else:
      self.sec_dist_est = self.sec_raw_dist = self.sec_limit_est = self.sec_last_valid = 0.0
      self.sec_passed = False
      sec_dist = sec_limit = 0.0

    sec_avg = self.section_average.update(sec, v_ego, now)
    section_active = sec_dist > 0.0 and sec_limit > 0.0
    sec_kph, boost = 0.0, 0.0
    if section_active:
      sec_kph = sec_limit * self.factor
      if self.section_boost > 0.0:
        req = section_boost_speed(sec_avg, self.section_average.elapsed(now), sec_dist, sec_limit - SECTION_BOOST_AVG_MARGIN_KPH)
        if req > 0.0:
          b = min(req * self.factor, sec_kph + self.section_boost, calculate_navi_speed(sec_dist, sec_kph, self.ctrl_end, self.decel))
          if b > sec_kph:
            boost, sec_kph = b - sec_kph, b

    cap, source, dist, limit = None, "", 0.0, 0.0
    if cam_dist > 0.0 and cam_limit > 0.0:
      if cam_type == 22:
        source, target, safe_time = "bump", self.bump_speed, max(self.bump_time, BUMP_MIN_SAFE_TIME)
      else:
        source, target, safe_time = "cam", cam_limit * self.factor, self.ctrl_end
      cap, dist, limit = calculate_navi_speed(cam_dist, target, safe_time, self.decel), cam_dist, cam_limit
      if section_active and sec_kph < cap:
        cap, dist, limit, source = sec_kph, sec_dist, sec_limit, "boost" if boost > 0 else "section"
    elif self.bump_hold > 0.0:
      cap, source, dist, limit = self.bump_speed, "bump", self.bump_hold, self.bump_speed
    elif section_active:
      cap, source, dist, limit = sec_kph, "boost" if boost > 0 else "section", sec_dist, sec_limit
    if rear_holding:
      rear_kph = self.rear.limit * self.factor
      if cap is None or rear_kph < cap:
        cap, source, dist, limit = rear_kph, "cam", self.rear.remaining, self.rear.limit
    if cap is not None and cap < MIN_APPLY_KPH:
      cap = None
    rear = bool(source == "cam" and (rear_holding and dist == self.rear.remaining or self.cam_rear_est))
    info = {"source": source if cap is not None else "", "dist": round(dist), "limit": limit, "rear": rear,
            "rear_hold": bool(rear_holding and source == "cam" and dist == self.rear.remaining),
            "cap_kph": round(cap, 1) if cap is not None else 0.0, "road_limit_kph": ev.get("road_limit_kph", 0.0),
            "section_avg": round(sec_avg, 1)}
    return cap, (self.decel if cap is not None else 0.0), info


class GuideReader:
  """The guide file, parsed again only when it changed."""
  def __init__(self, path=GUIDE_FILE):
    self.path, self.sig, self.root, self.last = path, None, None, 0.0

  def read(self):
    now = time.monotonic()
    if now - self.last < 0.2:
      return self.root
    self.last = now
    try:
      st = os.stat(self.path)
      sig = (st.st_mtime_ns, st.st_size)
      if sig != self.sig:
        with open(self.path) as f:
          self.root = json.load(f)
        self.sig = sig
    except (OSError, ValueError):
      self.root, self.sig = None, None
    return self.root
