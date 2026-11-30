"""
carrot (ajouatom/openpilot carrot-wip) lateral tuning on master's torque controller, for the S20 (settings, all off /
no-op by default; read every second, live):

  LateralTorqueCustom 1    the torque tune from the settings instead of torqued's learned one (carrot):
                           LateralTorqueAccelFactor x0.001, LateralTorqueFriction x0.001, the PID's high-speed
                           LateralTorqueKpV x0.01 and LateralTorqueKiV x0.01 (master's own 0.8 / 0.15 by default:
                           master's PID works in lateral-acceleration space, not carrot's torque space) and
                           LateralTorqueKf x0.01 on the feedforward. Back to 0: the car's tune, then torqued's again
  SteerRatioRate x0.01     carrot: the learned steer ratio times this (100 = as learned, 30..200)
  CustomSR x0.1            carrot: a fixed steer ratio instead (0 = off)
  SteerActuatorDelay x0.01 carrot: this steering delay in s instead of lagd's learned one (0 = learned)
  NNFF 1                   Twilsonco's lateral neural network feedforward as in carrot (its torque-space controller,
                           the car's model from nnff_models/, HYUNDAI_GENESIS.json for the DH; trained 2023 on
                           other DHs with the stock torque limit). Switches only while steering is off; a car
                           without a model keeps master's controller.
"""
import json
import math
import os
import time
from collections import deque

import numpy as np

from opendbc.car.lateral import FRICTION_THRESHOLD, get_friction
from openpilot.cereal import log
from openpilot.common.constants import ACCELERATION_DUE_TO_GRAVITY
from openpilot.common.filter_simple import FirstOrderFilter
from openpilot.common.pid import PIDController
from openpilot.selfdrive.controls.lib import latcontrol_torque as lct
from openpilot.selfdrive.controls.lib.latcontrol_torque import LatControlTorque
from openpilot.selfdrive.modeld.constants import ModelConstants

MODELS_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "nnff_models")
DEFAULTS = {"LateralTorqueCustom": 0, "LateralTorqueAccelFactor": 2780, "LateralTorqueFriction": 98,
            "LateralTorqueKpV": 80, "LateralTorqueKiV": 15, "LateralTorqueKf": 100,
            "SteerRatioRate": 100, "CustomSR": 0, "SteerActuatorDelay": 0, "NNFF": 0}

# steer ratio (carrot's openpilot/selfdrive/controls/lib/steer_ratio.py)
DEFAULT_STEER_RATIO_RATE, MIN_STEER_RATIO_RATE, MAX_STEER_RATIO_RATE, MIN_STEER_RATIO = 100.0, 30.0, 200.0, 0.1


def steer_ratio(live_sr: float, rate: float, custom: float) -> float:
  live_sr = max(live_sr, MIN_STEER_RATIO)
  custom *= 0.1
  if math.isfinite(custom) and custom > 1.0:
    return custom
  if not math.isfinite(rate) or not MIN_STEER_RATIO_RATE <= rate <= MAX_STEER_RATIO_RATE:
    rate = DEFAULT_STEER_RATIO_RATE
  return max(live_sr * rate * 0.01, MIN_STEER_RATIO)


def lat_delay(learned: float, setting: float) -> float:
  """carrot: the SteerActuatorDelay setting (x0.01 s) when set, else the learned delay"""
  return setting * 0.01 if setting > 0 else learned


class Settings:
  """the settings above (plain param files, s20/navi/params_extra), read at most once a second"""
  def __init__(self, enabled: bool | None = None):
    self.enabled = os.getenv("S20") is not None if enabled is None else enabled
    self.v = dict(DEFAULTS)
    self.next_read = 0.0

  def get(self) -> dict:
    now = time.monotonic()
    if self.enabled and now >= self.next_read:
      self.next_read = now + 1.0
      try:
        from s20.navi import params_extra
        vals = params_extra.values()
        self.v = {k: int(vals.get(k, d)) for k, d in DEFAULTS.items()}
      except Exception:
        pass
    return self.v


