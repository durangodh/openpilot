# s20: g_blinker selfdrive/controls/lib/navigation_noo.py copied verbatim; only imports, file paths and master enum names (log.LateralPlan.X -> log.X) changed.
import math

from s20.glb import lane_count


class NavigationLaneChangeController:
  """Fail-closed map lane planner for Navigation on Openpilot.

  It never treats a provider's current_lane as the ego lane. Naver in
  particular publishes its recommended lane in that field. The ego lane comes
  from modelV2 geometry, while available[] supplies only the set of route-
  compatible lanes. One adjacent lane is requested at a time.
  """

  MIN_DISTANCE = 50.0
  MAX_DISTANCE = 1200.0
  CARROT_PREPARE_MIN_DISTANCE = 45.0
  CARROT_PREPARE_SPEED_BP = (30.0, 50.0, 100.0)
  CARROT_PREPARE_DISTANCE_BP = (160.0, 200.0, 350.0)
  # Highway exits (2026-11-21): a fork on a road of HIGHWAY_SPEED_KPH or more starts preparing
  # earlier, HIGHWAY_LANE_M per lane still to move plus HIGHWAY_BASE_M, never beyond
  # highway_prepare_m (NooHighwayPrepare, metres, 0 = off) and never closer than the normal window.
  HIGHWAY_SPEED_KPH = 80.0
  HIGHWAY_LANE_M = 300.0
  HIGHWAY_BASE_M = 200.0
  CONFIRM_FRAMES = 6        # 0.3 s at model rate
  # 자차 차선 확률 하한. camera_lane_position 과 같은 값을 쓴다.
  LANE_CONF_MIN = lane_count.LANE_PROB_MIN
  LANE_UPDATE_FRAMES = 40   # fail closed after 2 s without camera confirmation

  def __init__(self):
    self.highway_prepare_m = 0.0
    self.reset()

  def reset(self):
    self.event_key = None
    self.canceled = False
    self.completed = False
    self.open_count = {-1: 0, 1: 0}
    self.requested_direction = 0
    self.finishing_seen = False
    self.waiting_from_lane = 0
    self.waiting_frames = 0
    self.current_lane = 0
    self.target_lane = 0
    self.lane_count = 0
    self.plan_missing_frames = 0
    self.reason = "no_plan"

  @staticmethod
  def _ints(value, count):
    if not isinstance(value, list) or len(value) < count:
      return None
    try:
      return [int(value[index]) for index in range(count)]
    except (TypeError, ValueError):
      return None

  @staticmethod
  def _resolve_current_lane(ego_lane, route_count):
    """Camera ego lane renumbered against the route lane count (shared with the HUD)."""
    return lane_count.resolve_current_lane(ego_lane, route_count)

  @staticmethod
  def _interp(value, breakpoints, values):
    value = float(value)
    if value <= breakpoints[0]:
      return float(values[0])
    for index in range(1, len(breakpoints)):
      if value <= breakpoints[index]:
        span = float(breakpoints[index] - breakpoints[index - 1])
        ratio = (value - breakpoints[index - 1]) / span if span > 0.0 else 0.0
        return float(values[index - 1] + ratio * (values[index] - values[index - 1]))
    return float(values[-1])

  @classmethod
  def carrot_prepare_distance(cls, state, v_ego=0.0):
    """carrot-wip's 160/200/350 m preparation window.

    Prefer the current road limit.  When it is absent, vehicle speed is a
    conservative proxy so the active window still opens without guessing a
    fixed high-speed distance.
    """
    try:
      road_kph = float(state.get("road_limit_kph", 0.0))
    except (AttributeError, TypeError, ValueError):
      road_kph = 0.0
    if not math.isfinite(road_kph) or road_kph <= 0.0:
      road_kph = max(30.0, min(100.0, float(v_ego) * 3.6))
    return cls._interp(road_kph, cls.CARROT_PREPARE_SPEED_BP,
                       cls.CARROT_PREPARE_DISTANCE_BP)

  @classmethod
  def highway_prepare_distance(cls, state, v_ego, lanes_to_move, limit_m):
    """Earlier preparation window for a highway exit (fork), or 0 when it does not apply."""
    try:
      limit_m = float(limit_m)
      lanes_to_move = int(lanes_to_move)
    except (TypeError, ValueError):
      return 0.0
    if not isinstance(state, dict) or state.get("kind") != "fork" or \
       not math.isfinite(limit_m) or limit_m <= 0.0 or lanes_to_move <= 0:
      return 0.0
    try:
      road_kph = float(state.get("road_limit_kph", 0.0))
    except (TypeError, ValueError):
      road_kph = 0.0
    if not math.isfinite(road_kph) or road_kph <= 0.0:
      road_kph = float(v_ego) * 3.6 if math.isfinite(v_ego) else 0.0
    if road_kph < cls.HIGHWAY_SPEED_KPH:
      return 0.0
    return min(limit_m, cls.HIGHWAY_BASE_M + cls.HIGHWAY_LANE_M * lanes_to_move)

  @classmethod
  def turn_pocket_direction(cls, state, v_ego):
    """carrot-rust's `atc left/right` phase, never a fork or next turn.

    This is preparation intent only. A missing/closed lane may keep the
    signal waiting but must never authorise a lane-change desire.
    """
    from s20.glb.navigation_route import NavigationRouteData
    if not isinstance(state, dict) or not state.get("fresh", False) or \
       state.get("off_route", False) or state.get("kind") != "turn":
      return 0
    direction = state.get("direction", 0)
    distance = state.get("distance", -1.0)
    if direction not in (-1, 1) or not isinstance(distance, (int, float)) or \
       not math.isfinite(distance) or not math.isfinite(v_ego):
      return 0
    start = NavigationRouteData.turn_start_distance(state, v_ego)
    return direction if start < distance <= cls.carrot_prepare_distance(state, v_ego) else 0

  @classmethod
  def _carrot_direction_plan(cls, state, ego_lane, v_ego, highway_m=0.0):
    """Fallback lane preparation using carrot's maneuver direction (turn, U-turn, fork).

    This is intentionally available only when TMAP supplied no lane guidance.
    Camera geometry still owns ego-lane position, and DesireHelper still gates
    the request with road edge, BSD and a continuous-open confirmation.
    """
    # carrot-wip 처럼 분기(fork)도 차로 안내가 없으면 분기 방향으로 한 차선씩 미리 옮긴다
    # (2026-10-15 요청). 이미 그쪽 끝 차선이면 아래에서 direction 0 으로 머문다.
    if not state.get("fresh", False) or state.get("kind") not in ("turn", "uturn", "fork"):
      return None
    try:
      direction = int(state.get("direction", 0))
      distance = float(state.get("distance", -1.0))
      count = int(ego_lane.get("count", 0))
      current = int(ego_lane.get("current", 0))
      confidence = float(ego_lane.get("confidence", 0.0))
    except (AttributeError, TypeError, ValueError):
      return None
    if direction not in (-1, 1) or not math.isfinite(distance) or \
       confidence < cls.LANE_CONF_MIN or not 2 <= count <= 8 or not 1 <= current <= count:
      return None
    lanes_to_edge = count - current if direction > 0 else current - 1
    prepare_distance = max(cls.carrot_prepare_distance(state, v_ego),
                           cls.highway_prepare_distance(state, v_ego, lanes_to_edge, highway_m))
    if distance < cls.CARROT_PREPARE_MIN_DISTANCE or distance > prepare_distance:
      return None
    target = current + direction
    if target < 1 or target > count:
      target = current
      direction = 0
    return {"count": count, "current": current, "target": target,
            "direction": direction, "distance": distance,
            "recommended": [target], "source": "carrot_prepare",
            "maneuver_direction": int(state.get("direction", 0)),
            "turn_type": int(state.get("turn_type", -1)),
            "prepare_distance": prepare_distance}

  @staticmethod
  def _next_vehicle_distance(state, following):
    """Distance from the vehicle to the next maneuver, the same for every app.

    The next item's segment (TMAP display_distance_m, Naver/Kakao distance_m)
    is measured from the current maneuver, so add the current distance.
    """
    if not isinstance(following, dict):
      return -1.0
    try:
      current = float(state.get("distance", -1.0))
      segment = float(following.get("segment", -1.0))
    except (TypeError, ValueError):
      return -1.0
    if not (math.isfinite(current) and math.isfinite(segment)) or current < 0.0 or segment < 0.0:
      return -1.0
    return current + segment

  @classmethod
  def _next_prepare_plan(cls, state, following, current_plan, next_distance, v_ego):
    """Move one lane toward the next turn, never out of the current lanes.

    Used only when the vehicle is already in a lane the current maneuver
    allows and there is no lane guidance for the next maneuver.
    """
    if current_plan.get("direction", 0) != 0 or state.get("kind") == "fork":
      return None
    if not isinstance(following, dict) or not following.get("fresh", False) or \
       following.get("kind") not in ("turn", "uturn", "fork"):
      return None
    try:
      direction = int(following.get("direction", 0))
    except (TypeError, ValueError):
      return None
    if direction not in (-1, 1) or not math.isfinite(next_distance):
      return None
    if next_distance < cls.CARROT_PREPARE_MIN_DISTANCE or \
       next_distance > cls.carrot_prepare_distance(state, v_ego):
      return None
    current = int(current_plan["current"])
    target = current + direction
    if target not in current_plan.get("recommended", []):
      return None
    return {"count": int(current_plan["count"]), "current": current, "target": target,
            "direction": direction, "distance": next_distance,
            "recommended": [target], "source": "next_prepare",
            "maneuver_direction": direction,
            "turn_type": int(following.get("turn_type", -1))}

  @classmethod
  def lane_plan(cls, state, ego_lane, v_ego=0.0, proactive=True, highway_m=0.0):
    # 차선계획은 경로 폴리라인(route/vehicle 스트림)을 쓰지 않는다. route_fresh 를
    # 필수로 걸면 티맵이 차로안내(lane_current)를 보내는데도 통째로 막혔다.
    if not isinstance(state, dict) or state.get("off_route", False):
      return None
    if not (state.get("route_fresh", False) or state.get("lane_fresh", False) or
            state.get("fresh", False)):
      return None
    if not isinstance(ego_lane, dict):
      return None
    try:
      current = int(ego_lane.get("current", 0))
      camera_count = int(ego_lane.get("count", 0))
      confidence = float(ego_lane.get("confidence", 0.0))
    except (TypeError, ValueError):
      return None
    if not 1 <= camera_count <= 8 or not 1 <= current <= camera_count or \
       confidence < cls.LANE_CONF_MIN:
      return None

    candidates = []
    lane_guidance_present = False
    if state.get("lane_fresh", False):
      lane_guidance_present = isinstance(state.get("lane_current"), dict)
      candidates.append(("current", state.get("lane_current"),
                         int(state.get("direction", 0)),
                         float(state.get("distance", -1.0)),
                         int(state.get("turn_type", -1))))
    following = state.get("next")
    next_distance = cls._next_vehicle_distance(state, following)
    ahead_lane_present = False
    # Finish the current fork before positioning for the next maneuver. Ahead
    # guidance must not pull a route-compatible lane across the current split.
    if state.get("kind") != "fork" and state.get("lane_ahead_fresh", False) and \
       isinstance(following, dict) and following.get("fresh", False):
      ahead_lane_present = isinstance(state.get("lane_ahead"), dict)
      lane_guidance_present = lane_guidance_present or ahead_lane_present
      candidates.append(("ahead", state.get("lane_ahead"),
                         int(following.get("direction", 0)),
                         next_distance,
                         int(following.get("turn_type", -1))))

    current_plan = None
    for source, lane, maneuver_direction, fallback_distance, turn_type in candidates:
      if not isinstance(lane, dict):
        continue
      try:
        count = int(lane.get("count", 0))
        lane_distance = float(lane.get("distance_m", fallback_distance))
      except (TypeError, ValueError):
        continue
      resolved_current = cls._resolve_current_lane(ego_lane, count)
      if resolved_current is None:
        continue
      available = cls._ints(lane.get("available"), count)
      if available is None:
        continue
      recommended = [index + 1 for index, value in enumerate(available) if value != 0]
      if not recommended:
        continue
      target = min(recommended, key=lambda value: (abs(value - resolved_current), value))
      direction = -1 if target < resolved_current else 1 if target > resolved_current else 0
      # TMAP lane numbering and the camera estimate are both left-to-right.
      # Reject payloads that would prepare on the opposite side of the explicit
      # maneuver instead of guessing across lanes.
      if maneuver_direction in (-1, 1) and direction and direction != maneuver_direction:
        continue
      distance = lane_distance if lane_distance > 0.0 else fallback_distance
      plan = {"count": count, "current": resolved_current, "target": target,
              "direction": direction, "distance": distance,
              "recommended": recommended, "source": source,
              "maneuver_direction": maneuver_direction, "turn_type": turn_type}
      if direction:
        return plan
      if source == "current":
        current_plan = plan
    # Kakao sends no lane guidance for the next maneuver; TMAP's and Naver's (module
    # 2026-11-21, from the route's lane points) can be missing too. Prepare for it within
    # the current maneuver's own lanes.
    if current_plan is not None and proactive and not ahead_lane_present:
      next_plan = cls._next_prepare_plan(state, following, current_plan, next_distance, v_ego)
      if next_plan is not None:
        return next_plan
    if current_plan is not None or lane_guidance_present or not proactive:
      return current_plan
    return cls._carrot_direction_plan(state, ego_lane, v_ego, highway_m)

  @staticmethod
  def _event_key(state, plan):
    return (str(plan.get("source", "current")), int(plan.get("turn_type", -1)),
            int(plan.get("maneuver_direction", 0)), int(plan["count"]),
            tuple(plan["recommended"]))

  def update(self, state, ego_lane, v_ego, left_open, right_open,
             driver_cancel=False, lane_change_started=False,
             lane_change_finished=False):
    self.reason = "no_plan"
    # Keep the virtual blinker asserted through both lane-change phases.  The
    # regular DesireHelper FSM needs it to finish fading lane lines back in.
    if self.requested_direction and (lane_change_started or lane_change_finished):
      if driver_cancel:
        self.canceled = True
        self.requested_direction = 0
        self.reason = "canceled"
        return 0
      self.finishing_seen = self.finishing_seen or lane_change_finished
      self.reason = "changing"
      return self.requested_direction

    plan = self.lane_plan(state, ego_lane, v_ego, proactive=True, highway_m=self.highway_prepare_m)
    if plan is None:
      data = state if isinstance(state, dict) else {}
      self.reason = ("canceled" if self.canceled or driver_cancel else
                     "off_route" if data.get("off_route") else
                     "stale" if not any(data.get(key) for key in
                                        ("fresh", "lane_fresh", "route_fresh")) else "no_plan")
      self.plan_missing_frames += 1
      self.open_count[-1] = 0
      self.open_count[1] = 0
      if driver_cancel:
        self.canceled = True
      # Without a plan the camera can never confirm a finished lane change, so
      # the request must be released here as well instead of staying latched
      # forever, and the wait that follows has to time out.
      if self.requested_direction and self.finishing_seen:
        self.requested_direction = 0
        self.finishing_seen = False
        if self.current_lane:
          self.waiting_from_lane = self.current_lane
          self.waiting_frames = 1
        else:
          self.canceled = True
        return 0
      if self.waiting_from_lane:
        self.waiting_frames += 1
        if self.waiting_frames >= self.LANE_UPDATE_FRAMES:
          self.canceled = True
          self.waiting_from_lane = 0
          self.waiting_frames = 0
      # Keep cancellation latched across short JSON/camera gaps, but retire the
      # event identity after a sustained gap. Otherwise a later maneuver with
      # the same turn type and recommended lanes inherits completed=True and
      # silently never requests its lane changes.
      if self.plan_missing_frames >= self.LANE_UPDATE_FRAMES and \
         not self.requested_direction and not self.waiting_from_lane:
        # Preserve canceled=True until a real next plan arrives. Clearing only
        # the identity here lets that next plan trigger reset(), while keeping
        # the controller visibly fail-closed throughout the missing-data gap.
        self.event_key = None
        self.completed = False
      return 0

    event_key = self._event_key(state, plan)
    if event_key != self.event_key:
      self.reset()
      self.event_key = event_key
    self.plan_missing_frames = 0

    if driver_cancel:
      self.canceled = True
    if self.canceled:
      self.reason = "canceled"
      return 0

    if self.requested_direction and self.finishing_seen:
      self.waiting_from_lane = self.current_lane
      self.waiting_frames = 1
      self.requested_direction = 0
      self.finishing_seen = False

    self.current_lane = plan["current"]
    self.target_lane = plan["target"]
    self.lane_count = plan["count"]
    if self.waiting_from_lane:
      self.reason = "confirm_lane"
      moved = ((self.current_lane < self.waiting_from_lane) if self.target_lane < self.waiting_from_lane
               else (self.current_lane > self.waiting_from_lane))
      if moved:
        self.waiting_from_lane = 0
        self.waiting_frames = 0
        self.open_count[-1] = 0
        self.open_count[1] = 0
        self.completed = self.current_lane == self.target_lane
        return 0
      else:
        self.waiting_frames += 1
        if self.waiting_frames >= self.LANE_UPDATE_FRAMES:
          self.canceled = True
        return 0

    direction = plan["direction"]
    if direction == 0:
      self.reason = "keep_lane"
      self.completed = True
      return 0
    if self.completed:
      self.reason = "completed"
      return 0

    distance = plan["distance"]
    lane_delta = abs(self.target_lane - self.current_lane)
    if plan.get("source") in ("carrot_prepare", "next_prepare"):
      minimum_distance = self.CARROT_PREPARE_MIN_DISTANCE
      action_distance = plan.get("prepare_distance", self.carrot_prepare_distance(state, v_ego))
    else:
      minimum_distance = self.MIN_DISTANCE
      action_distance = min(self.MAX_DISTANCE, max(300.0, float(v_ego) * 20.0,
                                                   200.0 * lane_delta))
      # Map lane guidance for a highway exit: the same earlier window as above.
      action_distance = max(action_distance, self.highway_prepare_distance(
        state, v_ego, lane_delta, self.highway_prepare_m))
    if not math.isfinite(distance) or distance < minimum_distance or distance > action_distance:
      self.open_count[-1] = 0
      self.open_count[1] = 0
      self.reason = ("no_plan" if not math.isfinite(distance) else
                     "too_close" if distance < minimum_distance else "too_far")
      return 0

    lane_open = left_open if direction < 0 else right_open
    self.open_count[direction] = self.open_count[direction] + 1 if lane_open else 0
    self.open_count[-direction] = 0
    if self.open_count[direction] < self.CONFIRM_FRAMES:
      self.reason = "confirm_open" if lane_open else "lane_blocked"
      return 0

    self.requested_direction = direction
    self.reason = "changing"
    return direction
