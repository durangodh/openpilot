# s20: g_blinker selfdrive/controls/lib/navigation_route.py copied verbatim; only imports, file paths and master enum names (log.LateralPlan.X -> log.X) changed.
import json
import math
import os
import time
from s20.glb import lane_count


STATE_FILE = os.path.join(os.getenv("S20_NAVI_DIR", "/dev/shm"), "s20navi_route.json")
# 폴리라인 없는 축약본. 지도 곡률(폴리라인)이 필요 없는 쪽은 이걸 읽는다.
GUIDE_FILE = os.path.join(os.getenv("S20_NAVI_DIR", "/dev/shm"), "s20navi_guide.json")
STALE_TIMEOUT = 3.0
# Last parsed version of each navigation file, shared by readers in one process.
_SHARED_ROOTS = {}
# C-ITS signal phase changes every few seconds; never use an older reading.
SIGNAL_STALE_TIMEOUT = 2.0
# A turn guidance point this close to the signal decides which signal applies.
SIGNAL_TURN_MATCH_M = 30.0
MAP_CURVE_UPDATE_INTERVAL = 0.20
ROUTE_COARSE_SAMPLE_LIMIT = 256
ROUTE_WINDOW_POINT_LIMIT = 512
ROUTE_LOOKAHEAD_M = 400.0

TURN_LEFT = {12, 16, 1000}
TURN_RIGHT = {13, 19, 1001}
FORK_LEFT = {7, 17, 44, 75, 76, 102, 105, 112, 115, 118, 1002, 1006}
FORK_RIGHT = {6, 18, 43, 73, 74, 101, 104, 111, 114, 117, 123, 124, 1003, 1007}
ROTARY = set(range(131, 143))
UTURN = {14}

# carrot-wip route-curvature table. Sharp curves are finally clamped by
# AutoCurveSpeedLowerLimit before being applied.
MAP_CURVE_BP = [0.0, 1./800., 1./670., 1./560., 1./440., 1./360., 1./265.,
                1./190., 1./135., 1./85., 1./55., 1./30., 1./25.]
MAP_CURVE_SPEED_KPH = [300.0, 150.0, 120.0, 110.0, 100.0, 90.0, 80.0,
                       70.0, 60.0, 50.0, 40.0, 15.0, 5.0]
EARTH_RADIUS_M = 6371000.0


def _number(value, default=-1.0):
  try:
    number = float(value)
    return number if math.isfinite(number) else default
  except (TypeError, ValueError):
    return default


def _first(data, names, default=None):
  if not isinstance(data, dict):
    return default
  for name in names:
    if name in data and data[name] is not None:
      return data[name]
  return default


# Navigation pose trust (2026-11-06): leaving an underground car park with
# Naver guidance on, NOO steered at once and the MDPS faulted. Without GPS the
# app keeps an old or dead-reckoned position, so the turn trigger and the map
# curvature (anchored at that position) belonged to the street, not the ramp.
# The pose is trusted only while it moves with the car and the app's speed
# agrees with the car's.
POSE_FROZEN_MIN_EGO = 3.0          # m/s, frozen-position check above this speed
POSE_FROZEN_MOVE_M = 1.0           # m, less than this movement ...
POSE_FROZEN_TIME = 2.0             # s, ... for this long = frozen
POSE_SPEED_TOL_KPH = 8.0           # app speed vs car speed, absolute ...
POSE_SPEED_TOL_RATIO = 0.35        # ... or relative, whichever is larger
POSE_SPEED_BAD_TIME = 1.0          # s of disagreement before distrust
POSE_RECOVER_TIME = 2.0            # s of agreement before trusting again


class NavigationPoseTrust:
  """Whether the navigation app's vehicle pose can steer the car."""

  def __init__(self):
    self.reset()

  def reset(self):
    self.trusted = False
    self.anchor = None
    self.anchor_time = 0.0
    self.bad_time = 0.0
    self.good_time = 0.0

  def update(self, state, v_ego, dt):
    vehicle = state.get("vehicle") if isinstance(state, dict) else None
    if not isinstance(state, dict) or not state.get("route_fresh", False) or not isinstance(vehicle, dict):
      self.reset()
      return False
    try:
      lat = float(vehicle.get("lat"))
      lon = float(vehicle.get("lon"))
    except (TypeError, ValueError):
      self.reset()
      return False
    if not (math.isfinite(lat) and math.isfinite(lon) and
            -90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0 and
            abs(lat) > 1e-6 and abs(lon) > 1e-6 and
            math.isfinite(v_ego) and math.isfinite(dt) and 0.0 < dt <= 0.5):
      self.reset()
      return False

    # Frozen position while the car moves.
    frozen = False
    if self.anchor is None:
      self.anchor, self.anchor_time = (lat, lon), 0.0
    else:
      moved = math.hypot(math.radians(lon - self.anchor[1]) * EARTH_RADIUS_M * math.cos(math.radians(lat)),
                         math.radians(lat - self.anchor[0]) * EARTH_RADIUS_M)
      if moved >= POSE_FROZEN_MOVE_M or v_ego < POSE_FROZEN_MIN_EGO:
        self.anchor, self.anchor_time = (lat, lon), 0.0
      else:
        self.anchor_time += dt
        frozen = self.anchor_time >= POSE_FROZEN_TIME

    # The app's own speed must agree with the car (missing speed is not held against it).
    speed_bad = False
    nav_speed = _number(vehicle.get("speed_kph"), float("nan"))
    if math.isfinite(nav_speed):
      ego_kph = v_ego * 3.6
      speed_bad = abs(nav_speed - ego_kph) > max(POSE_SPEED_TOL_KPH, POSE_SPEED_TOL_RATIO * ego_kph)
    self.bad_time = self.bad_time + dt if speed_bad else 0.0

    if frozen or self.bad_time >= POSE_SPEED_BAD_TIME:
      self.trusted = False
      self.good_time = 0.0
    elif not speed_bad:
      self.good_time += dt
      if self.good_time >= POSE_RECOVER_TIME:
        self.trusted = True
    return self.trusted


