"""
g_blinker's NavigationRouteData (selfdrive/controls/lib/navigation_route.py), the parts the stock-HUD M-CAN output
(s20/hud/mcan_hud.py) reads: guidance / next / lanes / speed events / signal, from s20navid's guide file (same layout
as g_blinker's carrot_navi_server: one key per stream, updated_at_ms, stream_updated_at_ms). Map curvature, pose trust
and lane count are left out (the S20 has no NOO yet). Copied unchanged otherwise, so its tests and fixes carry over.
"""
import json
import math
import os
import time

STATE_FILE = os.path.join(os.getenv("S20_NAVI_DIR", "/dev/shm"), "s20navi_guide.json")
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
