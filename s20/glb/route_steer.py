"""
g_blinker's NOO route steering (NooRouteSteer: 0 off, 1 display only, 2 steer; lateral_planner.py 2026-11-21) on
master, where controlsd follows the model's desiredCurvature (no lateral MPC). Close to a NOO turn at low speed the
route shape's curvature (TMAP polyline, NAVER polyline_near; NavigationRouteData.cached_route_curvature_profile, the
same function as g_blinker) is blended into the model's curvature. g_blinker's bounds are kept: the blend is at most
0.6, full at or under 20 km/h and none from 50 km/h (map_steering_blend), in 0.5 s / out 0.25 s; only 3..60 m before
a turn/U-turn whose direction matches the NOO turn desire, with a trusted nav position and fresh route; the route
curvature is capped at 0.06 1/m and 2 m/s^2. A wheel touch, the driver's cancel (opposite torque / blinker) or a bad
route drop it at once. controlsd's clip_curvature still limits the result like any model curvature.
"""
import json
import os
import time

import numpy as np

from s20.glb.navigation_route import NavigationRouteData

NOO_MAP_BLEND_MAX = 0.60
NOO_MAP_BLEND_FULL_SPEED_KPH = 20.0
NOO_MAP_BLEND_ZERO_SPEED_KPH = 50.0
NOO_MAP_BLEND_IN_TIME = 0.5
NOO_MAP_BLEND_OUT_TIME = 0.25
NOO_MAP_MAX_LAT_ACCEL = 2.0
NOO_MAP_MAX_CURVATURE = 0.06
NOO_MAP_TURN_WINDOW_M = (3.0, 60.0)
HORIZON_M = (0.0, 5.0, 10.0, 20.0, 30.0)
DT_CTRL = 0.01
STATUS_FILE = "/dev/shm/s20_route_steer.json"  # for the screen (s20uid): g_blinker's "map=NN%"


class NooRouteSteer:
  def __init__(self, route=None, params=None):
    self.route = route if route is not None else NavigationRouteData()
    self.params = params
    self.mode = 0
    self.next_read = 0.0
    self.blend = 0.0
    self.cached_k = None
    self.next_status = 0.0

  def _read(self):
    now = time.monotonic()
    if now < self.next_read:
      return
    self.next_read = now + 1.0
    try:
      if self.params is None:
        from s20.glb.params import Params
        self.params = Params()
      noo = self.params.get_bool("NavigationOnOpenpilot")
      mode = int(self.params.get("NooRouteSteer", encoding="utf8") or 0)
      self.mode = max(0, min(2, mode)) if noo else 0
    except (TypeError, ValueError):
      self.mode = 0

  def _reset(self):
    self.blend, self.cached_k = 0.0, None

  def _status(self):
    now = time.monotonic()
    if now < self.next_status or self.mode == 0:
      return
    self.next_status = now + 0.2
    try:
      with open(STATUS_FILE + ".tmp", "w") as f:
        json.dump({"mode": self.mode, "blend": round(self.blend, 3), "t": time.time()}, f)
      os.replace(STATUS_FILE + ".tmp", STATUS_FILE)
    except OSError:
      pass

  def apply(self, model_k, v_ego, lat_active, steering_pressed, noo, lat_delay, dt=DT_CTRL):
    """model curvature (1/m, left +) -> curvature to follow. noo: s20Noo (or None when not alive)."""
    self._read()
    self._status()
    if self.mode == 0:
      self._reset()
      return model_k
    turn_dir = int(noo.nooTurnDirection) if noo is not None else 0
    driver_cancel = noo is None or bool(noo.nooDriverCancel)
    candidate = (turn_dir != 0 and not driver_cancel and not steering_pressed and lat_active and
                 noo is not None and noo.poseTrusted and v_ego <= NOO_MAP_BLEND_ZERO_SPEED_KPH / 3.6)
    state = self.route.update() if candidate else None
    requested = False
    if candidate and isinstance(state, dict):
      try:
        distance = float(state.get("distance", -1.0))
      except (TypeError, ValueError):
        distance = -1.0
      requested = (state.get("fresh", False) and state.get("route_fresh", False) and
                   state.get("kind") in ("turn", "uturn") and int(state.get("direction", 0)) == turn_dir and
                   NOO_MAP_TURN_WINDOW_M[0] <= distance <= NOO_MAP_TURN_WINDOW_M[1])
    route_k = None
    if requested:
      max_k = min(NOO_MAP_MAX_CURVATURE, NOO_MAP_MAX_LAT_ACCEL / max(v_ego * v_ego, 1.0))
      # a horizon like g_blinker's path (the profile is None unless the route bends in it), followed at the point the
      # car reaches when the steering acts (v * delay), like the model's own action curvature
      ahead = max(v_ego * lat_delay, 1.0)
      profile = self.route.cached_route_curvature_profile(state, [ahead + d for d in HORIZON_M], max_curvature=max_k)
      if profile is not None and len(profile):
        route_k = float(profile[0])
    fresh = route_k is not None
    if fresh:
      self.cached_k = route_k
    elif not requested and not driver_cancel and not steering_pressed and self.blend > 0.0:
      route_k = self.cached_k  # the short exit fade only
    if driver_cancel or steering_pressed or (requested and route_k is None):
      self._reset()
      return model_k
    target = NavigationRouteData.map_steering_blend(v_ego * 3.6, NOO_MAP_BLEND_MAX, NOO_MAP_BLEND_FULL_SPEED_KPH,
                                                    NOO_MAP_BLEND_ZERO_SPEED_KPH) if fresh else 0.0
    tau = NOO_MAP_BLEND_IN_TIME if target > self.blend else NOO_MAP_BLEND_OUT_TIME
    step = NOO_MAP_BLEND_MAX * dt / tau
    self.blend += float(np.clip(target - self.blend, -step, step))
    if self.blend <= 0.0:
      self._reset()
      return model_k
    if self.mode == 2 and route_k is not None:  # 1 = display only
      return (1.0 - self.blend) * model_k + self.blend * route_k
    return model_k
