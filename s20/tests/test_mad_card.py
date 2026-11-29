"""
Integration: the real card (openpilot/selfdrive/car/card.py) with the Genesis DH interface (SCC harness on bus 2,
openpilot longitudinal) and the S20 patches, fed CAN frames over msgq like pandad does:
  - MadModeEnabled / McanHudTbt set the panda flags in CarParams
  - cruise MAIN comes from the radar's SCC11 (bus 2), SET starts longitudinal once steering is engaged,
    CANCEL stops it, the set speed follows the buttons, s20Mad is published
  - with guidance in s20navid's guide file, stock HUD frames go out on bus 1 in sendcan
Needs the native build (msgq, params): skipped without it.
"""
import json, os, tempfile, time, unittest

try:
  import openpilot.cereal.messaging as messaging
  from openpilot.common.params import Params
  from openpilot.common.prefix import OpenpilotPrefix
  HAVE_NATIVE = True
except Exception:  # noqa: BLE001  (no msgq build)
  HAVE_NATIVE = False


def dh_interface():
  from opendbc.car import gen_empty_fingerprint
  from opendbc.car.car_helpers import interfaces
  from opendbc.car.hyundai.values import CAR
  fp = gen_empty_fingerprint()
  fp[0] = {0x251: 8, 0x386: 8, 0x4F1: 4, 0x2B0: 5, 0x260: 8, 0x394: 8, 0x371: 8, 0x316: 8}
  fp[2] = {0x420: 8, 0x421: 8, 0x340: 8}  # SCC harness: the radar on bus 2
  CI = interfaces[CAR.HYUNDAI_GENESIS]
  CP = CI.get_params(CAR.HYUNDAI_GENESIS, fp, [], alpha_long=True, is_release=False, docs=False)
  return CI(CP), CI.RadarInterface(CP) if hasattr(CI, "RadarInterface") else None


