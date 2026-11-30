"""s20/controls/carrot_lat.py: carrot's manual torque tune, steer ratio, steering delay and NNFF on master's
torque controller, with the real Genesis DH car interface and the DH NNFF model."""
import unittest

import numpy as np

from opendbc.car.car_helpers import interfaces
from opendbc.car.structs import car
from opendbc.car.vehicle_model import VehicleModel
from openpilot.cereal import log
from openpilot.common.realtime import DT_CTRL
from openpilot.selfdrive.controls.lib import latcontrol_torque as lct
from openpilot.selfdrive.modeld.constants import ModelConstants

from s20.controls.carrot_lat import (DEFAULTS, FluxModel, LatControlTorqueS20, Settings, lat_delay, nn_model_path,
                                     steer_ratio)

CAR = "HYUNDAI_GENESIS"


class FixedSettings(Settings):
  def __init__(self, **kw):
    super().__init__(enabled=False)
    self.v = dict(DEFAULTS, **kw)


def setup(**kw):
  CI_cls = interfaces[CAR]
  CP = CI_cls.get_non_essential_params(CAR)
  CI = CI_cls(CP)
  s = FixedSettings(**kw)
  lac = LatControlTorqueS20(CP.as_reader(), CI, DT_CTRL, s)
  return lac, s, VehicleModel(CP)


def model(lat_accel=1.0):
  md = log.ModelDataV2.new_message()
  n = ModelConstants.IDX_N
  md.acceleration.y = [lat_accel] * n
  md.orientation.x = [0.0] * n
  md.orientation.y = [0.0] * n
  return md


def drive(lac, VM, curvature, n=200, active=True, v=25.0):
  CS = car.CarState.new_message()
  CS.vEgo, CS.steeringPressed = v, False
  params = log.VehicleParameters.new_message()
  out = None
  for _ in range(n):
    out = lac.update(active, CS, VM, params, False, curvature, False, 0.2)
  return out


class TestSettingsMath(unittest.TestCase):
  def test_steer_ratio(self):
    self.assertAlmostEqual(steer_ratio(15.0, 100, 0), 15.0)
    self.assertAlmostEqual(steer_ratio(15.0, 90, 0), 13.5)
    self.assertAlmostEqual(steer_ratio(15.0, 90, 160), 16.0)  # CustomSR wins
    self.assertAlmostEqual(steer_ratio(15.0, 500, 0), 15.0)  # out of range: as learned

  def test_delay(self):
    self.assertAlmostEqual(lat_delay(0.25, 0), 0.25)
    self.assertAlmostEqual(lat_delay(0.25, 40), 0.40)


class TestNNModel(unittest.TestCase):
  def test_dh_model(self):
    path = nn_model_path(CAR)
    self.assertIsNotNone(path)
    m = FluxModel(path)
    self.assertEqual(m.input_size, 18)
    zero = m.evaluate([20.0, 0.0, 0.0, 0.0])
    left = m.evaluate([20.0, 1.5, 0.0, 0.0])
    right = m.evaluate([20.0, -1.5, 0.0, 0.0])
    self.assertLess(abs(zero), 0.1)
    self.assertGreater(left, zero)  # more lateral acceleration, more torque, symmetric-ish
    self.assertLess(right, zero)
    self.assertIsNone(nn_model_path("HONDA_CIVIC_NOT_A_MODEL"))


class TestController(unittest.TestCase):
  def test_defaults_are_master(self):
    lac, _, VM = setup()
    ref_cls = interfaces[CAR]
    CP = ref_cls.get_non_essential_params(CAR)
    ref = lct.LatControlTorque(CP.as_reader(), ref_cls(CP), DT_CTRL)
    a = drive(lac, VM, 0.002)
    b = drive(ref, VM, 0.002)
    self.assertAlmostEqual(a[0], b[0], places=6)

  def test_custom_tune_and_back(self):
    lac, s, VM = setup(LateralTorqueCustom=1, LateralTorqueAccelFactor=2000, LateralTorqueFriction=50)
    drive(lac, VM, 0.0, n=2)
    self.assertAlmostEqual(lac.torque_params.latAccelFactor, 2.0)
    self.assertAlmostEqual(lac.torque_params.friction, 0.05)
    lac.update_torque_parameters(3.0, 0.0, 0.2)  # torqued's values are ignored meanwhile
    self.assertAlmostEqual(lac.torque_params.latAccelFactor, 2.0)
    s.v["LateralTorqueCustom"] = 0
    drive(lac, VM, 0.0, n=2)
    self.assertAlmostEqual(lac.torque_params.latAccelFactor, lac.car_tune[0])
    lac.update_torque_parameters(3.0, 0.0, 0.2)
    self.assertAlmostEqual(lac.torque_params.latAccelFactor, 3.0)

  def test_kf_scales_feedforward(self):
    lac, s, VM = setup(LateralTorqueCustom=1, LateralTorqueKf=150)
    _, _, log1 = drive(lac, VM, 0.002, n=1)
    s.v["LateralTorqueKf"] = 100
    _, _, log2 = drive(lac, VM, 0.002, n=1)
    self.assertAlmostEqual(log1.f, 1.5 * log2.f, places=5)

  def test_nnff_switches_only_while_inactive(self):
    lac, s, VM = setup(NNFF=1)
    lac.model_data = model(1.0)
    drive(lac, VM, 0.002, n=5, active=True)
    self.assertFalse(lac.use_nnff)  # engaged: stays on master's controller
    drive(lac, VM, 0.002, n=1, active=False)
    self.assertTrue(lac.use_nnff)
    torque, _, plog = drive(lac, VM, 1.0 / 25 ** 2, n=100, active=True)  # 1 m/s^2 left
    self.assertTrue(np.isfinite(torque))
    self.assertTrue(plog.active)
    self.assertLess(torque, 0.0)  # left is negative torque here (master's sign), like master's controller
    self.assertLessEqual(abs(torque), lac.steer_max)
    ref, _, _ = drive(setup()[0], VM, 1.0 / 25 ** 2, n=100, active=True)
    self.assertEqual(np.sign(torque), np.sign(ref))

  def test_nnff_without_model_data_uses_master(self):
    lac, _, VM = setup(NNFF=1)
    drive(lac, VM, 0.0, n=1, active=False)
    self.assertTrue(lac.use_nnff)
    lac.model_data = None
    torque, _, plog = drive(lac, VM, 0.002, n=5)
    self.assertTrue(np.isfinite(torque))


if __name__ == "__main__":
  unittest.main()
