"""g_blinker's alert wording on master's alerts, and its speed camera / bump alert (s20/ui/glb_alerts.py)."""
import unittest

from s20.ui.glb_alerts import TABLE, words, navi_alert


class TestWords(unittest.TestCase):
  def test_table_from_g_blinker(self):
    self.assertGreater(len(TABLE), 80)
    self.assertEqual(TABLE["laneChange"]["warning"], ["차선변경중", ""])
    self.assertEqual(TABLE["slowingDownSpeed"]["permanent"], ["과속카메라감지 감속중", ""])

  def test_master_alert_in_g_blinker_words(self):
    self.assertEqual(words("laneChange/warning", "Changing Lanes", ""), ("차선변경중", ""))
    self.assertEqual(words("laneChangeBlocked/warning", "Car Detected in Blindspot", ""), ("후측방감지", ""))
    self.assertEqual(words("reverseGear/permanent", "Reverse\nGear", ""), ("기어후진", ""))
    self.assertEqual(words("calibrationIncomplete/permanent", "Calibrating: 42%", "Drive Above 25 km/h"),
                     ("캘리중: 42%", "Drive Above 25 km/h"))

  def test_unknown_keeps_master(self):
    self.assertEqual(words("someNewMasterEvent/warning", "A", "B"), ("A", "B"))
    self.assertEqual(words("", "", ""), ("", ""))


class TestNaviAlert(unittest.TestCase):
  def test_camera_and_bump(self):
    cam = {"source": "cam", "cap_kph": 62.0, "active": True}
    self.assertEqual(navi_alert(cam, 80.0, True), "과속카메라감지 감속중")
    self.assertEqual(navi_alert(cam, 80.0, False), "과속카메라감지")  # not slowing: g_blinker's Notice
    self.assertEqual(navi_alert(dict(cam, active=False), 80.0, True), "과속카메라감지")  # speed control off
    self.assertEqual(navi_alert(cam, 60.0, True), "")  # already below the limit
    self.assertEqual(navi_alert({"source": "bump", "cap_kph": 35.0, "active": True}, 50.0, True), "과속방지턱감지 감속중")
    self.assertEqual(navi_alert({"source": "section", "cap_kph": 80.0, "active": True}, 95.0, True), "과속카메라감지 감속중")
    self.assertEqual(navi_alert(None, 80.0, True), "")
    self.assertEqual(navi_alert({"source": "", "cap_kph": 0}, 80.0, True), "")


if __name__ == "__main__":
  unittest.main()