@unittest.skipUnless(HAVE_NATIVE, "needs msgq / params built")
class TestMadCard(unittest.TestCase):
  def setUp(self):
    self.prefix = OpenpilotPrefix()
    self.prefix.__enter__()
    self.tmp = tempfile.TemporaryDirectory()
    self.saved_navi_dir = os.environ.get("S20_NAVI_DIR")
    os.environ["S20_NAVI_DIR"] = self.tmp.name
    params = Params()
    params.put_bool("IsMetric", True)
    params.put_bool("OpenpilotEnabledToggle", True)
    from s20.navi import params_extra
    params_extra._dir = None
    for k, v in (("MadModeEnabled", 1), ("McanHudTbt", 1)):
      params_extra.put_int(k, v)

  def tearDown(self):
    from s20.navi import params_extra
    params_extra._dir = None  # it cached this test's params dir
    if self.saved_navi_dir is None:
      os.environ.pop("S20_NAVI_DIR", None)
    else:
      os.environ["S20_NAVI_DIR"] = self.saved_navi_dir
    self.prefix.__exit__(None, None, None)
    self.tmp.cleanup()

  def _car(self):
    from opendbc.car.car_helpers import interfaces
    from openpilot.selfdrive.car.card import Car
    ci, _ = dh_interface()
    ri = interfaces[ci.CP.carFingerprint].RadarInterface(ci.CP)
    return Car(ci, ri)

  def test_flags_main_set_cancel_and_hud(self):
    from opendbc.can import CANPacker
    from opendbc.car.can_definitions import CanData
    from opendbc.car.hyundai.values import HyundaiSafetyFlags
    from openpilot.selfdrive.pandad import can_list_to_can_capnp
    from s20.hud import navi_route

    car = self._car()
    self.assertTrue(car.mad)
    param = car.CP.safetyConfigs[-1].safetyParam
    self.assertTrue(param & HyundaiSafetyFlags.S20_MAD and param & HyundaiSafetyFlags.S20_MCAN_TX and
                    param & HyundaiSafetyFlags.CAMERA_SCC and param & HyundaiSafetyFlags.LONG)
    self.assertIsNotNone(car.mcan_hud)

    packer = CANPacker("hyundai_can_generated")
    pm = messaging.PubMaster(["can", "carControl", "onroadEvents"])
    sub = messaging.SubMaster(["s20Mad"])
    sendcan = messaging.sub_sock("sendcan", conflate=False, timeout=50)
    time.sleep(0.2)

    def step(main=1, button=0, enabled=False, kph=0.):
      wheel = kph  # the packer applies the DBC scale
      frames = [
        packer.make_can_msg("SCC11", 2, {"MainMode_ACC": main}),
        packer.make_can_msg("SCC12", 2, {}),
        packer.make_can_msg("CLU11", 0, {"CF_Clu_CruiseSwState": button}),
        packer.make_can_msg("WHL_SPD11", 0, {f"WHL_SPD_{w}": wheel for w in ("FL", "FR", "RL", "RR")}),
      ]
      pm.send("can", can_list_to_can_capnp([CanData(*f) for f in frames]))
      cc = messaging.new_message("carControl")
      cc.carControl.enabled = enabled
      pm.send("carControl", cc)
      pm.send("onroadEvents", messaging.new_message("onroadEvents", 0))
      time.sleep(0.01)
      CS, RD = car.state_update()
      car.state_publish(CS, RD)
      return CS

    CS = None
    for _ in range(20):
      CS = step(main=1)
    self.assertTrue(CS.cruiseState.available)  # MAIN from the radar's SCC11 on bus 2
    self.assertFalse(car.mad_long.long_engaged)

    for _ in range(10):
      step(main=1, enabled=True, kph=72)  # steering engaged (selfdrived) by MAIN
    step(main=1, button=2, enabled=True, kph=72)  # SET press
    for _ in range(5):
      CS = step(main=1, enabled=True, kph=72)  # released
    self.assertTrue(car.mad_long.long_engaged)
    self.assertAlmostEqual(CS.vCruise, 72, delta=1.5)
    step(main=1, button=1, enabled=True, kph=72)  # RES +1
    CS = step(main=1, enabled=True, kph=72)
    self.assertAlmostEqual(CS.vCruise, 73, delta=1.5)
    sub.update(100)
    self.assertTrue(sub.seen["s20Mad"] and sub["s20Mad"].enabled and sub["s20Mad"].longEngaged and sub["s20Mad"].mainOn)

    step(main=1, button=4, enabled=True, kph=72)  # CANCEL: longitudinal only
    CS = step(main=1, enabled=True, kph=72)
    self.assertFalse(car.mad_long.long_engaged)
    self.assertEqual(CS.vCruise, 255)

    # stock HUD: a right turn in the guide file -> 0x115 on bus 1 in sendcan
    now = int(time.time() * 1000)
    guide = {"updated_at_ms": now, "stream_updated_at_ms": {"guidance_current": now},
             "guidance_current": {"turn_type": 13, "distance_m": 290, "main_text": "서동탄역"}}
    path = os.path.join(self.tmp.name, "guide.json")
    with open(path, "w") as f:
      json.dump(guide, f)
    car.mcan_hud.route = navi_route.NavigationRouteData(path)
    sent = []
    for _ in range(20):
      CS = step(main=1, enabled=True, kph=40)
      cc_msg = messaging.new_message("carControl")
      cc_msg.carControl.enabled = True
      car.controls_update(CS, cc_msg.as_reader().carControl)  # card gets a reader from SubMaster
      for m in messaging.drain_sock(sendcan):
        sent += [(c.address, c.src, bytes(c.dat)) for c in m.sendcan]
    hud = [d.hex() for a, b, d in sent if a == 0x115 and b == 1]
    self.assertIn("0d08110c01220090", hud)  # right turn 290 m, as the AVN draws it
    self.assertFalse([a for a, b, _ in sent if b == 1 and a not in (0x115, 0x123, 0x1E5, 0x4A9)])


if __name__ == "__main__":
  unittest.main()
