"""
g_blinker's steering-wheel buttons on master (MadModeEnabled, Genesis DH with the SCC harness and openpilot
longitudinal). Lateral and longitudinal are engaged separately:

  cruise MAIN on   -> steering only (selfdrived), MAIN off -> everything off
  SET / RES        -> also longitudinal (RES: the higher of current / last set speed, SET: current, min 30 km/h)
                      while longitudinal: short press +-1, held 0.4 s: to the next 10 km/h, again every 0.4 s
  CANCEL           -> longitudinal only off (no auto-resume until SET / RES)
  brake            -> longitudinal paused, steering stays; gas (AutoResumeFromGas) resumes it at >= 30 km/h
  gas              -> below 30 km/h pauses longitudinal; faster than the set speed raises it; a tap (< 0.6 s)
                      sets the speed at the tap + 5 km/h

This class runs in card (100 Hz, it has the buttons and the set speed); controlsd only gates CC.longActive with
`long_engaged` (sent as customReserved0 / S20Mad). The panda (opendbc_s20.patch, HyundaiSafetyFlags.S20_MAD) checks
the same: MAIN allows steering, SET/RES longitudinal, brake / CANCEL take longitudinal away.
"""
from opendbc.car.structs import car
from openpilot.common.constants import CV

ButtonType = car.CarState.ButtonEvent.Type

V_CRUISE_UNSET = 255
SPEED_MIN, SPEED_MAX = 30, 145      # km/h (g_blinker CruiseSpeedMin, longitudinal_limits)
LONG_PRESS = 40                     # frames at 100 Hz (CruiseButtonLongDelay)
PENDING_START = 50                  # a SET/RES release may engage steering first: start long when it comes
GAS_RESUME_KPH = 30                 # AutoGasTokSpeed
GAS_CANCEL_KPH = 30                 # AutoGasCancelSpeed
GAS_TAP_FRAMES = 60                 # quick tap < 0.6 s
GAS_TAP_INCREMENT = 5               # AutoGasTapSpeedIncrement
RESUME_MAX_STEER_DEG = 20.


