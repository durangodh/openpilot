"""Korean alerts (s20/ui/alert_ko.py): every fixed text of master's and g_blinker's events, and the texts master makes
while driving (numbers kept)."""
import json, os, re, unittest

from s20.ui.alert_ko import ko
from s20.ui.glb_alerts import words

KEEP = {"openpilot", "G  E  N  E  S  I  S"}  # names
HANGUL = re.compile("[가-힣]")


def untranslated(texts):
  return sorted(t for t in texts if t and t not in KEEP and not HANGUL.search(ko(t)))


class TestKo(unittest.TestCase):
  def test_g_blinker_table(self):
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "glb_alerts.json"), encoding="utf8") as f:
      table = json.load(f)
    self.assertEqual(untranslated({s for by in table.values() for v in by.values() for s in v}), [])

  def test_master_events(self):
    try:
      from openpilot.selfdrive.selfdrived import events as ev
    except Exception as e:  # noqa: BLE001
      raise unittest.SkipTest(f"master events: {e}") from None
    texts = {s for by in ev.EVENTS.values() for a in by.values() if isinstance(a, ev.Alert)
             for s in (a.alert_text_1, a.alert_text_2)}
    self.assertGreater(len(texts), 100)
    self.assertEqual(untranslated(texts), [])

  def test_texts_with_numbers(self):
    for en, k in (("Drive above 30 km/h to engage", "30 km/h 이상에서 인게이지됩니다"),
                  ("Drive Above 15 mph", "15 mph 이상으로 주행하세요"),
                  ("Steer Assist Unavailable Below 60 km/h", "60 km/h 이하 조향 불가"),
                  ("Calibrating: 42%", "캘리중: 42%"), ("Recalibrating: 7%", "재캘리중: 7%"),
                  ("3 minutes Left", "3분 남음"), ("1 minute Left", "1분 남음"), ("97% full", "97% 사용 중"),
                  ("Remount Device (Pitch: 5.1°, Yaw: -2.0°)", "장치를 다시 장착하세요 (상하: 5.1°, 좌우: -2.0°)"),
                  ("12.5% frames dropped", "프레임 12.5% 누락"), ("Driving Personality: Relaxed", "주행 성향: 편안함"),
                  ("Speed Error: 1.2 m/s", "속도 오류: 1.2 m/s")):
      self.assertEqual(ko(en), k)
    self.assertEqual(ko("something new"), "something new")

  def test_on_screen(self):
    # g_blinker's word first, then Korean
    self.assertEqual(words("laneChange/warning", "Changing Lanes", ""), ("차선변경중", ""))
    self.assertEqual(words("steerTempUnavailable/softDisable", "TAKE CONTROL", "Steering Temporarily Unavailable")[1],
                     "조향 일시 사용불가")
    self.assertEqual(words("calibrationIncomplete/permanent", "Calibrating: 42%", "Drive Above 25 km/h"),
                     ("캘리중: 42%", "25 km/h 이상으로 주행하세요"))
    self.assertEqual(words("someNewEvent/warning", "TAKE CONTROL IMMEDIATELY", ""), ("즉시 핸들을 잡아주세요", ""))


if __name__ == "__main__":
  unittest.main()
