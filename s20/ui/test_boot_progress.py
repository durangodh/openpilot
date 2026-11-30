"""The start screen's "openpilot booting N%" (s20/ui/app/.../BootProgress.java) on made-up boot marks: stage weights
from the last boot (its build taken out), never ahead of the real stages, never back, 100 at the first screen data,
a restart from 0. Needs javac."""
import os, shutil, subprocess, tempfile, unittest

APP = os.path.join(os.path.dirname(os.path.abspath(__file__)), "app")


@unittest.skipUnless(shutil.which("javac"), "needs javac")
class TestBootProgress(unittest.TestCase):
  def test_checks(self):
    with tempfile.TemporaryDirectory() as d:
      subprocess.run(["javac", "-d", d, os.path.join(APP, "src", "ai", "s20", "ui", "BootProgress.java"),
                      os.path.join(APP, "test", "ai", "s20", "ui", "BootProgressCheck.java")], check=True, capture_output=True)
      r = subprocess.run(["java", "-cp", d, "ai.s20.ui.BootProgressCheck"], capture_output=True, text=True)
      self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


if __name__ == "__main__":
  unittest.main()
