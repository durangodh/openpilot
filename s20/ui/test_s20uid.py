"""
Smoke test of s20uid against master's message schema (no msgq needed): a fake SubMaster hands out real cereal
messages (empty, then with a path, leads, calibration, plan), Params is stubbed, and the main loop runs ~200
iterations writing ui.json. Catches renamed services / fields (liveTorqueParameters -> lateralTorqueParameters,
LeadData.status -> present), which otherwise kill s20uid on the phone and leave the app on its spinner.
"""
import json, os, sys, tempfile, time, types, unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


class FakeParams:
  def __init__(self, d=""): pass
  def get(self, k, **kw): return None
  def get_bool(self, k): return False
  def put(self, *a, **k): pass
  def put_bool(self, *a, **k): pass
  def remove(self, k): pass
  def get_param_path(self, k=""): return PARAMS_DIR
  def all_keys(self): return []


class SM:
  def __init__(self, services, **kw):
    from openpilot.cereal import log
    self.data = {s: [] if s == "pandaStates" else getattr(log.Event.new_message(**{s: {}}), s) for s in services}
    self.seen = {s: True for s in services}; self.alive = dict(self.seen); self.updated = dict(self.seen)
    import time
    self.recv_time = {s: time.monotonic() for s in services}

  def update(self, t=0):
    import numpy as np
    m = self.data["modelV2"]
    xs = np.linspace(0, 100, 33).tolist()
    m.position.x, m.position.y, m.position.z = xs, [0.0] * 33, [0.0] * 33
    m.laneLineProbs = [0.5] * 4
    m.roadEdgeStds = [0.3] * 2
    for lines, y in ((m.init("laneLines", 4), 1.8), (m.init("roadEdges", 2), 3.0)):
      for l in lines:
        l.x, l.y, l.z = xs, [y] * 33, [0.0] * 33
    lv = m.init("leadsV3", 1); lv[0].prob = 0.9; lv[0].x = [30.0]
    r = self.data["radarState"]
    r.leadOne.present, r.leadOne.dRel, r.leadOne.radar = True, 30, True
    r.leadTwo.present, r.leadTwo.dRel = True, 50
    c = self.data["extrinsicsCalibration"]; c.rpyCalib = [0.0, 0.0, 0.0]; c.height = [1.22]
    self.data["longitudinalPlan"].accels = [0.3]
    ss = self.data["selfdriveState"]  # master's alert -> g_blinker's words on the screen
    ss.alertType, ss.alertText1, ss.alertSize = "laneChange/warning", "Changing Lanes", "small"

  def __getitem__(self, k):
    return self.data[k]


class TestS20uid(unittest.TestCase):
  def test_loop_writes_hud(self):
    global PARAMS_DIR
    tmp = tempfile.TemporaryDirectory()
    PARAMS_DIR = os.path.join(tmp.name, "params"); os.makedirs(PARAMS_DIR)
    share, shm = os.path.join(tmp.name, "share"), os.path.join(tmp.name, "shm")
    os.makedirs(share); os.makedirs(shm)
    saved_env = {k: os.environ.get(k) for k in ("S20_SHARE", "S20_NAVI_DIR")}
    os.environ["S20_SHARE"], os.environ["S20_NAVI_DIR"] = share, shm
    fake = types.ModuleType("openpilot.cereal.messaging"); fake.SubMaster = SM
    P = types.ModuleType("openpilot.common.params"); P.Params = FakeParams
    saved = {k: sys.modules.get(k) for k in ("openpilot.cereal.messaging", "openpilot.common.params", "s20.ui.s20uid")}
    sys.modules["openpilot.cereal.messaging"], sys.modules["openpilot.common.params"] = fake, P
    sys.modules.pop("s20.ui.s20uid", None)
    import openpilot.cereal as oc
    saved_attr = oc.__dict__.get("messaging")
    try:
      oc.messaging = fake
      import s20.ui.s20uid as u
      t0 = time.time()
      json.dump({"t": t0, "psi": [35, 36, 30, 34]}, open(os.path.join(shm, "s20_tpms.json"), "w"))
      n, mono = {"i": 0}, u.time.monotonic
      def tick():
        n["i"] += 1
        if n["i"] > 200:
          raise StopIteration
        return mono() + n["i"]
      u.time.monotonic = tick
      with self.assertRaises(StopIteration):
        u.main()
      u.time.monotonic = mono
      d = json.load(open(os.path.join(share, "ui.json")))
      h = d["hud"]
      self.assertTrue(h["lead1"]["radar"])
      self.assertIsNotNone(h["lead2"])
      self.assertTrue(h["path_l"] and h["path_r"])
      self.assertEqual(h["vision_d"], 30.0)
      self.assertEqual(h["tpms"], [35, 36, 30, 34])
      self.assertEqual(d["alert"], ["차선변경중", ""])
      self.assertEqual(h["alert_size"], "small")
    finally:
      # put the real modules back: later tests in the same session (openpilot processes) use them
      for k, v in saved.items():
        if v is None:
          sys.modules.pop(k, None)
        else:
          sys.modules[k] = v
      if saved_attr is None:
        oc.__dict__.pop("messaging", None)
      else:
        oc.messaging = saved_attr
      for k, v in saved_env.items():
        if v is None:
          os.environ.pop(k, None)
        else:
          os.environ[k] = v
      tmp.cleanup()


