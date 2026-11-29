"""
Integration: the real controlsd with the DH CarParams and MAD on: longitudinal (CC.longActive) only while card's
s20Mad says SET/RES engaged it; steering (latActive) with selfdrived engaged alone; the SCC is not shown as
overridden while only steering is on. Without MAD controlsd is master's. Needs the native build: skipped without it.
"""
import time, unittest

try:
  import openpilot.cereal.messaging as messaging
  from openpilot.common.params import Params
  from openpilot.common.prefix import OpenpilotPrefix
  HAVE_NATIVE = True
except Exception:  # noqa: BLE001
  HAVE_NATIVE = False


@unittest.skipUnless(HAVE_NATIVE, "needs msgq / params built")
class TestMadControlsd(unittest.TestCase):
  def setUp(self):
    self.prefix = OpenpilotPrefix()
    self.prefix.__enter__()

  def tearDown(self):
    self.prefix.__exit__(None, None, None)

  def _controls(self, mad):
    from opendbc.car.hyundai.values import HyundaiSafetyFlags
    from openpilot.selfdrive.controls.controlsd import Controls
    from s20.tests.test_mad_card import dh_interface
    ci, _ = dh_interface()
    if mad:
      ci.CP.safetyConfigs[-1].safetyParam |= HyundaiSafetyFlags.S20_MAD.value
    Params().put("CarParams", ci.CP.to_bytes())
    return Controls()

  def _run(self, c, pm, long_engaged, n=30):
    CC = None
    for _ in range(n):
      ss = messaging.new_message("selfdriveState")
      ss.selfdriveState.enabled = ss.selfdriveState.active = True
      pm.send("selfdriveState", ss)
      cs = messaging.new_message("carState")
      cs.carState.vEgo = 20.
      cs.carState.canValid = True
      pm.send("carState", cs)
      mad = messaging.new_message("s20Mad")
      mad.s20Mad.enabled, mad.s20Mad.longEngaged = True, long_engaged
      pm.send("s20Mad", mad)
      time.sleep(0.01)
      c.sm.update(0)
      CC, _ = c.state_control()
      c.publish(CC, _)
    return CC

  def test_long_only_with_set_res(self):
    c = self._controls(mad=True)
    self.assertTrue(c.mad)
    pm = messaging.PubMaster(["selfdriveState", "carState", "s20Mad"])
    time.sleep(0.2)
    CC = self._run(c, pm, long_engaged=False)
    self.assertTrue(CC.enabled and CC.latActive)
    self.assertFalse(CC.longActive)
    self.assertFalse(CC.cruiseControl.override)  # steering alone is not a gas override
    CC = self._run(c, pm, long_engaged=True)
    self.assertTrue(CC.longActive)

  def test_without_mad_is_master(self):
    c = self._controls(mad=False)
    self.assertFalse(c.mad)
    pm = messaging.PubMaster(["selfdriveState", "carState", "s20Mad"])
    time.sleep(0.2)
    CC = self._run(c, pm, long_engaged=False)
    self.assertTrue(CC.longActive)  # master: enabled = longitudinal too


if __name__ == "__main__":
  unittest.main()
