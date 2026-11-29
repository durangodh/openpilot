import unittest

from s20.sensord.s20tpmsd import decode


class TestTpms(unittest.TestCase):
  def test_psi(self):
    self.assertEqual(decode(bytes([0, 0, 35, 36, 34, 33, 0, 0])), [35, 36, 34, 33])

  def test_unit_scaled(self):  # UNIT = 1 (bits 11-12): x 0.725, as g_blinker
    self.assertEqual(decode(bytes([0, 1 << 3, 240, 240, 200, 200])), [174.0, 174.0, 145.0, 145.0])

  def test_short(self):
    self.assertIsNone(decode(b"\x00\x00"))


if __name__ == "__main__":
  unittest.main()
