"""
modeld's DesireHelper on the S20: master's (lever + nudge) by default, g_blinker's (s20/glb/desire_helper.py: lane
change assist and auto lane change, remote / NOO virtual blinker, NOO lane preparation and turn steering desire) while
LaneChangeEnabled, NavigationOnOpenpilot or BtRemoteEnabled is on (checked every second, like g_blinker's params).
Also fills s20Noo, the NOO fields g_blinker published on lateralPlan.
"""
import time

GLB_KEYS = ("LaneChangeEnabled", "NavigationOnOpenpilot", "BtRemoteEnabled")


class S20DesireHelper:
  def __init__(self, stock_cls, params=None):
    self.stock = stock_cls()
    self.glb = None
    self.use_glb = False
    self.params = params
    self.next_check = 0.0

  def _check(self):
    now = time.monotonic()
    if now < self.next_check:
      return
    self.next_check = now + 1.0
    try:
      if self.params is None:
        from s20.glb.params import Params
        self.params = Params()
      use = any(self.params.get_bool(k) for k in GLB_KEYS)
    except Exception:
      use = False
    if use and self.glb is None:
      from s20.glb.desire_helper import DesireHelper
      self.glb = DesireHelper()
    self.use_glb = use

  @property
  def active(self):
    return self.glb if self.use_glb and self.glb is not None else self.stock

  @property
  def desire(self):
    return self.active.desire

  @property
  def lane_change_state(self):
    return self.active.lane_change_state

  @property
  def lane_change_direction(self):
    return self.active.lane_change_direction

  def update(self, carstate, lateral_active, lane_change_prob, model_data=None):
    self._check()
    if self.use_glb:
      self.glb.update(carstate, lateral_active, lane_change_prob, model_data)
    else:
      self.stock.update(carstate, lateral_active, lane_change_prob)

  def fill_noo(self, msg):
    """msg: s20Noo builder"""
    msg.active = bool(self.use_glb)
    msg.desire = int(self.desire)
    if not self.use_glb:
      return
    dh = self.glb
    msg.nooTurnDirection = int(dh.noo_turn_direction if not dh.noo_driver_cancel else 0)
    msg.nooLaneChangeDirection = int(dh.noo_direction)
    msg.nooCurrentLane = int(dh.noo_current_lane)
    msg.nooTargetLane = int(dh.noo_target_lane)
    msg.nooCameraLaneCount = int(dh.noo_camera_lane_count)
    msg.nooRouteLaneCount = int(dh.noo_route_lane_count)
    msg.nooLaneChangeReason = str(dh.noo_reason or "")
    msg.remoteDirection = int(dh.remote_direction)
    msg.poseTrusted = bool(getattr(dh, "noo_pose_trusted", False))
    msg.nooDriverCancel = bool(dh.noo_driver_cancel)