class NavigationRouteData:
  """Read navigation guidance without adding a cereal dependency."""

  def __init__(self, state_file=STATE_FILE):
    self.state_file = state_file
    self.file_signature = None
    self.cached_root = None
    self.last_read = 0.0
    self.state = self.empty_state()
    self.last_map_curve_calc = -MAP_CURVE_UPDATE_INTERVAL
    self.map_curve_speed_cache = None
    self.last_route_curvature_calc = -MAP_CURVE_UPDATE_INTERVAL
    self.route_curvature_cache = None

  @staticmethod
  def empty_state():
    return {"fresh": False, "kind": "none", "direction": 0,
            "distance": -1.0, "turn_type": -1, "text": "", "next": None, "toll_fee_won": None, "tollgate": False,
            "route_fresh": False, "route": None, "vehicle": None,
            "lane_fresh": False, "lane_current": None, "lane_ahead_fresh": False,
            "lane_ahead": None,
            "speed_fresh": False, "speed": None, "off_route": False,
            "road_limit_kph": 0.0, "signal": None}

  @staticmethod
  def _signal_movement(text):
    t = str(text or "").lower()
    if any(w in t for w in ("uturn", "u_turn", "u-turn", "유턴")):
      return "left"
    if "left" in t or "좌" in t:
      return "left"
    if "right" in t or "우" in t:
      return "right"
    if any(w in t for w in ("straight", "through", "직진", "직")):
      return "straight"
    return None

  @staticmethod
  def _signal_phase(text):
    t = str(text or "").lower()
    if any(w in t for w in ("red", "stop", "적색", "빨")):
      return "red"
    # SPaT names: "*-clearance" is the amber phase (checked before "protected").
    if any(w in t for w in ("yellow", "amber", "caution", "clearance", "황색", "노란")):
      return "yellow"
    if any(w in t for w in ("green", "protected", "permissive", "녹색", "초록")):
      return "green"
    return None

  @classmethod
  def signal_state(cls, signal, fresh, guidance=None):
    """Return {"phase", "distance", "remaining"} for the signal ego will obey.

    The movement is straight unless the current turn guidance point lies at
    this signal; right turns return no phase (no signal stop is implied).
    Anything stale, flashing or ambiguous returns None.
    """
    if not fresh or not isinstance(signal, dict) or bool(signal.get("blink", False)):
      return None
    distance = _number(_first(signal, ("distance_m", "distance")), -1.0)
    entries = signal.get("signals")
    if distance <= 0.0 or not isinstance(entries, list) or not entries:
      return None
    want = "straight"
    if isinstance(guidance, dict) and guidance.get("fresh") and \
       guidance.get("kind") in ("turn", "uturn") and \
       abs(float(guidance.get("distance", -1.0)) - distance) <= SIGNAL_TURN_MATCH_M:
      want = "left" if guidance.get("kind") == "uturn" or guidance.get("direction", 0) < 0 else "right"
    if want == "right":
      return None
    chosen = [e for e in entries if isinstance(e, dict) and cls._signal_movement(e.get("guide")) == want]
    if not chosen and want == "straight" and len(entries) == 1 and isinstance(entries[0], dict) and \
       cls._signal_movement(entries[0].get("guide")) in (None, "straight"):
      chosen = entries
    if len(chosen) != 1:
      return None
    phase = cls._signal_phase(chosen[0].get("state"))
    if phase is None:
      return None
    return {"phase": phase, "distance": distance,
            "remaining": _number(_first(chosen[0], ("remaining_sec", "remain_sec")), -1.0)}

  @staticmethod
  def speed_notice(state):
    """HUD-only notice from the navi (e.g. a traffic information camera), never a speed
    event: {"kind", "distance"} or None."""
    if not isinstance(state, dict) or not state.get("speed_fresh", False) or state.get("off_route", False):
      return None
    speed = state.get("speed")
    notice = speed.get("notice") if isinstance(speed, dict) else None
    if not isinstance(notice, dict) or not isinstance(notice.get("kind"), str):
      return None
    distance = _number(notice.get("distance_m"), -1.0)
    if not math.isfinite(distance) or distance <= 0.0:
      return None
    return {"kind": notice["kind"], "distance": distance}

  @classmethod
  def guidance_state(cls, guidance, fresh):
    turn_type = int(_number(_first(guidance, (
      "turn_type", "turnType", "nTBTTurnType", "tbt_turn_type")), -1))
    distance = _number(_first(guidance, (
      "distance_m", "distance", "turn_distance", "nTBTDist", "tbt_dist")), -1.0)
    text = str(_first(guidance, (
      "main_text", "text", "road_name", "szTBTMainText"), "") or "")
    kind, direction = cls.classify(turn_type, text)
    modifier = str(_first(guidance, ("maneuver_modifier", "maneuverModifier"), "") or "")
    # Only explicit guidance can mark a sharp turn; a fork is not a sharp turn.
    sharp_turn = kind == "turn" and (modifier in ("sharpLeft", "sharpRight") or
                                    any(word in text.lower() for word in
                                        ("급좌회전", "급우회전", "sharp left", "sharp right")))
    # 회전 후 도로 폭(m, 티맵만). 없으면 0 → 회전 시작 거리는 속도 기준.
    road_width = _number(_first(guidance, ("next_road_width_m", "nTBTNextRoadWidth")), 0.0)
    return {"fresh": fresh and kind != "none" and distance >= 0.0,
            "kind": kind, "direction": direction, "distance": distance,
            # Per-current-maneuver fee only, never the total route toll. Unknown is None.
            "toll_fee_won": cls.toll_fee_won(guidance) if fresh else None,
            # The module's explicit tollgate flag (Naver 121-123, TMAP 153/154/249, Kakao 84/85, or a
            # straight maneuver named 톨게이트). Not the name alone: "…톨게이트 방면" can be a turn.
            "tollgate": bool(fresh) and guidance.get("tollgate") is True,
            # Underpass guidance kind from the module (Naver: side_right / access_left /
            # access_straight); the stock HUD draws its own underpass picture for it.
            "underpass": str(guidance.get("underpass") or "") if fresh else "",
            "turn_type": turn_type, "text": text, "sharp_turn": sharp_turn,
            # A next item's distance after the current one: carrot_navi_server gives TMAP's as
            # display_distance_m (distance_m stays the vehicle distance); Naver/Kakao send it as
            # distance_m. On a current item it is the same as distance.
            "segment": _number(_first(guidance, ("display_distance_m", "distance_m", "distance")), -1.0),
            "next_road_width": road_width if math.isfinite(road_width) and road_width > 0.0 else 0.0,
            "next": None}

  # A lane point within this distance of the next maneuver belongs to it.
  LANE_AHEAD_MATCH_MIN_M = 100.0
  LANE_AHEAD_MATCH_RATIO = 0.3

  @classmethod
  def select_lane_ahead(cls, lane_ahead, current_distance, next_state):
    """The lane_ahead entry for the next maneuver, or None.

    A dict is used as is. From a list (TMAP), take the entry whose distance is
    closest to the next maneuver (current distance + its segment); fail closed
    when none is near it, so another junction's lanes are never used.
    """
    if isinstance(lane_ahead, dict):
      return lane_ahead
    if not isinstance(lane_ahead, list) or not isinstance(next_state, dict):
      return None
    current = _number(current_distance, -1.0)
    segment = _number(next_state.get("segment"), -1.0)
    if current < 0.0 or segment < 0.0:
      return None
    target = current + segment
    best, best_error = None, None
    for item in lane_ahead:
      if not isinstance(item, dict):
        continue
      distance = _number(item.get("distance_m"), -1.0)
      if distance < 0.0:
        continue
      error = abs(distance - target)
      if best_error is None or error < best_error:
        best, best_error = item, error
    tolerance = max(cls.LANE_AHEAD_MATCH_MIN_M, cls.LANE_AHEAD_MATCH_RATIO * target)
    return best if best is not None and best_error <= tolerance else None

  @staticmethod
  def toll_fee_won(guidance):
    """Explicit KRW fee of this guidance point; do not infer from unrelated numbers."""
    if not isinstance(guidance, dict):
      return None
    value = guidance.get("toll_fee_won")
    if isinstance(value, bool):
      return None
    fee = _number(value, -1.0)
    # The verified HUD encoding is 16-bit tens of won with unit 1.
    if not math.isfinite(fee) or fee <= 0 or fee > 655340 or fee % 10 != 0:
      return None
    return int(fee)

  def update(self):
    now = time.monotonic()
    if now - self.last_read < 0.20:
      return self.state
    self.last_read = now
    try:
      # 파일이 그대로면 다시 파싱하지 않는다. 안내가 끊기거나 정차로 갱신이
      # 멈춘 구간에서 큰 JSON 을 반복해 읽던 비용이 사라진다.
      # (remote_hud._read_navi_summary 와 같은 방식)
      stat = os.stat(self.state_file)
      signature = (getattr(stat, "st_mtime_ns", int(stat.st_mtime * 1e9)), stat.st_size)
      if signature != self.file_signature:
        # plannerd reads the guide file from both DesireHelper and the
        # longitudinal planner; parse each written version once per process.
        shared = _SHARED_ROOTS.get(self.state_file)
        if shared is not None and shared[0] == signature:
          root = shared[1]
        else:
          with open(self.state_file, "r") as f:
            root = json.load(f)
          if not isinstance(root, dict):
            raise ValueError("navigation state must be an object")
          _SHARED_ROOTS[self.state_file] = (signature, root)
        self.cached_root = root
        self.file_signature = signature
      # Reuse the parsed payload, not its freshness decision. A silent sender
      # must expire even when the file has not changed. Check each stream so
      # fresh camera data cannot keep stale turn/lane guidance alive.
      root = self.cached_root
      stream_times = root.get("stream_updated_at_ms") or {}
      guidance_updated_at = stream_times.get("guidance_current", root.get("updated_at_ms"))
      age = time.time() - _number(guidance_updated_at, 0.0) / 1000.0
      guidance_fresh = -5.0 <= age <= STALE_TIMEOUT

      status = root.get("navigation_status") or {}
      off_route = bool(_first(status, ("off_route", "offRoute"), False))
      # Match carrot-wip control semantics: guidance_active is informational.
      # A present guidance item remains usable unless navigation reports that
      # the vehicle is actually off route.
      guidance_blocked = off_route

      self.state = self.guidance_state(
        root.get("guidance_current") or {}, guidance_fresh and not guidance_blocked)
      self.state["off_route"] = off_route
      # Stream freshness alone (stock HUD TBT also shows straight/arrival guidance).
      self.state["guidance_fresh"] = guidance_fresh and not guidance_blocked
      # Guidance stream alive at all, also while off route (stock HUD "경로 탐색 중").
      self.state["guidance_stream_fresh"] = guidance_fresh
      route_updated_at = stream_times.get("route", guidance_updated_at)
      vehicle_updated_at = stream_times.get("vehicle", guidance_updated_at)
      route_age = time.time() - _number(route_updated_at, 0.0) / 1000.0
      vehicle_age = time.time() - _number(vehicle_updated_at, 0.0) / 1000.0
      route_state = root.get("route")
      vehicle_state = root.get("vehicle")
      # Missing streams used to inherit guidance_current's timestamp and made
      # route_fresh true even though no route/vehicle payload had ever arrived.
      # Proactive lane preparation must fail closed on that partial connection.
      self.state["route_fresh"] = (-5.0 <= route_age <= STALE_TIMEOUT and
                                   -5.0 <= vehicle_age <= STALE_TIMEOUT and
                                   isinstance(route_state, dict) and
                                   isinstance(vehicle_state, dict) and
                                   not guidance_blocked)
      self.state["route"] = route_state
      self.state["vehicle"] = vehicle_state
      lane_updated_at = stream_times.get("lane_current", guidance_updated_at)
      lane_age = time.time() - _number(lane_updated_at, 0.0) / 1000.0
      lane_current = root.get("lane_current")
      self.state["lane_fresh"] = (-5.0 <= lane_age <= STALE_TIMEOUT and
                                  isinstance(lane_current, dict) and
                                  not guidance_blocked)
      self.state["lane_current"] = lane_current if self.state["lane_fresh"] else None
      lane_ahead = root.get("lane_ahead")
      lane_ahead_updated_at = stream_times.get("lane_ahead", lane_updated_at)
      lane_ahead_age = time.time() - _number(lane_ahead_updated_at, 0.0) / 1000.0
      # TMAP sends lane_ahead as a list (up to 4 lane points ahead); pick the
      # one for the next maneuver below, once its distance is known.
      lane_ahead_ok = (-5.0 <= lane_ahead_age <= STALE_TIMEOUT and
                       isinstance(lane_ahead, (dict, list)) and not guidance_blocked)
      speed_state = root.get("speed") or {}
      speed_updated_at = stream_times.get("speed", root.get("updated_at_ms"))
      speed_age = time.time() - _number(speed_updated_at, 0.0) / 1000.0
      self.state["speed_fresh"] = (-5.0 <= speed_age <= STALE_TIMEOUT and
                                   isinstance(speed_state, dict) and
                                   not off_route)
      self.state["speed"] = speed_state if self.state["speed_fresh"] else None
      signal_updated_at = stream_times.get("traffic_signal")
      signal_age = time.time() - _number(signal_updated_at, 0.0) / 1000.0
      self.state["signal"] = self.signal_state(
        root.get("traffic_signal"),
        signal_updated_at is not None and -5.0 <= signal_age <= SIGNAL_STALE_TIMEOUT and not off_route,
        self.state)
      self.state["road_limit_kph"] = _number(_first(
        speed_state, ("road_limit_kph", "limit_speed", "roadLimitKph",
                      "section_speed_limit_kph", "sectionSpeedLimitKph")), 0.0)

      # c3-style look-ahead: longitudinal control may prepare for the maneuver
      # after the current one, but steering continues to use current guidance only.
      next_updated_at = stream_times.get("guidance_next", guidance_updated_at)
      next_age = time.time() - _number(next_updated_at, 0.0) / 1000.0
      next_fresh = -5.0 <= next_age <= STALE_TIMEOUT and not guidance_blocked
      next_state = self.guidance_state(root.get("guidance_next") or {}, next_fresh)
      self.state["next"] = next_state if next_state["fresh"] else None
      selected_ahead = self.select_lane_ahead(lane_ahead, self.state["distance"],
                                              self.state["next"]) if lane_ahead_ok else None
      self.state["lane_ahead_fresh"] = selected_ahead is not None
      self.state["lane_ahead"] = selected_ahead
    except (IOError, OSError, ValueError, TypeError):
      self.file_signature = None
      self.cached_root = None
      self.state = self.empty_state()
    return self.state

  @staticmethod
  def speed_events(state):
    """Return fresh 7714 camera/bump and section inputs for CruiseHelper."""
    result = {"camera": None, "section": None}
    if not isinstance(state, dict) or not state.get("speed_fresh", False) or state.get("off_route", False):
      return result

    speed = state.get("speed")
    if not isinstance(speed, dict):
      return result

    section = speed.get("section")
    if isinstance(section, dict):
      section_active = bool(_first(section, ("active", "section_active", "sectionActive"), False))
      section_suspended = bool(_first(section, ("suspended", "section_suspended", "sectionSuspended"), False))
      section_off_route = bool(_first(section, ("off_route", "offRoute"), False))
      section_limit = _number(_first(section, (
        "speed_limit_kph", "limit_kph", "section_speed_limit_kph", "sectionSpeedLimitKph")), 0.0)
      section_distance = _number(_first(section, (
        "remaining_distance_m", "distance_m", "section_remaining_distance_m", "sectionRemainingDistanceM")), -1.0)
      # Display only (HUD); 0 when the app does not report it.
      section_average = max(0.0, _number(_first(section, (
        "average_speed_kph", "section_average_speed_kph", "sectionAverageSpeedKph",
        # TMAP (patched CarrotUiStateData and the tmap_xposed module) names it average_kph.
        "average_kph")), 0.0))
      if section_active and not section_suspended and not section_off_route and section_limit > 0.0 and section_distance > 0.0:
        result["section"] = {"distance": section_distance, "limit": section_limit,
                             "average": section_average}

    primary = speed.get("sdi")
    if not isinstance(primary, dict):
      primary = speed
    sdi_type = int(_number(_first(primary, ("type", "sdi_type", "sdiType")), -1))
    sdi_distance = _number(_first(primary, ("distance_m", "sdi_distance_m", "sdiDistanceM")), -1.0)
    sdi_limit = _number(_first(primary, ("speed_limit_kph", "limit_kph", "sdi_speed_limit_kph", "sdiSpeedLimitKph")), 0.0)
    block_type = int(_number(_first(primary, ("block_type", "sdi_block_type", "sdiBlockType")), -1))
    block_distance = _number(_first(primary, ("block_distance_m", "sdi_block_distance_m", "sdiBlockDistanceM")), -1.0)
    block_limit = _number(_first(primary, ("block_speed_kph", "sdi_block_speed_kph", "sdiBlockSpeedKph")), 0.0)

    if result["section"] is None and block_type in (2, 3) and block_distance > 0.0:
      limit = block_limit if block_limit > 0.0 else sdi_limit
      if limit > 0.0:
        result["section"] = {"distance": block_distance, "limit": limit, "average": 0.0}

    # An explicit/legacy block section owns the speed event, matching
    # carrot-wip's section-first projection instead of applying it twice as a
    # camera and a section.
    if result["section"] is None and sdi_type >= 0 and sdi_distance > 0.0 and \
       (sdi_limit > 0.0 or sdi_type == 22):
      result["camera"] = {"type": sdi_type, "distance": sdi_distance, "limit": sdi_limit}
      if primary.get("rear", False):
        result["camera"]["rear"] = True
    elif result["section"] is None:
      secondary = speed.get("sdi_secondary")
      if isinstance(secondary, dict):
        secondary_type = int(_number(_first(secondary, ("type", "sdi_type", "sdiType")), -1))
        secondary_distance = _number(_first(secondary, ("distance_m", "sdi_distance_m", "sdiDistanceM")), -1.0)
        secondary_limit = _number(_first(secondary, ("speed_limit_kph", "limit_kph", "sdi_speed_limit_kph", "sdiSpeedLimitKph")), 0.0)
        # Naver may send a non-speed safety notice first and a camera second.
        # Apply the same eligibility check as the primary event so that the
        # second camera reaches both the HUD and CruiseHelper. Never promote
        # an informational notice without a limit into a camera.
        if secondary_type >= 0 and secondary_distance > 0.0 and \
           (secondary_limit > 0.0 or secondary_type == 22):
          result["camera"] = {"type": secondary_type, "distance": secondary_distance,
                              "limit": secondary_limit}
          if secondary.get("rear", False):
            result["camera"]["rear"] = True
    return result

  @staticmethod
  def classify(turn_type, text=""):
    if turn_type in TURN_LEFT:
      return "turn", -1
    if turn_type in TURN_RIGHT:
      return "turn", 1
    if turn_type in FORK_LEFT:
      return "fork", -1
    if turn_type in FORK_RIGHT:
      return "fork", 1
    if turn_type in UTURN:
      return "uturn", -1
    if turn_type in ROTARY:
      return "rotary", 0
    lower = text.lower()
    if "유턴" in lower or "u-turn" in lower or "uturn" in lower:
      return "uturn", -1
    if any(word in lower for word in ("좌회전", "왼쪽", "left")):
      return ("fork" if any(word in lower for word in ("분기", "진출", "fork")) else "turn"), -1
    if any(word in lower for word in ("우회전", "오른쪽", "right")):
      return ("fork" if any(word in lower for word in ("분기", "진출", "fork")) else "turn"), 1
    return "none", 0

  @staticmethod
  def camera_lane_position(model_data):
    """Camera ego lane / lane count. Shared with the HUD (lane_count.py)."""
    return lane_count.camera_lane_position(model_data)

  @staticmethod
  def camera_lane_estimate(model_data):
    """(camera_lane_position, reason) from one estimate (lane_count.py)."""
    return lane_count.estimate(model_data)

  @staticmethod
  def _lat_lon(point):
    if not isinstance(point, dict):
      return None
    lat = _number(_first(point, ("lat", "latitude", "y")), 0.0)
    lon = _number(_first(point, ("lon", "lng", "longitude", "x")), 0.0)
    if not (-90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0) or \
       abs(lat) < 1e-6 or abs(lon) < 1e-6:
      return None
    return lat, lon

  @classmethod
  def _local_route_points(cls, state, max_distance=ROUTE_LOOKAHEAD_M):
    """Return only the route window around and ahead of the vehicle.

    Long TMAP routes can contain thousands of points. A bounded coarse search
    locates the vehicle, then at most ROUTE_WINDOW_POINT_LIMIT nearby points
    are converted to metres and clipped to the requested look-ahead distance.
    """
    route = state.get("route") if isinstance(state, dict) else None
    vehicle = cls._lat_lon(state.get("vehicle")) if isinstance(state, dict) else None
    if not isinstance(route, dict) or vehicle is None:
      return None
    # Naver also sends polyline_near: the route at full resolution from the car to ~800 m
    # ahead. Its whole-route polyline is thinned to 500 points, which can cut a junction's
    # corner on a long route, so the near window is preferred whenever it is present.
    raw_points = route.get("polyline_near")
    if not isinstance(raw_points, list) or len(raw_points) < 5:
      raw_points = route.get("polyline")
    if not isinstance(raw_points, list) or len(raw_points) < 5:
      return None

    lat0, lon0 = vehicle
    cos_lat = max(0.1, math.cos(math.radians(lat0)))
    stride = max(1, int(math.ceil(len(raw_points) / float(ROUTE_COARSE_SAMPLE_LIMIT))))
    coarse_indices = list(range(0, len(raw_points), stride))
    if coarse_indices[-1] != len(raw_points) - 1:
      coarse_indices.append(len(raw_points) - 1)

    coarse_nearest = None
    for index in coarse_indices:
      point = cls._lat_lon(raw_points[index])
      if point is None:
        continue
      lat, lon = point
      x = math.radians(lon - lon0) * EARTH_RADIUS_M * cos_lat
      y = math.radians(lat - lat0) * EARTH_RADIUS_M
      distance_sq = x * x + y * y
      if coarse_nearest is None or distance_sq < coarse_nearest[0]:
        coarse_nearest = (distance_sq, index)
    if coarse_nearest is None or coarse_nearest[0] > 100.0 ** 2:
      return None

    # Include two coarse strides behind the candidate so the exact nearest
    # segment is still present even when the polyline is densely sampled.
    coarse_index = coarse_nearest[1]
    start = max(0, coarse_index - 2 * stride - 2)
    end = min(len(raw_points), coarse_index + ROUTE_WINDOW_POINT_LIMIT)
    points = []
    for raw in raw_points[start:end]:
      point = cls._lat_lon(raw)
      if point is not None:
        lat, lon = point
        points.append((math.radians(lon - lon0) * EARTH_RADIUS_M * cos_lat,
                       math.radians(lat - lat0) * EARTH_RADIUS_M))
    if len(points) < 5:
      return None

    best = None
    for i in range(len(points) - 1):
      p0, p1 = points[i], points[i + 1]
      dx, dy = p1[0] - p0[0], p1[1] - p0[1]
      length_sq = dx * dx + dy * dy
      if length_sq < 0.25:
        continue
      ratio = max(0.0, min(1.0, -(p0[0] * dx + p0[1] * dy) / length_sq))
      projected = (p0[0] + ratio * dx, p0[1] + ratio * dy)
      distance_sq = projected[0] ** 2 + projected[1] ** 2
      if best is None or distance_sq < best[0]:
        best = (distance_sq, i, projected)
    if best is None or best[0] > 25.0 ** 2:
      return None

    _, nearest_segment, projected = best
    route_points = [projected]
    cumulative = [0.0]
    max_distance = max(25.0, min(ROUTE_LOOKAHEAD_M, float(max_distance)))
    for point in points[nearest_segment + 1:]:
      gap = math.hypot(point[0] - route_points[-1][0], point[1] - route_points[-1][1])
      if gap < 0.5:
        continue
      route_points.append(point)
      cumulative.append(cumulative[-1] + gap)
      if cumulative[-1] >= max_distance:
        break
    return (route_points, cumulative) if len(route_points) >= 5 else None

  @staticmethod
  def _interp(value, breakpoints, values):
    if value <= breakpoints[0]:
      return values[0]
    for i in range(1, len(breakpoints)):
      if value <= breakpoints[i]:
        span = breakpoints[i] - breakpoints[i - 1]
        ratio = (value - breakpoints[i - 1]) / span if span > 0.0 else 0.0
        return values[i - 1] + ratio * (values[i] - values[i - 1])
    return values[-1]

  @classmethod
  def map_steering_blend(cls, speed_kph, maximum=0.60,
                         full_speed_kph=20.0, zero_speed_kph=50.0):
    """Return a low-speed-only blend for TMAP steering assistance."""
    maximum = max(0.0, min(1.0, float(maximum)))
    full_speed_kph = max(0.0, float(full_speed_kph))
    zero_speed_kph = max(full_speed_kph + 1.0, float(zero_speed_kph))
    speed_factor = cls._interp(max(0.0, float(speed_kph)),
                               [full_speed_kph, zero_speed_kph], [1.0, 0.0])
    return maximum * speed_factor

  @classmethod
  def map_curve_speed_kph(cls, state, v_ego_kph, speed_factor=0.9,
                          lower_limit_kph=30.0, decel=1.2):
    """Calculate carrot-wip-style general-road curve speed from Tmap polyline."""
    if not isinstance(state, dict) or not state.get("route_fresh", False):
      return None
    local_route = cls._local_route_points(state, 350.0)
    if local_route is None:
      return None
    points, cumulative = local_route
    if cumulative[-1] < 80.0:
      return None

    samples = []
    segment = 1
    distance = 0.0
    while distance <= min(cumulative[-1], 300.0):
      while segment < len(cumulative) and cumulative[segment] < distance:
        segment += 1
      if segment >= len(cumulative):
        break
      d0, d1 = cumulative[segment - 1], cumulative[segment]
      ratio = (distance - d0) / (d1 - d0) if d1 > d0 else 0.0
      p0, p1 = points[segment - 1], points[segment]
      samples.append((p0[0] + ratio * (p1[0] - p0[0]),
                      p0[1] + ratio * (p1[1] - p0[1])))
      distance += 10.0
    if len(samples) < 9:
      return None

    speeds = []
    sample_gap = 4
    road_limit = max(0.0, float(state.get("road_limit_kph", 0.0)))
    for i in range(len(samples) - sample_gap * 2):
      p1, p2, p3 = samples[i], samples[i + sample_gap], samples[i + sample_gap * 2]
      v1 = (p2[0] - p1[0], p2[1] - p1[1])
      v2 = (p3[0] - p2[0], p3[1] - p2[1])
      len1, len2 = math.hypot(*v1), math.hypot(*v2)
      curvature = 0.0 if len1 * len2 == 0.0 else \
                  (v1[0] * v2[1] - v1[1] * v2[0]) / (len1 * len2 * len1)
      speed = cls._interp(abs(curvature), MAP_CURVE_BP, MAP_CURVE_SPEED_KPH)
      if abs(curvature) < 0.02 and road_limit > 0.0:
        speed = max(speed, road_limit)
      speeds.append(speed)
    if not speeds:
      return None

    decel = max(0.1, min(3.0, float(decel)))
    accel_kph = decel * 3.6
    output = [0.0] * len(speeds)
    output[-1] = speeds[-1]
    wait_time = 0.0
    for i in range(len(speeds) - 2, -1, -1):
      target = speeds[i]
      next_speed = output[i + 1]
      if target < next_speed:
        wait_time = -(max(0.0, float(v_ego_kph) - target) / accel_kph)
      interval = 10.0 / (next_speed / 3.6) if next_speed > 0.0 else 0.0
      apply_time = min(interval, max(0.0, interval + wait_time))
      output[i] = min(target, next_speed + accel_kph * apply_time)
      wait_time += min(2.0, interval)

    return max(float(lower_limit_kph), output[0] * float(speed_factor))

  def cached_map_curve_speed_kph(self, state, v_ego_kph, speed_factor=0.9,
                                 lower_limit_kph=30.0, decel=1.2, now=None):
    """Run the route-polyline calculation at most 5 Hz and reuse its result."""
    now = time.monotonic() if now is None else float(now)
    if now - self.last_map_curve_calc < MAP_CURVE_UPDATE_INTERVAL:
      return self.map_curve_speed_cache

    self.last_map_curve_calc = now
    self.map_curve_speed_cache = self.map_curve_speed_kph(
      state, v_ego_kph, speed_factor, lower_limit_kph, decel)
    return self.map_curve_speed_cache

  @classmethod
  def route_curvature_profile(cls, state, sample_distances, max_curvature=0.06):
    """Return a signed TMAP curvature profile ahead of the vehicle.

    The absolute map position is deliberately discarded. TMAP's centre-line
    can be several metres away from the camera path, so lateral control uses
    only the route shape and keeps the model path as its positional anchor.
    """
    if not isinstance(state, dict) or not state.get("route_fresh", False) or \
       not state.get("fresh", False) or state.get("kind") not in ("turn", "uturn"):
      return None
    direction = int(_number(state.get("direction"), 0))
    if direction not in (-1, 1):
      return None
    requested = [max(0.0, float(distance)) for distance in sample_distances]
    if not requested:
      return None
    local_route = cls._local_route_points(state, max(80.0, max(requested) + 20.0))
    if local_route is None:
      return None
    route_points, cumulative = local_route
    if cumulative[-1] < min(25.0, max(requested) + 5.0):
      return None

    def point_at(distance):
      distance = max(0.0, min(float(distance), cumulative[-1]))
      segment = 1
      while segment < len(cumulative) and cumulative[segment] < distance:
        segment += 1
      if segment >= len(cumulative):
        return route_points[-1]
      d0, d1 = cumulative[segment - 1], cumulative[segment]
      ratio = (distance - d0) / (d1 - d0) if d1 > d0 else 0.0
      p0, p1 = route_points[segment - 1], route_points[segment]
      return (p0[0] + ratio * (p1[0] - p0[0]),
              p0[1] + ratio * (p1[1] - p0[1]))

    expected_sign = 1.0 if direction < 0 else -1.0
    max_curvature = max(0.005, min(0.08, float(max_curvature)))
    half_window = 6.0
    profile = []
    for distance in requested:
      before = point_at(max(0.0, distance - half_window))
      centre = point_at(distance)
      after = point_at(min(cumulative[-1], distance + half_window))
      a = math.hypot(centre[0] - before[0], centre[1] - before[1])
      b = math.hypot(after[0] - centre[0], after[1] - centre[1])
      c = math.hypot(after[0] - before[0], after[1] - before[1])
      cross = ((centre[0] - before[0]) * (after[1] - before[1]) -
               (centre[1] - before[1]) * (after[0] - before[0]))
      curvature = 0.0 if a * b * c < 1e-3 else 2.0 * cross / (a * b * c)
      # A route kink in the opposite direction must never make NOO steer
      # across the instructed turn. Small map noise is ignored as well.
      if curvature * expected_sign <= 0.0 or abs(curvature) < 0.002:
        curvature = 0.0
      profile.append(max(-max_curvature, min(max_curvature, curvature)))

    # One-pass smoothing removes polyline vertices while retaining the turn's
    # location. Require meaningful curvature before enabling map assistance.
    if len(profile) >= 3:
      profile = ([profile[0]] +
                 [0.25 * profile[i - 1] + 0.5 * profile[i] + 0.25 * profile[i + 1]
                  for i in range(1, len(profile) - 1)] +
                 [profile[-1]])
    return profile if max(abs(value) for value in profile) >= 0.004 else None

  @staticmethod
  def integrate_curvature_profile(curvatures, distances, max_heading=math.radians(85.0)):
    """Integrate route curvature into a vehicle-relative path and heading."""
    if len(curvatures) != len(distances) or not curvatures:
      return None
    y_values = [0.0]
    headings = [0.0]
    for i in range(1, len(curvatures)):
      ds = max(0.0, float(distances[i]) - float(distances[i - 1]))
      curvature = 0.5 * (float(curvatures[i - 1]) + float(curvatures[i]))
      mid_heading = headings[-1] + 0.5 * curvature * ds
      y_values.append(y_values[-1] + math.sin(mid_heading) * ds)
      headings.append(max(-max_heading, min(max_heading, headings[-1] + curvature * ds)))
    return y_values, headings

  def cached_route_curvature_profile(self, state, sample_distances, max_curvature=0.06, now=None):
    """Limit route geometry processing to the same 5 Hz as navigation input."""
    now = time.monotonic() if now is None else float(now)
    if now - self.last_route_curvature_calc < MAP_CURVE_UPDATE_INTERVAL:
      return self.route_curvature_cache
    self.last_route_curvature_calc = now
    self.route_curvature_cache = self.route_curvature_profile(
      state, sample_distances, max_curvature=max_curvature)
    return self.route_curvature_cache

  @staticmethod
  def turn_start_distance(state, v_ego):
    """Shared boundary between turn-lane preparation and the turn desire."""
    # carrot-wip: 들어갈 도로 폭 5→10 m 에 43→60 m. 폭을 모르면(네이버·카카오) 속도 기준.
    road_width = float(state.get("next_road_width", 0.0) or 0.0)
    if road_width > 0.0:
      trigger_distance = 43.0 + (60.0 - 43.0) * min(1.0, max(0.0, (road_width - 5.0) / 5.0))
    else:
      trigger_distance = max(45.0, min(60.0, v_ego * 4.0))
    return trigger_distance

  @classmethod
  def steering_request(cls, state, v_ego):
    if not state["fresh"] or state["kind"] not in ("turn", "uturn"):
      return 0
    if 3.0 <= state["distance"] <= cls.turn_start_distance(state, v_ego) and v_ego <= 60.0 / 3.6:
      return state["direction"]
    return 0

  @staticmethod
  def maneuver_target_kph(state, target_kph):
    """Derive maneuver targets from NooTurnSpeed without raising its limit.

    Ordinary turns retain the existing setting. Explicit sharp turns use 80%,
    roundabouts 90%, and U-turns 60%, with a 10 km/h lower bound. These are
    tuning defaults, not a guarantee of a suitable speed for every junction.
    """
    base = max(20.0, min(60.0, float(target_kph)))
    kind = state.get("kind")
    factor = 0.6 if kind == "uturn" else 0.9 if kind == "rotary" else \
             0.8 if kind == "turn" and state.get("sharp_turn", False) else 1.0
    return max(10.0, base * factor)

  @classmethod
  def speed_limit_kph(cls, state, target_kph=30.0, end_time=6.0, decel=1.2):
    if not state["fresh"] or state["kind"] not in ("turn", "uturn", "rotary"):
      return None
    distance = state["distance"]
    if distance < 0.0 or distance > 350.0:
      return None
    target_kph = cls.maneuver_target_kph(state, target_kph)
    end_time = max(2.0, min(12.0, float(end_time)))
    target_mps = target_kph / 3.6
    braking_distance = max(0.0, distance - target_mps * end_time)
    return min(250.0, math.sqrt(target_mps ** 2 + 2.0 * decel * braking_distance) * 3.6)

  @classmethod
  def speed_limits_kph(cls, state, target_kph=30.0, end_time=6.0, decel=1.2):
    """Return current and next-maneuver limits without allowing next guidance to steer."""
    current = cls.speed_limit_kph(state, target_kph, end_time, decel)
    next_state = state.get("next") if isinstance(state, dict) else None
    following = cls.speed_limit_kph(next_state, target_kph, end_time, decel) \
      if isinstance(next_state, dict) else None
    return current, following
