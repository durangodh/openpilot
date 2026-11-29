"""
openpilot's alert sounds on the S20: s20uid's choice (alert_sound.py, soundd.get_audible_alert) and the app's player
(AlertSoundLogic.java) against comma's real soundd: the same alert sequence must give the same samples. The Java part
needs javac, comma's wavs (git lfs) and the native build (soundd imports cereal); skipped without them.
"""
import os, shutil, subprocess, tempfile, unittest
from types import SimpleNamespace as NS

from s20.ui.alert_sound import alert_sound

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.join(HERE, "app")
SOUNDS = os.path.join(HERE, "..", "..", "openpilot", "selfdrive", "assets", "sounds")


class SM(dict):
  def __init__(self, ss=None, recv=0.0):
    super().__init__(selfdriveState=ss)
    self.seen = {"selfdriveState": ss is not None}
    self.recv_time = {"selfdriveState": recv}


class TestChoice(unittest.TestCase):
  def test_alert_sound(self):
    self.assertEqual(alert_sound(SM()), "none")
    ss = NS(alertSound="promptRepeat", enabled=True)
    self.assertEqual(alert_sound(SM(ss, 100.0), 101.0), "promptRepeat")
    # selfdriveState gone while engaged: soundd's timeout alert for 10 s, then quiet
    self.assertEqual(alert_sound(SM(ss, 100.0), 105.5), "warningImmediateSystem")
    self.assertEqual(alert_sound(SM(ss, 100.0), 116.0), "none")
    self.assertEqual(alert_sound(SM(NS(alertSound="none", enabled=False), 100.0), 106.0), "none")


def real_wavs():
  try:
    with open(os.path.join(SOUNDS, "engage.wav"), "rb") as f:
      return f.read(4) == b"RIFF"
  except OSError:
    return False


@unittest.skipUnless(shutil.which("javac") and real_wavs(), "needs javac and comma's wavs (git lfs pull)")
class TestPlayerMatchesSoundd(unittest.TestCase):
  def test_same_samples_as_soundd(self):
    try:
      import numpy as np
      from openpilot.cereal import log
      from openpilot.selfdrive.ui import soundd
    except Exception as e:  # noqa: BLE001
      raise unittest.SkipTest(f"soundd: {e}") from None
    seq = os.path.join(APP, "test", "alert_sequence.txt")
    with tempfile.TemporaryDirectory() as d:
      subprocess.run(["javac", "-d", d, os.path.join(APP, "src", "ai", "s20", "ui", "AlertSoundLogic.java"),
                      os.path.join(APP, "test", "ai", "s20", "ui", "AlertSoundLogicCheck.java")], check=True, capture_output=True)
      out = os.path.join(d, "java.f32")
      r = subprocess.run(["java", "-cp", d, "ai.s20.ui.AlertSoundLogicCheck", SOUNDS, seq, out], capture_output=True, text=True)
      self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
      java = np.fromfile(out, np.float32)
    AA = log.SelfdriveState.AudibleAlert
    s = soundd.Soundd()
    s.current_volume = 0.8
    ref = []
    for line in open(seq):
      name, n = line.split()
      for _ in range(int(n)):
        s.update_alert(AA.none if name == "complete" else getattr(AA, name))  # soundd has no sound for complete
        ref.append(s.get_sound_data(4096))
    ref = np.concatenate(ref).astype(np.float32)
    self.assertEqual(ref.size, java.size)
    self.assertEqual(float(np.abs(ref - java).max()), 0.0)
    self.assertGreater(int((np.abs(ref.reshape(-1, 4096)).max(1) > 0).sum()), 50)


if __name__ == "__main__":
  unittest.main()
