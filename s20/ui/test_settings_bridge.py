import json, os, tempfile, unittest

from s20.ui.settings_bridge import SettingsBridge


class FakeParams:
  def __init__(self):
    self.d = {}

  def get_bool(self, k):
    return bool(self.d.get(k, False))

  def put_bool(self, k, v):
    self.d[k] = bool(v)

  def get(self, k, return_default=False):
    if k in self.d:
      return self.d[k]
    return {"LongitudinalPersonality": 1, "InitialCruiseSpeedKph": 40}.get(k) if return_default else None

  def put(self, k, v):
    self.d[k] = v

  def remove(self, k):
    self.d.pop(k, None)


class TestSettingsBridge(unittest.TestCase):
  def setUp(self):
    self.tmp = tempfile.TemporaryDirectory()
    self.p = FakeParams()
    os.makedirs(os.path.join(self.tmp.name, "params"))
    self.b = SettingsBridge(self.p, os.path.join(self.tmp.name, "cmd"), os.path.join(self.tmp.name, "params"))

  def tearDown(self):
    self.tmp.cleanup()

  def send(self, cmd, engaged=False):
    with open(os.path.join(self.b.cmd_dir, f"{len(os.listdir(self.b.cmd_dir)):03d}.json"), "w") as f:
      json.dump(cmd, f)
    self.b.poll(engaged)
    return self.b.last

  def test_bool_and_defaults(self):
    v = self.b.values()
    self.assertEqual(v["LongitudinalPersonality"], 1)
    self.assertFalse(v["IsMetric"])
    self.assertTrue(self.send({"id": "a", "op": "put_bool", "key": "IsMetric", "value": True})["ok"])
    self.assertTrue(self.b.values()["IsMetric"])
    self.assertEqual(os.listdir(self.b.cmd_dir), [])

  def test_rejects_unknown_and_out_of_range(self):
    self.assertFalse(self.send({"op": "put_bool", "key": "DongleId", "value": True})["ok"])
    self.assertFalse(self.send({"op": "put_int", "key": "LongitudinalPersonality", "value": 5})["ok"])
    self.assertTrue(self.send({"op": "put_int", "key": "InitialCruiseSpeedKph", "value": 100})["ok"])
    self.assertEqual(self.p.d["InitialCruiseSpeedKph"], 100)

  def test_restart_keys_and_calibration_blocked_while_engaged(self):
    self.assertFalse(self.send({"op": "put_bool", "key": "OpenpilotEnabledToggle", "value": False}, engaged=True)["ok"])
    self.assertFalse(self.send({"op": "reset_calib"}, engaged=True)["ok"])
    self.p.d["CalibrationParams"] = b"x"
    self.assertTrue(self.send({"op": "reset_calib"})["ok"])
    self.assertNotIn("CalibrationParams", self.p.d)
    self.assertTrue(self.p.d["OnroadCycleRequested"])

  def test_debug_modes_exclusive(self):
    self.send({"op": "put_bool", "key": "JoystickDebugMode", "value": True})
    self.send({"op": "put_bool", "key": "LateralManeuverMode", "value": True})
    self.assertFalse(self.p.d["JoystickDebugMode"])
    self.assertTrue(self.p.d["LateralManeuverMode"])

  def test_github_keys(self):
    self.assertFalse(self.send({"op": "github_keys", "value": "bad user!"})["ok"])
    self.p.d["GithubUsername"], self.p.d["GithubSshKeys"] = "x", "ssh-rsa AAA"
    self.assertTrue(self.send({"op": "github_keys", "value": ""})["ok"])
    self.assertNotIn("GithubSshKeys", self.p.d)

  def test_navi_extra_settings(self):
    self.assertEqual(self.b.values()["S20NaviSpeedCtrl"], 0)  # off by default
    self.assertTrue(self.send({"op": "put_extra", "key": "S20NaviSpeedCtrl", "value": 1})["ok"])
    self.assertEqual(self.b.values()["S20NaviSpeedCtrl"], 1)
    self.assertFalse(self.send({"op": "put_extra", "key": "AutoNaviSpeedBumpSpeed", "value": 200})["ok"])
    self.assertFalse(self.send({"op": "put_extra", "key": "DongleId", "value": 1})["ok"])
    self.assertTrue(self.send({"op": "put_extra", "key": "EonClusterHudTheme", "value": 2})["ok"])  # HUD panel
    self.assertEqual(self.b.values()["EonClusterHudTheme"], 2)
    self.assertTrue(self.send({"op": "put_extra", "key": "EonClusterHudViewPitch", "value": -30})["ok"])
    self.assertFalse(self.send({"op": "put_extra", "key": "EonClusterHudMapScaleTmap", "value": 10})["ok"])

  def test_carrot_hud_toggle(self):  # g_blinker ShowCarrotHud: the left HUD box, shown by default
    self.assertEqual(self.b.values()["ShowCarrotHud"], 1)
    self.assertTrue(self.send({"op": "put_extra", "key": "ShowCarrotHud", "value": 0})["ok"])
    self.assertEqual(self.b.values()["ShowCarrotHud"], 0)
    self.assertFalse(self.send({"op": "put_extra", "key": "ShowCarrotHud", "value": 2})["ok"])

  def test_camera_focus_setting(self):  # S20CamFocus: x100 HAL units, 0 = autofocus; s20uid mirrors it for the bridge
    self.assertEqual(self.b.values()["S20CamFocus"], 155)
    self.assertTrue(self.send({"op": "put_extra", "key": "S20CamFocus", "value": 180})["ok"])
    self.assertEqual(self.b.values()["S20CamFocus"], 180)
    self.assertFalse(self.send({"op": "put_extra", "key": "S20CamFocus", "value": 400})["ok"])
    from s20.ui.s20uid import focus_text
    self.assertEqual(focus_text(180), "1.80d")
    self.assertEqual(focus_text(0), "auto")

  def test_remote_learn(self):
    import os
    self.assertTrue(self.send({"op": "remote_learn", "value": "lane_left|short"})["ok"])
    raw = open(os.path.join(self.b.extra_dir, "BtRemoteLearn")).read().split("|")
    self.assertEqual(raw[:2], ["lane_left", "short"])
    self.assertRegex(raw[2], r"^[0-9a-f]{32}$")  # bt_remote's learn_request format
    from s20.glb.bt_remote import learn_request
    self.assertEqual(learn_request("|".join(raw))[:2], ("lane_left", "short"))
    self.assertFalse(self.send({"op": "remote_learn", "value": "reboot|short"})["ok"])
    self.assertFalse(self.send({"op": "remote_learn", "value": "res|triple"})["ok"])
    self.assertTrue(self.send({"op": "remote_learn_cancel"})["ok"])
    self.assertFalse(os.path.exists(os.path.join(self.b.extra_dir, "BtRemoteLearn")))
    open(os.path.join(self.b.extra_dir, "BtRemoteMapping"), "w").write("{}")
    self.assertTrue(self.send({"op": "remote_clear"})["ok"])
    self.assertFalse(os.path.exists(os.path.join(self.b.extra_dir, "BtRemoteMapping")))

  def test_bad_file_is_dropped(self):
    with open(os.path.join(self.b.cmd_dir, "bad.json"), "w") as f:
      f.write("{not json")
    self.b.poll(False)
    self.assertFalse(self.b.last["ok"])
    self.assertEqual(os.listdir(self.b.cmd_dir), [])


if __name__ == "__main__":
  unittest.main()