# ---- NNFF (carrot's FluxModel / get_nn_model_path, opendbc/car/interfaces.py) ----
class FluxModel:
  activation_function_names = {'σ': 'sigmoid'}

  def __init__(self, params_file):
    with open(params_file) as f:
      params = json.load(f)
    self.input_size = params["input_size"]
    self.input_mean = np.array(params["input_mean"], dtype=np.float32).T
    self.input_std = np.array(params["input_std"], dtype=np.float32).T
    self.layers = []
    for lp in params["layers"]:
      W = np.array(lp[next(k for k in lp if k.endswith('_W'))], dtype=np.float32).T
      b = np.array(lp[next(k for k in lp if k.endswith('_b'))], dtype=np.float32).T
      act = lp["activation"]
      for k, v in self.activation_function_names.items():
        act = act.replace(k, v)
      if act not in ("sigmoid", "identity"):
        raise ValueError(f"unknown activation {act}")
      self.layers.append((W, b, act))
    self.friction_override = self.evaluate([10.0, 0.0, 0.2]) < 0.1

  def evaluate(self, x) -> float:
    if len(x) != self.input_size:
      if len(x) < 2:
        raise ValueError("NNFF input needs 2 values or more")
      x = list(x) + [0.0] * (self.input_size - len(x))
    a = (np.array(x, dtype=np.float32) - self.input_mean) / self.input_std
    for W, b, act in self.layers:
      a = a.dot(W) + b
      a = 1 / (1 + np.exp(-a)) if act == "sigmoid" else a
    return float(np.asarray(a).reshape(-1)[0])


def nn_model_path(car: str) -> str | None:
  p = os.path.join(MODELS_DIR, f"{car}.json")
  return p if os.path.isfile(p) else None


# carrot's latcontrol_torque helpers
LOW_SPEED_X = [0, 10, 20, 30]
LOW_SPEED_Y = [15, 13, 10, 5]
NN_KP, NN_KI = 1.0, 0.1  # carrot's torque-space PID (CarInterfaceBase's old kp / ki, kf 1)


def roll_pitch_adjust(roll, pitch):
  return roll * math.cos(pitch)


def sign(x):
  return 1.0 if x > 0.0 else (-1.0 if x < 0.0 else 0.0)


