import unittest

from s20.tests.panda_check import summarize, dbc_names


def frames(spec, secs=10):
  out = []
  for bus, addr, hz in spec:
    out += [(bus, addr)] * int(hz * secs)
  return out


GOOD = [(0, 0x251, 100), (0, 0x386, 50), (0, 0x4F1, 50), (0, 0x2B0, 100), (0, 0x260, 100),
        (2, 0x420, 50), (2, 0x421, 50), (2, 0x340, 100), (1, 0x1E7, 10), (128, 0x340, 100)]


class TestPandaCheck(unittest.TestCase):
  def test_dbc_names(self):
    self.assertEqual(dbc_names("hyundai_2015_ccan.dbc").get(0x421), "SCC12")
    self.assertTrue(dbc_names("hyundai_2015_mcan.dbc"))

  def test_good_wiring(self):
    lines, checks = summarize(frames(GOOD), 10, {}, {})
    self.assertTrue(all(checks.values()), [k for k, v in checks.items() if not v])
    self.assertIn("bus 2: 3 addresses, 200 msgs/s", lines)  # tx echoes (src 128) are not counted

  def test_radar_on_bus0_and_no_mcan(self):
    spec = [s for s in GOOD if s[0] != 1 and s[1] not in (0x420, 0x421)] + [(0, 0x421, 50)]
    lines, checks = summarize(frames(spec), 10, {}, {})
    self.assertFalse(checks["radar SCC12 (0x421) on bus 2 only"])
    self.assertFalse(checks["M-CAN messages on bus 1"])
    self.assertTrue(any("SCC12 is on bus 0" in l for l in lines))
    self.assertTrue(any("nothing on bus 1" in l for l in lines))


if __name__ == "__main__":
  unittest.main()
