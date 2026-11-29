"""s20/ui/tune_view.py on real master messages: the car's torque tune until controlsd takes torqued's values, then
those; SR = CarParams / live. And the Remote HUD packet carries the same."""
import unittest

from opendbc.car.structs import car
from openpilot.cereal import log

from s20.ui.tune_view import applied_tune


class SM(dict):
  def __init__(self, **msgs):
    super().__init__(**msgs)
    self.seen = dict.fromkeys(msgs, True)
    self.valid = dict.fromkeys(msgs, True)
    self.alive = dict.fromkeys(msgs, True)


def car_params(torque=True):
  cp = car.CarParams.new_message()
  cp.steerRatio = 14.4
  if torque:
    cp.lateralTuning.init("torque")
    cp.lateralTuning.torque.latAccelFactor, cp.lateralTuning.torque.friction = 2.5, 0.1
  else:
    cp.lateralTuning.init("pid")
  return cp.as_reader()


def torque_params(use=True):
  lt = log.Event.new_message(lateralTorqueParameters={}).lateralTorqueParameters
  lt.useParams, lt.latAccelFactorFiltered, lt.frictionCoefficientFiltered = use, 2.81, 0.087
  return lt


def vehicle(sr=15.2):
  vp = log.Event.new_message(vehicleParameters={}).vehicleParameters
  vp.steerRatio = sr
  return vp


class TestTuneView(unittest.TestCase):
  def test_nothing_yet(self):
    t = applied_tune(SM())
    self.assertEqual((t["laf"], t["friction"], t["sr_base"], t["sr_live"]), (-1, -1, -1, -1))

  def test_car_tune_until_learned(self):
    t = applied_tune(SM(carParams=car_params(), lateralTorqueParameters=torque_params(use=False), vehicleParameters=vehicle()))
    self.assertAlmostEqual(t["laf"], 2.5)
    self.assertAlmostEqual(t["friction"], 0.1, places=5)
    self.assertFalse(t["learned"])
    self.assertAlmostEqual(t["sr_base"], 14.4, places=4)
    self.assertAlmostEqual(t["sr_live"], 15.2, places=4)

  def test_learned_once_used(self):
    sm = SM(carParams=car_params(), lateralTorqueParameters=torque_params(), vehicleParameters=vehicle())
    t = applied_tune(sm)
    self.assertAlmostEqual(t["laf"], 2.81, places=5)
    self.assertAlmostEqual(t["friction"], 0.087, places=5)
    self.assertTrue(t["learned"])
    sm.valid["lateralTorqueParameters"] = False  # controlsd's all_checks fails: back to the car's
    self.assertAlmostEqual(applied_tune(sm)["laf"], 2.5)

  def test_not_a_torque_car(self):
    t = applied_tune(SM(carParams=car_params(torque=False), lateralTorqueParameters=torque_params()))
    self.assertEqual(t["laf"], -1)
    self.assertAlmostEqual(t["sr_base"], 14.4, places=4)

  def test_remote_hud_packet(self):
    from s20.hud import test_remote_hud as th
    from s20.hud import remote_hud as rh
    sm = th.SM(th.SERVICES + ["carParams"])
    sm.data["carParams"] = car_params()
    sm.data["lateralTorqueParameters"] = torque_params()
    sm.data["vehicleParameters"] = vehicle()
    pkt = rh.build_packet(sm, None, None, None, rh.TripReport(), 1)
    self.assertEqual((pkt["latAccelFactor"], pkt["latFriction"], pkt["steerRatio"]), (2.81, 0.087, 15.2))


if __name__ == "__main__":
  unittest.main()
