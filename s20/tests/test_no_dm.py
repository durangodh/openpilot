"""
s20 has no cabin camera and no driver monitoring (left out on purpose): the real selfdrived on the S20 must not wait for
driverMonitoringState / cabinCameraState (commIssue, cameraMalfunction would block engaging), no DM alerts, and the
manager does not start dmonitoringmodeld / dmonitoringd. Every other service selfdrived checks is published on the S20.
Unlike test_mad_selfdrived no events are filtered here. Needs the native build.
"""
import os, unittest

try:
  import openpilot.cereal.messaging  # noqa: F401
  from openpilot.common.params import Params
  from openpilot.common.prefix import OpenpilotPrefix
  HAVE_NATIVE = True
except Exception:
  HAVE_NATIVE = False

NOT_ON_S20 = {"driverMonitoringState", "cabinCameraState"}


@unittest.skipUnless(HAVE_NATIVE, "needs msgq / params built")
class TestNoDm(unittest.TestCase):
  def setUp(self):
    self.prefix = OpenpilotPrefix()
    self.prefix.__enter__()
    Params().put_bool("OpenpilotEnabledToggle", True)

  def tearDown(self):
    self.prefix.__exit__(None, None, None)

  def selfdrived(self, s20):
    from openpilot.selfdrive.selfdrived import selfdrived as sdm
    from s20.tests.test_mad_card import dh_interface
    ci, _ = dh_interface()
    saved, sdm.S20 = sdm.S20, s20
    try:
      sd = sdm.SelfdriveD(CP=ci.CP)
    finally:
      sdm.S20 = saved
    sd.initialized = True
    sm = sd.sm
    for s in sm.services:  # everything the S20 publishes is fine
      if s not in NOT_ON_S20:
        sm.alive[s] = sm.valid[s] = sm.freq_ok[s] = sm.seen[s] = True
    return sd

  def events(self, sd):
    from opendbc.car.structs import car
    CS = car.CarState.new_message()
    CS.canValid = True
    CS.vEgo = 20.0
    CS.cruiseState.available = True
    CS.gearShifter = car.CarState.GearShifter.drive
    sd.update_events(CS)
    return set(sd.events.events)

  def test_s20_does_not_wait_for_dm(self):
    from openpilot.cereal import log
    E = log.OnroadEvent.EventName
    blocked = {E.commIssue, E.commIssueAvgFreq, E.cameraMalfunction, E.tooDistracted}
    # master (comma 3): without DM / cabin camera it blocks
    self.assertTrue(self.events(self.selfdrived(False)) & blocked)
    sd = self.selfdrived(True)
    self.assertTrue(NOT_ON_S20 <= set(sd.sm.ignore_alive))
    ev = self.events(sd)
    self.assertFalse(ev & blocked, [str(e) for e in ev])
    self.assertFalse({e for e in ev if "driverDistracted" in str(E.schema.node.enum.enumerants[e].name)
                      or "driverUnresponsive" in str(E.schema.node.enum.enumerants[e].name)})

  def test_manager_skips_dm_processes(self):
    import importlib
    from openpilot.system.manager import process_config as pc
    saved = os.environ.get("S20")
    os.environ["S20"] = "1"
    try:
      s20 = importlib.reload(pc)
      enabled = {n for n, p in s20.managed_processes.items() if p.enabled}
      self.assertFalse({"dmonitoringmodeld", "dmonitoringd"} & enabled)
      self.assertIn("s20camerad", enabled)
    finally:
      if saved is None:
        os.environ.pop("S20", None)
      else:
        os.environ["S20"] = saved
      importlib.reload(pc)


if __name__ == "__main__":
  unittest.main()