class MadLong:
  def __init__(self, is_metric=True, gas_resume=True):
    self.is_metric = is_metric
    self.gas_resume = gas_resume
    self.long_engaged = False
    self.armed = False                # auto-resume allowed (first SET/RES arms it, CANCEL / MAIN off disarm)
    self.v_cruise_kph = float(V_CRUISE_UNSET)
    self.saved_kph = 0.               # set speed before brake / cancel, for RES
    self.timers = {ButtonType.accelCruise: 0, ButtonType.decelCruise: 0}
    self.pending = None               # (button, frames left)
    self.brake_prev = False
    self.gas_frames = 0
    self.gas_tap_kph = 0.

  # ---- helpers
  def _step(self):
    return 1. if self.is_metric else CV.MPH_TO_KPH

  def _big_step(self):
    return 10. if self.is_metric else 5 * CV.MPH_TO_KPH

  def _clip(self, v):
    return float(min(SPEED_MAX, max(SPEED_MIN, round(v, 1))))

  def _pause(self, user_cancel):
    if self.long_engaged:
      self.saved_kph = self.v_cruise_kph
    self.long_engaged = False
    if user_cancel:
      self.armed = False

  def _start(self, button, v_ego_kph):
    if button == ButtonType.accelCruise:  # RES: back to the last speed, never below the current one
      last = self.v_cruise_kph if self.v_cruise_kph < V_CRUISE_UNSET else 0.
      v = max(v_ego_kph, self.saved_kph, last)
    else:  # SET: the current speed
      v = v_ego_kph
    self.v_cruise_kph = self._clip(v)
    self.long_engaged = True
    self.armed = True

  def _short(self, button, lat_enabled, v_ego_kph):
    if not lat_enabled:
      self.pending = (button, PENDING_START)  # this release may be what engages steering
    elif not self.long_engaged:
      self._start(button, v_ego_kph)
    else:
      sign = 1 if button == ButtonType.accelCruise else -1
      self.v_cruise_kph = self._clip(self.v_cruise_kph + sign * self._step())

  def _long_press(self, button, lat_enabled, v_ego_kph):
    if not lat_enabled:
      return
    if not self.long_engaged:
      self._start(button, v_ego_kph)
      return
    big = self._big_step()
    if button == ButtonType.accelCruise:
      v = (self.v_cruise_kph // big + 1) * big
    else:
      v = (-(-self.v_cruise_kph // big) - 1) * big
    self.v_cruise_kph = self._clip(v)

  # ---- 100 Hz
  def update(self, CS, lat_enabled: bool):
    v_ego_kph = CS.vEgo * CV.MS_TO_KPH
    main_on = CS.cruiseState.available

    if not main_on:
      self._pause(user_cancel=True)
      self.pending = None
      self.timers = dict.fromkeys(self.timers, 0)
      self.brake_prev = CS.brakePressed
      return

    # buttons
    for be in CS.buttonEvents:
      btype = getattr(be.type, "raw", be.type)  # capnp enum -> int
      if btype == ButtonType.cancel and be.pressed:
        self._pause(user_cancel=True)
        self.pending = None
      elif btype in self.timers:
        if be.pressed:
          self.timers[btype] = 1
        else:
          if 0 < self.timers[btype] < LONG_PRESS:
            self._short(btype, lat_enabled, v_ego_kph)
          self.timers[btype] = 0
    for b, t in self.timers.items():
      if t > 0:
        self.timers[b] = t + 1
        if self.timers[b] % LONG_PRESS == 0:
          self._long_press(b, lat_enabled, v_ego_kph)

    # a SET/RES release that engaged steering also starts longitudinal
    if self.pending is not None:
      button, left = self.pending
      if lat_enabled:
        self._start(button, v_ego_kph)
        self.pending = None
      else:
        self.pending = (button, left - 1) if left > 1 else None

    if not lat_enabled:
      self._pause(user_cancel=False)
      self.armed = False
      self.brake_prev = CS.brakePressed
      return

    # brake pauses longitudinal, steering stays and auto-resume stays armed
    if CS.brakePressed and not self.brake_prev:
      self._pause(user_cancel=False)
    self.brake_prev = CS.brakePressed

    # gas
    if CS.gasPressed:
      self.gas_frames += 1
      if self.gas_frames == 1:
        self.gas_tap_kph = v_ego_kph
      if self.long_engaged:
        if v_ego_kph < GAS_CANCEL_KPH:
          self._pause(user_cancel=False)
        elif v_ego_kph > self.v_cruise_kph:
          self.v_cruise_kph = self._clip(v_ego_kph)
      elif (self.armed and self.gas_resume and not CS.brakePressed and v_ego_kph >= GAS_RESUME_KPH and
            abs(CS.steeringAngleDeg) < RESUME_MAX_STEER_DEG and not CS.leftBlinker and not CS.rightBlinker):
        self.v_cruise_kph = self._clip(v_ego_kph)
        self.long_engaged = True
    else:
      if self.long_engaged and 0 < self.gas_frames < GAS_TAP_FRAMES and self.gas_tap_kph >= GAS_CANCEL_KPH:
        self.v_cruise_kph = self._clip(self.gas_tap_kph + GAS_TAP_INCREMENT)
      self.gas_frames = 0

  @property
  def v_cruise_out(self) -> float:
    """set speed for carState.vCruise: none shown until longitudinal is engaged (g_blinker)"""
    return self.v_cruise_kph if self.long_engaged else float(V_CRUISE_UNSET)


def mad_supported(CP) -> bool:
  """the Genesis DH (legacy Hyundai) with the SCC harness: MAIN comes from the radar on bus 2, as the panda checks it"""
  try:
    from opendbc.car.hyundai.values import HyundaiFlags
  except ImportError:
    return False
  return (CP.brand == "hyundai" and not CP.passive and bool(CP.flags & HyundaiFlags.LEGACY) and
          bool(CP.flags & HyundaiFlags.CAMERA_SCC))


def mad_enabled(CP) -> bool:
  from s20.navi import params_extra
  try:
    on = params_extra.get_int("MadModeEnabled") == 1
  except Exception:
    on = False
  return on and mad_supported(CP)


def set_safety_flag(CP) -> None:
  """the panda's MAD check (opendbc_s20.patch): HyundaiSafetyFlags.S20_MAD on the Hyundai safety config"""
  from opendbc.car.hyundai.values import HyundaiFlags, HyundaiSafetyFlags  # noqa: F401
  from opendbc.car.structs import CarParams
  for cfg in CP.safetyConfigs:
    if cfg.safetyModel == CarParams.SafetyModel.hyundaiLegacy:
      cfg.safetyParam |= HyundaiSafetyFlags.S20_MAD.value


def mad_in_car_params(CP) -> bool:
  """card turned MAD on for this drive (the panda flag is the authority, so every process agrees)"""
  try:
    from opendbc.car.hyundai.values import HyundaiSafetyFlags
  except ImportError:
    return False
  return any(cfg.safetyParam & HyundaiSafetyFlags.S20_MAD.value for cfg in CP.safetyConfigs)


GAP_LONG_PRESS = 150          # 1.5 s at 100 Hz: GAP held switches the nav app TMAP <-> NAVER (g_blinker)
REVERSE_REENGAGE_KPH = 5.


class MadEvents:
  """selfdrived side of MAD (g_blinker controlsd / interface):
  - cruise MAIN rising edge engages steering; MAIN off disengages everything (master's wrongCarMode)
  - CANCEL and the brake do not disengage (they pause longitudinal in card); a stock SCC turning off neither
  - GAP short press: next personality (closer -> farther, wraps), held 1.5 s: nav app TMAP <-> NAVER
  - engaged before reverse: steering re-engages once back in D at 5 km/h with MAIN on"""
  def __init__(self):
    from openpilot.cereal import log
    E = log.OnroadEvent.EventName
    self.E = E
    self.drop = {E.buttonCancel, E.pcmDisable}
    self.gap_frames = 0
    self.reverse_pending = False

  def filter_car_events(self, events):
    return [e for e in events if e.name.raw not in self.drop]

  def update(self, CS, CS_prev, enabled: bool, op_long: bool):
    """-> (events to add, personality step or 0, switch nav app)"""
    from opendbc.car.structs import car
    GearShifter = car.CarState.GearShifter
    out, step, switch_nav = [], 0, False
    main, main_prev = CS.cruiseState.available, CS_prev.cruiseState.available
    if main and not main_prev and not enabled:
      out.append(self.E.buttonEnable)

    # reverse re-engage (steering only)
    cancel = any(getattr(b.type, "raw", b.type) == ButtonType.cancel and b.pressed for b in CS.buttonEvents)
    if cancel or CS.gearShifter == GearShifter.park or not main:
      self.reverse_pending = False
    elif CS.gearShifter == GearShifter.reverse:
      if enabled:
        self.reverse_pending = True
    elif (self.reverse_pending and CS.gearShifter == GearShifter.drive and not enabled and
          CS.vEgo * CV.MS_TO_KPH >= REVERSE_REENGAGE_KPH):
      out.append(self.E.buttonEnable)
      self.reverse_pending = False

    # GAP (openpilot longitudinal only: with the stock SCC the button goes to the SCC)
    if op_long:
      for b in CS.buttonEvents:
        if getattr(b.type, "raw", b.type) == ButtonType.gapAdjustCruise:
          if b.pressed:
            self.gap_frames = 1
          elif self.gap_frames > 0:
            if self.gap_frames >= GAP_LONG_PRESS:
              switch_nav = True
            else:
              step = 1
            self.gap_frames = 0
      if self.gap_frames > 0:
        self.gap_frames += 1
    return out, step, switch_nav


def switch_nav_app() -> int:
  """GAP held 1.5 s: TMAP (1) <-> NAVER (2) for the nav link (and the HUD's app), like EonClusterHudNavApp"""
  from s20.navi import params_extra
  new = 2 if params_extra.get_int("S20NaviApp") == 1 else 1
  params_extra.put_int("S20NaviApp", new)
  return new