PARAMS_DIR = ""

if __name__ == "__main__":
  unittest.main()


class TestCalibInfo(unittest.TestCase):
  def test_stored_and_live_calibration(self):
    try:
      import openpilot.cereal.messaging  # noqa: F401  (s20uid needs msgq built)
    except ImportError:
      raise unittest.SkipTest("needs msgq built") from None
    import math
    from openpilot.cereal import log
    import s20.ui.s20uid as u

    def msg(which, fill):
      e = log.Event.new_message()
      fill(e.init(which))
      return e.to_bytes()

    def calib(c):
      c.calStatus = log.ExtrinsicsCalibration.Status.calibrated
      c.calPerc = 100
      c.rpyCalib = [0.0, math.radians(2.5), math.radians(-1.2)]  # 2.5 deg down, 1.2 deg right

    def lag(d):
      d.calPerc = 40

    def torque(t):
      t.useParams = True
      t.calPerc = 100

    stored = {"CalibrationParams": msg("extrinsicsCalibration", calib), "LiveDelay": msg("lateralDelay", lag),
              "LiveTorqueParameters": msg("lateralTorqueParameters", torque)}

    class P:
      def get(self, k):
        return stored.get(k)

    u._calib_cache.update(t=0.0, v={})
    info = u.calib_info(P())
    self.assertEqual(info["calib_status"], "calibrated")
    self.assertEqual(info["calib_rpy"], [0.0, 2.5, -1.2])
    self.assertEqual((info["lag_perc"], info["torque_perc"]), (40, 100))
    live = log.Event.new_message().init("extrinsicsCalibration")
    live.calStatus = log.ExtrinsicsCalibration.Status.uncalibrated
    live.calPerc = 30
    info = u.calib_info(P(), live)  # openpilot running: the live values
    self.assertEqual((info["calib_status"], info["calib_perc"]), ("uncalibrated", 30))


class TestLastCar(unittest.TestCase):
  def test_last_recognised_car(self):
    try:
      import openpilot.cereal.messaging  # noqa: F401  (s20uid needs msgq built)
    except ImportError:
      raise unittest.SkipTest("needs msgq built") from None
    import s20.ui.s20uid as u
    from opendbc.car.structs import car
    cp = car.CarParams.new_message()
    cp.carFingerprint = "HYUNDAI_GENESIS"
    stored = {"CarParamsPersistent": cp.to_bytes()}

    class P:
      def get(self, k):
        return stored.get(k)
    u._car_cache.update(t=0.0, v="")
    self.assertEqual(u.last_car(P()), "HYUNDAI_GENESIS")
    u._car_cache.update(t=0.0, v="")
    stored.clear()
    self.assertEqual(u.last_car(P()), "")
