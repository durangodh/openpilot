"""
g_blinker's MDPS fault fix and steering torque on the Genesis DH (opendbc patch), on the real Hyundai interface fed CAN:
  - the MDPS12 fault bits (ToiUnavail / ToiFlt, also on in hard turns while the MDPS steers) are not a temporary
    fault any more (master cut the torque and soft-disabled on them)
  - s20MdpsNotSteering: the request was sent but the MDPS has not taken it (ToiActive 0) for 0.5 s, not while the
    driver turns the wheel or at standstill -> openpilot's steerTempUnavailableSilent warning (no disengage)
  - STEER_MAX 409 and the panda flag that allows it
"""
import unittest

from opendbc.can import CANPacker
from opendbc.car.can_definitions import CanData
from opendbc.car.hyundai.values import CarControllerParams, HyundaiSafetyFlags

from s20.tests.test_mad_card import dh_interface


class TestMdpsFault(unittest.TestCase):
  def setUp(self):
    self.ci, _ = dh_interface()
    self.packer = CANPacker("hyundai_can_generated")
    self.t = 0

  def step(self, toi_active=0, toi_unavail=0, toi_flt=0, kph=60.0, driver_torque=0, request=True):
    self.ci.CC.lkas_request_sent = request
    frames = [
      self.packer.make_can_msg("MDPS12", 0, {"CF_Mdps_ToiActive": toi_active, "CF_Mdps_ToiUnavail": toi_unavail,
                                             "CF_Mdps_ToiFlt": toi_flt, "CR_Mdps_StrColTq": driver_torque}),
      self.packer.make_can_msg("WHL_SPD11", 0, {f"WHL_SPD_{w}": kph for w in ("FL", "FR", "RL", "RR")}),
    ]
    self.t += 10_000_000
    return self.ci.update([(self.t, [CanData(*f) for f in frames])])

  def test_fault_bits_are_not_a_temporary_fault(self):
    for _ in range(20):
      CS = self.step(toi_active=1, toi_unavail=1, toi_flt=1)
    self.assertFalse(CS.steerFaultTemporary)
    self.assertFalse(CS.s20MdpsNotSteering)  # the MDPS is still steering

  def test_not_steering_for_half_a_second(self):
    states = [self.step(toi_active=0).s20MdpsNotSteering for _ in range(60)]
    first = states.index(True)
    self.assertTrue(49 <= first <= 51, first)  # 50 frames at 100 Hz (the very first frame only sets the speed up)
    self.assertTrue(all(states[first:]))
    self.assertFalse(self.step(toi_active=1).s20MdpsNotSteering)  # it took the request again

  def test_no_warning_without_request_or_while_driver_steers_or_stopped(self):
    for kw in ({"request": False}, {"driver_torque": 400}, {"kph": 0.0}):
      self.setUp()
      for _ in range(80):
        CS = self.step(toi_active=0, **kw)
      self.assertFalse(CS.s20MdpsNotSteering, kw)

  def test_torque_409(self):
    self.assertEqual(CarControllerParams(self.ci.CP).STEER_MAX, 409)
    self.assertTrue(self.ci.CP.safetyConfigs[-1].safetyParam & HyundaiSafetyFlags.S20_TORQUE_409)

  def test_warning_event(self):
    try:
      from openpilot.selfdrive.car.car_events import CarEvents
      from openpilot.cereal import log
    except Exception as e:  # noqa: BLE001
      raise unittest.SkipTest(f"car_events: {e}") from None
    ev = CarEvents(self.ci.CP)
    from opendbc.car.structs import car
    CS = car.CarState.new_message(s20MdpsNotSteering=True, canValid=True)
    cc = car.CarControl.new_message()
    names = [e.name for e in ev.update(CS.as_reader(), CS.as_reader(), cc.as_reader()).to_msg()]
    self.assertIn(log.OnroadEvent.EventName.steerTempUnavailableSilent, names)
    self.assertNotIn(log.OnroadEvent.EventName.steerTempUnavailable, names)


if __name__ == "__main__":
  unittest.main()
