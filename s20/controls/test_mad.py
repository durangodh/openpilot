import unittest

from opendbc.car.structs import car
from s20.controls.mad import MadLong, V_CRUISE_UNSET, LONG_PRESS

BT = car.CarState.ButtonEvent.Type


def cs(kph=60., main=True, buttons=(), brake=False, gas=False, angle=0., blinker=False):
  c = car.CarState.new_message()
  c.vEgo = kph / 3.6
  c.cruiseState.available = main
  c.buttonEvents = [car.CarState.ButtonEvent(type=t, pressed=p) for t, p in buttons]
  c.brakePressed, c.gasPressed, c.steeringAngleDeg, c.leftBlinker = brake, gas, angle, blinker
  return c


class TestMad(unittest.TestCase):
  def setUp(self):
    self.m = MadLong()

  def press(self, b, kph=60., lat=True, hold=1):
    self.m.update(cs(kph, buttons=[(b, True)]), lat)
    for _ in range(hold - 1):
      self.m.update(cs(kph), lat)
    self.m.update(cs(kph, buttons=[(b, False)]), lat)

  def test_main_alone_is_steering_only(self):
    self.m.update(cs(), True)
    self.assertFalse(self.m.long_engaged)
    self.assertEqual(self.m.v_cruise_out, V_CRUISE_UNSET)

  def test_set_starts_at_current_speed_min_30(self):
    self.press(BT.decelCruise, kph=72.4)
    self.assertTrue(self.m.long_engaged)
    self.assertEqual(self.m.v_cruise_kph, 72.4)
    m = MadLong()
    m.update(cs(10, buttons=[(BT.decelCruise, True)]), True)
    m.update(cs(10, buttons=[(BT.decelCruise, False)]), True)
    self.assertEqual(m.v_cruise_kph, 30)

  def test_short_and_long_press_steps(self):
    self.press(BT.decelCruise, kph=72)
    self.press(BT.accelCruise)
    self.assertEqual(self.m.v_cruise_kph, 73)
    self.press(BT.accelCruise, hold=LONG_PRESS + 5)  # one long step, no extra step on release
    self.assertEqual(self.m.v_cruise_kph, 80)
    self.press(BT.accelCruise, hold=2 * LONG_PRESS + 5)
    self.assertEqual(self.m.v_cruise_kph, 100)
    self.press(BT.decelCruise, hold=LONG_PRESS + 1)
    self.assertEqual(self.m.v_cruise_kph, 90)

  def test_cancel_keeps_steering_and_disarms(self):
    self.press(BT.decelCruise, kph=80)
    self.m.update(cs(80, buttons=[(BT.cancel, True)]), True)
    self.assertFalse(self.m.long_engaged)
    self.m.update(cs(80, gas=True), True)  # disarmed: gas does not resume
    self.assertFalse(self.m.long_engaged)
    self.m.update(cs(80), True)
    self.press(BT.accelCruise, kph=70)  # RES: the speed before the cancel
    self.assertEqual(self.m.v_cruise_kph, 80)

  def test_brake_pauses_gas_resumes(self):
    self.press(BT.decelCruise, kph=90)
    self.m.update(cs(85, brake=True), True)
    self.assertFalse(self.m.long_engaged)
    self.m.update(cs(70), True)
    self.m.update(cs(70, gas=True, angle=30), True)  # steering too far: no resume
    self.assertFalse(self.m.long_engaged)
    self.m.update(cs(70, gas=True, blinker=True), True)  # blinker: no resume
    self.assertFalse(self.m.long_engaged)
    self.m.update(cs(20, gas=True), True)  # too slow
    self.assertFalse(self.m.long_engaged)
    self.m.update(cs(70, gas=True), True)
    self.assertTrue(self.m.long_engaged)
    self.assertEqual(self.m.v_cruise_kph, 70)

  def test_gas_below_30_pauses_and_raises_above_set(self):
    self.press(BT.decelCruise, kph=50)
    for _ in range(100):
      self.m.update(cs(65, gas=True), True)
    self.assertEqual(self.m.v_cruise_kph, 65)  # faster than the set speed: it follows
    self.m.update(cs(65), True)
    self.m.update(cs(25, gas=True), True)
    self.assertFalse(self.m.long_engaged)

  def test_gas_tap_plus_5(self):
    self.press(BT.decelCruise, kph=60)
    for _ in range(20):
      self.m.update(cs(60, gas=True), True)
    self.m.update(cs(61), True)
    self.assertEqual(self.m.v_cruise_kph, 65)

  def test_main_off_resets_everything(self):
    self.press(BT.decelCruise, kph=60)
    self.m.update(cs(60, main=False), True)
    self.assertFalse(self.m.long_engaged)
    self.assertFalse(self.m.armed)

  def test_release_that_engages_steering_starts_long(self):
    self.m.update(cs(60, buttons=[(BT.decelCruise, True)]), False)
    self.m.update(cs(60, buttons=[(BT.decelCruise, False)]), False)
    self.assertFalse(self.m.long_engaged)
    self.m.update(cs(60), False)
    self.m.update(cs(60), True)  # selfdrived engaged on that release a few frames later
    self.assertTrue(self.m.long_engaged)

  def test_steering_off_stops_long(self):
    self.press(BT.decelCruise, kph=60)
    self.m.update(cs(60), False)
    self.assertFalse(self.m.long_engaged)