class LatControlTorqueS20(LatControlTorque):
  """master's torque controller plus carrot's manual tune (LateralTorqueCustom) and NNFF"""
  def __init__(self, CP, CI, dt, settings: Settings | None = None):
    super().__init__(CP, CI, dt)
    self.settings = settings or Settings()
    self.car_tune = (self.torque_params.latAccelFactor, self.torque_params.latAccelOffset, self.torque_params.friction)
    self.custom = False
    self.model_data = None  # controlsd: modelV2 and the calibrated pitch before update()
    self.pitch_in = 0.0
    path = nn_model_path(CP.carFingerprint)
    self.nn = FluxModel(path) if path else None
    self.use_nnff = False
    if self.nn is not None:
      self.nn_pid = PIDController(NN_KP, NN_KI, pos_limit=self.steer_max, neg_limit=-self.steer_max, rate=1 / dt)
      self.pitch = FirstOrderFilter(0.0, 0.5, dt)
      self.nn_time_offset = CP.steerActuatorDelay + 0.2
      self.nn_future_times = [t + self.nn_time_offset for t in (0.3, 0.6, 1.0, 1.5)]
      self.past_times = [-0.3, -0.2, -0.1]
      frames = [int(abs(t) * 100) for t in self.past_times]
      self.history_frame_offsets = [frames[0] - i for i in frames]
      self.lat_accel_desired_deque = deque(maxlen=frames[0])
      self.roll_deque = deque(maxlen=frames[0])
      self.past_future_len = len(self.past_times) + len(self.nn_future_times)

  # learned values from controlsd: not while the settings' tune is used
  def update_torque_parameters(self, latAccelFactor, latAccelOffset, friction):
    if not self.custom:
      super().update_torque_parameters(latAccelFactor, latAccelOffset, friction)

  def _apply_settings(self, active):
    s = self.settings.get()
    custom = s["LateralTorqueCustom"] > 0
    if custom:
      self.torque_params.latAccelFactor = max(s["LateralTorqueAccelFactor"] * 0.001, 0.1)
      self.torque_params.friction = max(s["LateralTorqueFriction"] * 0.001, 0.0)
      self.torque_params.latAccelOffset = self.car_tune[1]
      self.pid._k_p = [lct.INTERP_SPEEDS, lct.KP_INTERP[:-1] + [s["LateralTorqueKpV"] * 0.01]]
      self.pid._k_i = ([0], [s["LateralTorqueKiV"] * 0.01])
      self.update_limits()
    elif self.custom:  # 1 -> 0: the car's tune until torqued's comes again
      self.torque_params.latAccelFactor, self.torque_params.latAccelOffset, self.torque_params.friction = self.car_tune
      self.pid._k_p = [lct.INTERP_SPEEDS, lct.KP_INTERP]
      self.pid._k_i = ([0], [lct.KI])
      self.update_limits()
    self.custom = custom
    self.kf = s["LateralTorqueKf"] * 0.01 if custom else 1.0
    want_nn = s["NNFF"] > 0 and self.nn is not None
    if want_nn != self.use_nnff and not active:  # switch only while not steering
      self.use_nnff = want_nn
      self.pid.reset()
      if self.nn is not None:
        self.nn_pid.reset()

  def reset(self):
    super().reset()
    if self.nn is not None:
      self.nn_pid.reset()

  def update(self, active, CS, VM, params, steer_limited_by_safety, desired_curvature, curvature_limited, lat_delay):
    self._apply_settings(active)
    md = self.model_data
    model_good = md is not None and len(md.acceleration.y) >= ModelConstants.IDX_N and len(md.orientation.x) >= ModelConstants.IDX_N
    if not (self.use_nnff and model_good):
      if self.kf == 1.0:
        return super().update(active, CS, VM, params, steer_limited_by_safety, desired_curvature, curvature_limited, lat_delay)
      return self._update_master_kf(active, CS, VM, params, steer_limited_by_safety, desired_curvature, curvature_limited, lat_delay)
    return self._update_nnff(active, CS, VM, params, steer_limited_by_safety, desired_curvature, curvature_limited, md)

  def _update_master_kf(self, active, CS, VM, params, steer_limited_by_safety, desired_curvature, curvature_limited, lat_delay):
    """master's update with the feedforward scaled by LateralTorqueKf (the PID's f term)"""
    orig = self.pid.update
    kf = self.kf

    def scaled(error, error_rate=0.0, speed=0.0, feedforward=0., freeze_integrator=False):
      return orig(error, error_rate=error_rate, speed=speed, feedforward=feedforward * kf, freeze_integrator=freeze_integrator)
    self.pid.update = scaled
    try:
      return super().update(active, CS, VM, params, steer_limited_by_safety, desired_curvature, curvature_limited, lat_delay)
    finally:
      del self.pid.update

  def _update_nnff(self, active, CS, VM, params, steer_limited_by_safety, desired_curvature, curvature_limited, md):
    """carrot's NNFF path (use_steering_angle: the jerk terms are 0), in torque space"""
    pid_log = log.ControlsState.LateralTorqueState.new_message()
    pid_log.version = lct.VERSION
    T = ModelConstants.T_IDXS
    roll = params.roll
    pitch = self.pitch.update(self.pitch_in)
    roll = roll_pitch_adjust(roll, pitch)
    desired_lateral_accel = desired_curvature * CS.vEgo ** 2
    self.roll_deque.append(roll)
    self.lat_accel_desired_deque.append(desired_lateral_accel)
    if not active:
      self.nn_pid.reset()
      return 0.0, 0.0, pid_log

    actual_curvature = -VM.calc_curvature(math.radians(CS.steeringAngleDeg - params.angleOffsetDeg), CS.vEgo, params.roll)
    curvature_deadzone = abs(VM.calc_curvature(math.radians(self.steering_angle_deadzone_deg), CS.vEgo, 0.0))
    actual_lateral_accel = actual_curvature * CS.vEgo ** 2
    lateral_accel_deadzone = curvature_deadzone * CS.vEgo ** 2
    low_speed_factor = np.interp(CS.vEgo, LOW_SPEED_X, LOW_SPEED_Y) ** 2
    setpoint = desired_lateral_accel + low_speed_factor * desired_curvature
    measurement = actual_lateral_accel + low_speed_factor * actual_curvature

    adjusted = [t + 0.5 * CS.aEgo * (t / max(CS.vEgo, 1.0)) for t in self.nn_future_times]
    past_rolls = [self.roll_deque[min(len(self.roll_deque) - 1, i)] for i in self.history_frame_offsets]
    future_rolls = [roll_pitch_adjust(np.interp(t, T, md.orientation.x) + roll, np.interp(t, T, md.orientation.y) + pitch) for t in adjusted]
    past_desired = [self.lat_accel_desired_deque[min(len(self.lat_accel_desired_deque) - 1, i)] for i in self.history_frame_offsets]
    future_planned = [float(np.interp(t, T, md.acceleration.y)) for t in adjusted]

    sp_in = [CS.vEgo, setpoint, 0.0, roll] + [setpoint] * self.past_future_len + past_rolls + future_rolls
    ms_in = [CS.vEgo, measurement, 0.0, roll] + [measurement] * self.past_future_len + past_rolls + future_rolls
    error_torque = self.nn.evaluate(sp_in) - self.nn.evaluate(ms_in)
    blend = float(np.interp(abs(desired_lateral_accel), [1.0, 2.0], [0.0, 1.0]))
    if blend > 0.0:  # stronger error response at high lateral acceleration
      from_error = self.nn.evaluate([CS.vEgo, setpoint - measurement, 0.0, 0.0])
      if sign(error_torque) == sign(from_error) and abs(error_torque) < abs(from_error):
        error_torque = error_torque * (1.0 - blend) + from_error * blend

    friction_input = setpoint - measurement
    ff = self.nn.evaluate([CS.vEgo, desired_lateral_accel, friction_input, roll] + past_desired + future_planned + past_rolls + future_rolls)
    if self.nn.friction_override:  # a model with little friction response: the tune's friction on top
      error_torque += self.torque_from_lateral_accel(
        get_friction(friction_input, lateral_accel_deadzone, FRICTION_THRESHOLD, self.torque_params), self.torque_params)

    freeze = steer_limited_by_safety or CS.steeringPressed or CS.vEgo < 5
    output_torque = self.nn_pid.update(error_torque, speed=CS.vEgo, feedforward=ff * self.kf, freeze_integrator=freeze)
    pid_log.active = True
    pid_log.error = float(error_torque)
    pid_log.p, pid_log.i, pid_log.d, pid_log.f = float(self.nn_pid.p), float(self.nn_pid.i), float(self.nn_pid.d), float(self.nn_pid.f)
    pid_log.output = float(-output_torque)
    pid_log.actualLateralAccel = float(actual_lateral_accel)
    pid_log.desiredLateralAccel = float(desired_lateral_accel)
    pid_log.saturated = bool(self._check_saturation(self.steer_max - abs(output_torque) < 1e-3, CS, steer_limited_by_safety, curvature_limited))
    return -output_torque, 0.0, pid_log
