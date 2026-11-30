"""Twilsonco's lateral Neural Network FeedForward (NNFF), as used in ajouatom/openpilot carrot-wip
(commit 2c380c9, latcontrol_torque.py / opendbc interfaces.py FluxModel), ported to g_blinker.

The NN maps [v_ego, lateral accel, lateral jerk/friction input, roll, 3 past + 4 future lateral
accels, 3 past + 4 future rolls] to steering torque for one car, learned from that car's drives.
It replaces the linear `lateral accel / latAccelFactor + friction` feedforward and the PID error.

Genesis DH: the bundled model HYUNDAI_GENESIS.json is the Hyundai Genesis 2015-2016 platform, the
same car this branch already tunes the G80 with (torque_data substitute.yaml).
"""
import json
import math
import os
from collections import deque

import numpy as np

from common.filter_simple import FirstOrderFilter
DT_CTRL = 0.01  # controlsd 100 Hz (common.realtime.DT_CTRL; not imported so tests run without its build)
from selfdrive.modeld.constants import T_IDXS

MODEL_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../car/torque_data/lat_models")
# carFingerprint -> NN model file. Only cars with a model trained on the same platform.
MODELS = {
  "GENESIS 2015-2016": "HYUNDAI_GENESIS.json",
  "GENESIS G80 2017": "HYUNDAI_GENESIS.json",   # DH, same platform as the Hyundai Genesis
}

FUTURE_TIMES = [0.3, 0.6, 1.0, 1.5]   # s ahead of the actuator-delay offset
PAST_TIMES = [-0.3, -0.2, -0.1]       # s
ERROR_BLEND_BP = [1.0, 2.0]           # |desired lat accel| where the direct error response blends in


def model_path(fingerprint):
  name = MODELS.get(fingerprint)
  return None if name is None else os.path.normpath(os.path.join(MODEL_DIR, name))


def roll_pitch_adjust(roll, pitch):
  """With pitch, part of gravity points along the car, so less of the roll acts sideways."""
  return roll * math.cos(pitch)


class FluxModel:
  activation_function_names = {'σ': 'sigmoid'}

  def __init__(self, params_file):
    with open(params_file, "r") as f:
      params = json.load(f)
    self.input_size = params["input_size"]
    self.input_mean = np.array(params["input_mean"], dtype=np.float32).T
    self.input_std = np.array(params["input_std"], dtype=np.float32).T
    self.layers = []
    for layer in params["layers"]:
      W = np.array(layer[next(k for k in layer if k.endswith('_W'))], dtype=np.float32).T
      b = np.array(layer[next(k for k in layer if k.endswith('_b'))], dtype=np.float32).T
      activation = layer["activation"]
      for k, v in self.activation_function_names.items():
        activation = activation.replace(k, v)
      if not hasattr(self, activation):
        raise ValueError(f"Unknown activation: {activation}")
      self.layers.append((W, b, activation))
    # Some cars' models barely respond to the friction input: then the classic friction is added.
    self.friction_override = self.evaluate([10.0, 0.0, 0.2]) < 0.1

  @staticmethod
  def sigmoid(x):
    return 1 / (1 + np.exp(-x))

  @staticmethod
  def identity(x):
    return x

  def evaluate(self, inputs):
    if len(inputs) != self.input_size:
      if len(inputs) < 2:
        raise ValueError(f"Input array length {len(inputs)} must be length 2 or greater")
      inputs = list(inputs) + [0.0] * (self.input_size - len(inputs))
    x = (np.array(inputs, dtype=np.float32) - self.input_mean) / self.input_std
    for W, b, activation in self.layers:
      x = getattr(self, activation)(x.dot(W) + b)
    return float(x[0, 0])


def load_model(fingerprint):
  path = model_path(fingerprint)
  if path is None or not os.path.isfile(path):
    return None
  try:
    return FluxModel(path)
  except (OSError, ValueError, KeyError, json.JSONDecodeError):
    return None


class NNFeedforward:
  """Past/future context for one car's NN; update() gives (feedforward torque, error torque)."""

  def __init__(self, model):
    self.model = model
    frames = [int(abs(t) / DT_CTRL) for t in PAST_TIMES]
    self.history_offsets = [frames[0] - f for f in frames]
    self.lat_accel_desired = deque(maxlen=frames[0])
    self.rolls = deque(maxlen=frames[0])
    self.pitch = FirstOrderFilter(0.0, 0.5, DT_CTRL)
    self.past_future_len = len(PAST_TIMES) + len(FUTURE_TIMES)

  @property
  def friction_override(self):
    return self.model.friction_override

  def reset(self):
    self.lat_accel_desired.clear()
    self.rolls.clear()

  def _past(self, values):
    return [values[min(len(values) - 1, i)] for i in self.history_offsets]

  def update(self, v_ego, a_ego, desired_lateral_accel, setpoint, measurement, friction_input,
             roll, pitch, model_data, time_offset):
    """setpoint/measurement: lateral accel incl. the low-speed curvature term (the PID's).
    friction_input: lateral accel error (+ look-ahead jerk) as for the classic friction term.
    time_offset: steer actuator delay + 0.2 s, where the controller reads the plan."""
    pitch = self.pitch.update(pitch)
    roll = roll_pitch_adjust(roll, pitch)
    self.rolls.append(roll)
    self.lat_accel_desired.append(desired_lateral_accel)

    # future times stretch or shrink with longitudinal acceleration
    future_times = [t + time_offset for t in FUTURE_TIMES]
    future_times = [t + 0.5 * a_ego * (t / max(v_ego, 1.0)) for t in future_times]
    ori_x, ori_y, acc_y = model_data.orientation.x, model_data.orientation.y, model_data.acceleration.y
    past_rolls = self._past(self.rolls)
    future_rolls = [roll_pitch_adjust(float(np.interp(t, T_IDXS, ori_x)) + roll,
                                      float(np.interp(t, T_IDXS, ori_y)) + pitch) for t in future_times]
    past_lat_accels = self._past(self.lat_accel_desired)
    future_lat_accels = [float(np.interp(t, T_IDXS, acc_y)) for t in future_times]

    # error: torque the NN gives for the setpoint minus for the measurement (past error does not count)
    from_setpoint = self.model.evaluate([v_ego, setpoint, 0.0, roll] + [setpoint] * self.past_future_len +
                                        past_rolls + future_rolls)
    from_measurement = self.model.evaluate([v_ego, measurement, 0.0, roll] + [measurement] * self.past_future_len +
                                           past_rolls + future_rolls)
    error = from_setpoint - from_measurement
    blend = float(np.interp(abs(desired_lateral_accel), ERROR_BLEND_BP, [0.0, 1.0]))
    if blend > 0.0:   # stronger error response at high lateral accel
      direct = self.model.evaluate([v_ego, setpoint - measurement, 0.0, 0.0])
      if np.sign(error) == np.sign(direct) and abs(error) < abs(direct):   # sign(0) = 0, as carrot-wip
        error = error * (1.0 - blend) + direct * blend

    ff = self.model.evaluate([v_ego, desired_lateral_accel, friction_input, roll] +
                             past_lat_accels + future_lat_accels + past_rolls + future_rolls)
    return ff, error