if __name__ == "__main__":
  unittest.main()


class TestMadEvents(unittest.TestCase):
  def setUp(self):
    from s20.controls.mad import MadEvents
    from openpilot.cereal import log
    self.E = log.OnroadEvent.EventName
    self.me = MadEvents()

  def ev(self, c, prev, enabled, op_long=True):
    return self.me.update(c, prev, enabled, op_long)

  def test_main_rising_edge_engages_steering(self):
    self.assertEqual(self.ev(cs(main=True), cs(main=False), False)[0], [self.E.buttonEnable])
    self.assertEqual(self.ev(cs(main=True), cs(main=True), False)[0], [])
    self.assertEqual(self.ev(cs(main=True), cs(main=False), True)[0], [])

  def test_cancel_and_scc_off_do_not_disengage(self):
    from openpilot.cereal import log
    evs = [log.OnroadEvent(name=n) for n in (self.E.buttonCancel, self.E.pcmDisable, self.E.wrongCarMode)]
    self.assertEqual([e.name.raw for e in self.me.filter_car_events(evs)], [self.E.wrongCarMode])  # MAIN off still does

  def test_gap_short_and_long(self):
    self.ev(cs(buttons=[(BT.gapAdjustCruise, True)]), cs(), True)
    self.assertEqual(self.ev(cs(buttons=[(BT.gapAdjustCruise, False)]), cs(), True)[1:], (1, False))
    self.ev(cs(buttons=[(BT.gapAdjustCruise, True)]), cs(), True)
    for _ in range(160):
      self.ev(cs(), cs(), True)
    self.assertEqual(self.ev(cs(buttons=[(BT.gapAdjustCruise, False)]), cs(), True)[1:], (0, True))
    # stock SCC: the button is the SCC's
    self.ev(cs(buttons=[(BT.gapAdjustCruise, True)]), cs(), True, op_long=False)
    self.assertEqual(self.ev(cs(buttons=[(BT.gapAdjustCruise, False)]), cs(), True, op_long=False)[1:], (0, False))

  def test_reverse_reengage(self):
    G = car.CarState.GearShifter
    def g(gear, kph=0.):
      c = cs(kph)
      c.gearShifter = gear
      return c
    self.ev(g(G.reverse), g(G.drive), True)
    self.assertEqual(self.ev(g(G.drive, 3), g(G.reverse), False)[0], [])  # too slow
    self.assertEqual(self.ev(g(G.drive, 6), g(G.drive), False)[0], [self.E.buttonEnable])
    self.assertEqual(self.ev(g(G.drive, 8), g(G.drive), False)[0], [])  # once
    self.ev(g(G.reverse), g(G.drive), True)
    self.ev(g(G.park), g(G.reverse), False)  # park cancels it
    self.assertEqual(self.ev(g(G.drive, 6), g(G.drive), False)[0], [])
