"""
g_blinker's alert wording on the S20 screen:
  - words(): master's alert (selfdriveState.alertType "eventName/eventType") in g_blinker's text for the same event
    (glb_alerts.json, made from g_blinker's events.py by gen_glb_alerts.py); calibration as g_blinker "캘리중: N%";
    events g_blinker does not have keep master's text; then everything still English in Korean (alert_ko.py)
  - navi_alert(): g_blinker cruise_helper's speed camera / bump alert (slowingDownSpeed / speedBump and their Notice
    forms): while the navigation limit is below the cluster speed, "과속카메라감지" / "과속방지턱감지", plus " 감속중"
    when openpilot is actually slowing for it (speed control on, openpilot longitudinal engaged). No sound, as g_blinker.
"""
import json, os, re

from s20.ui.alert_ko import ko

with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "glb_alerts.json"), encoding="utf8") as _f:
  TABLE: dict = json.load(_f)

# master split g_blinker's "override" event type
_ET = {"overrideLateral": "override", "overrideLongitudinal": "override"}


def words(alert_type: str, text1: str, text2: str) -> tuple[str, str]:
  """g_blinker's wording, then Korean (alert_ko.py) for what is still English"""
  t1, t2 = _glb_words(alert_type, text1, text2)
  return ko(t1), ko(t2)


def _glb_words(alert_type: str, text1: str, text2: str) -> tuple[str, str]:
  name, _, et = (alert_type or "").partition("/")
  if name == "calibrationIncomplete":  # g_blinker calibration_incomplete_alert
    m = re.search(r"(\d+)%", text1 or "")
    return (f"캘리중: {m.group(1)}%" if m else text1), text2
  by_type = TABLE.get(name)
  if by_type:
    t = by_type.get(et) or by_type.get(_ET.get(et, ""))
    if t is not None:
      return t[0], t[1]
  return text1, text2


def navi_alert(cam: dict | None, v_kph: float, long_active: bool) -> str:
  if not cam or cam.get("source") not in ("cam", "bump", "section", "boost"):
    return ""
  cap = float(cam.get("cap_kph") or 0.0)
  if cap < 10.0 or v_kph <= cap:
    return ""
  kind = "과속방지턱감지" if cam.get("source") == "bump" else "과속카메라감지"
  return kind + (" 감속중" if cam.get("active") and long_active else "")
