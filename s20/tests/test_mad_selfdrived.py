"""
Integration: the real selfdrived (update_events + state machine) with the Genesis DH CarParams and MAD on:
MAIN on engages steering, brake and CANCEL keep it, MAIN off disengages, GAP cycles the personality, reverse then
D at 5 km/h re-engages. Events about the rest of the system (processes, sensors, calibration: not running in a
test) are left out; the engagement events are the real ones. Needs the native build: skipped without it.
"""
import unittest

try:
  import openpilot.cereal.messaging  # noqa: F401  (msgq built)
  from openpilot.common.params import Params
  from openpilot.common.prefix import OpenpilotPrefix
  HAVE_NATIVE = True
except Exception:  # noqa: BLE001
  HAVE_NATIVE = False


@unittest.skipUnless(HAVE_NATIVE, "needs msgq / params built")
class TestMadSelfdrived(unittest.TestCase):
  def setUp(self):
    self.prefix = OpenpilotPrefix()
    self.prefix.__enter__()
    Params().put_bool("OpenpilotEnabledToggle", True)

  def tearDown(self):
    self.prefix.__exit__(None, None, None)

  def _selfdrived(self):
    from opendbc.car.hyundai.values import HyundaiSafetyFlags
    from openpilot.selfdrive.selfdrived.selfdrived import SelfdriveD
    from s20.tests.test_mad_card import dh_interface
    ci, _ = dh_interface()
    ci.CP.safetyConfigs[-1].safetyParam |= HyundaiSafetyFlags.S20_MAD.value  # as card sets it
    sd = SelfdriveD(CP=ci.CP)
    sd.initialized = True
    self.assertTrue(sd.mad)
    return sd

  def test_engagement(self):
    from opendbc.car.structs import car
    from openpilot.cereal import log
    E = log.OnroadEvent.EventName
    keep = {E.buttonEnable, E.pcmEnable, E.pcmDisable, E.buttonCancel, E.pedalPressed, E.wrongCarMode,
            E.preEnableStandstill, E.gasPressedOverride, E.reverseGear, E.wrongGear, E.resumeBlocked,
            E.personalityChanged}
    sd = self._selfdrived()
    BT, G = car.CarState.ButtonEvent.Type, car.CarState.GearShifter

    def step(main=True, kph=60., buttons=(), brake=False, gear=G.drive):
      CS = car.CarState.new_message()
      CS.canValid = True
      CS.vEgo = kph / 3.6
      CS.standstill = kph < 0.1
      CS.cruiseState.available = main
      CS.gearShifter = gear
      CS.brakePressed = brake
      CS.buttonEvents = [car.CarState.ButtonEvent(type=t, pressed=p) for t, p in buttons]
      # opendbc's interface sets this on a SET/RES release with openpilot longitudinal (update_button_enable)
      CS.buttonEnable = any(t in (BT.accelCruise, BT.decelCruise) and not p for t, p in buttons)
      sd.update_events(CS)
      sd.events.events = [e for e in sd.events.events if e in keep]
      sd.enabled, sd.active = sd.state_machine.update(sd.events)
      sd.CS_prev = CS
      return sd.enabled

    self.assertFalse(step(main=False))
    self.assertTrue(step(main=True))                 # MAIN on: steering engaged
    self.assertTrue(step(brake=True))                # brake: still engaged
    self.assertTrue(step(brake=True, kph=30))
    self.assertTrue(step())
    self.assertTrue(step(buttons=[(BT.cancel, True)]))   # CANCEL: still engaged
    self.assertTrue(step(buttons=[(BT.cancel, False)]))
    self.assertFalse(step(main=False))               # MAIN off: disengaged
    self.assertFalse(step(main=False))
    self.assertTrue(step(main=True))                 # again

    p0 = sd.personality
    step(buttons=[(BT.gapAdjustCruise, True)])
    step(buttons=[(BT.gapAdjustCruise, False)])
    self.assertEqual(sd.personality, (p0 + 1) % 3)   # GAP: next step (closer -> farther)

    self.assertFalse(step(kph=0, gear=G.reverse))    # reverse disengages
    self.assertFalse(step(kph=3, gear=G.drive))
    self.assertTrue(step(kph=6, gear=G.drive))       # back in D at 5 km/h: steering again

    # SET with MAIN on while disengaged engages (card then starts longitudinal on the same release)
    self.assertFalse(step(main=False))
    self.assertFalse(step(main=False, buttons=[(BT.decelCruise, True)]))
    self.assertFalse(step(main=False, buttons=[(BT.decelCruise, False)]))  # MAIN off: no
    sd.CS_prev.cruiseState.available = True  # MAIN already on, no rising edge
    self.assertFalse(step(main=True))
    self.assertFalse(step(main=True, buttons=[(BT.decelCruise, True)]))
    self.assertTrue(step(main=True, buttons=[(BT.decelCruise, False)]))


if __name__ == "__main__":
  unittest.main()
