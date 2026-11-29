"""
End to end with a fake Remote HUD app: it listens on UDP 7210 like the app, answers "HUD1" and connects to the
picture port. The sender runs on real master cereal messages (fake SubMaster) so renamed fields show up here.
"""
import json, os, socket, struct, tempfile, threading, time, unittest

from s20.navi import params_extra
from s20.hud import remote_hud as rh


class SM:
  def __init__(self, services):
    from openpilot.cereal import log
    self.data = {s: getattr(log.Event.new_message(**{s: {}}), s) for s in services}
    self.seen = {s: True for s in services}; self.alive = dict(self.seen)
    m = self.data["modelV2"]
    xs = [i * 3.0 for i in range(33)]
    m.position.x, m.position.y, m.position.z = xs, [0.5] * 33, [0.0] * 33
    m.laneLineProbs = [0.4, 0.9, 0.9, 0.4]
    for i, l in enumerate(m.init("laneLines", 4)):
      l.x, l.y, l.z = xs, [(-5.4, -1.8, 1.8, 5.4)[i]] * 33, [0.0] * 33
    r = self.data["radarState"]
    r.leadOne.present, r.leadOne.dRel, r.leadOne.radar, r.leadOne.vRel = True, 25.0, True, -2.0
    self.data["carState"].vEgoCluster = 20.0
    self.data["carState"].vCruiseCluster = 90.0
    self.data["selfdriveState"].enabled = True

  def update(self, t=0):
    pass

  def __getitem__(self, k):
    return self.data[k]


SERVICES = ["carState", "carControl", "controlsState", "selfdriveState", "deviceState", "modelV2", "radarState",
            "longitudinalPlan", "extrinsicsCalibration", "lateralTorqueParameters", "vehicleParameters"]


class TestRemoteHud(unittest.TestCase):
  def setUp(self):
    self.tmp = tempfile.TemporaryDirectory()
    params_extra._dir = self.tmp.name
    rh._raw_cache.clear()
    for k in ("GUIDE_FILE", "CTRL_FILE", "TPMS_FILE", "STATUS_FILE"):
      setattr(rh, k, os.path.join(self.tmp.name, k.lower()))
    rh.ASSET_DIR = self.tmp.name
    rh.LAYOUT_FILE = os.path.join(self.tmp.name, "layout")
    rh._navi_layout = rh.NaviLayout()

  def tearDown(self):
    self.tmp.cleanup()

  def test_packet_has_what_the_app_needs(self):
    pkt = rh.build_packet(SM(SERVICES), None, None, [35, 36, 30, 34], rh.TripReport(), 1)
    self.assertGreaterEqual(len(pkt["path"]), 2)
    self.assertEqual(pkt["path"][0][1], -0.5)  # model y right-positive -> wire left-positive
    self.assertEqual(len(pkt["lanes"]), 4)
    self.assertEqual(pkt["speed"], 72)
    self.assertEqual(pkt["set"], 90)
    self.assertEqual(pkt["lead"]["src"], "R")
    self.assertEqual(pkt["tpms"]["rl"], 30)
    self.assertTrue(pkt["enabled"])
    self.assertEqual(pkt["hudFps"], 10)
    json.dumps(pkt)

  def test_steering_wheel_as_g_blinker(self):
    sm = SM(SERVICES)
    sm.data["carState"].steeringAngleDeg = -12.34
    pkt = rh.build_packet(sm, None, None, None, rh.TripReport(), 1)
    self.assertEqual(pkt["steer"], -12.3)  # the wheel turns with the steering
    self.assertTrue(pkt["enabled"])        # blue while engaged
    self.assertFalse(pkt["steerFaultPermanent"] or pkt["steerFaultTemporary"])
    sm.data["carState"].steerFaultTemporary = True  # MDPS12 ToiUnavail / ToiFlt on master
    pkt = rh.build_packet(sm, None, None, None, rh.TripReport(), 1)
    self.assertTrue(pkt["steerFaultPermanent"])  # red, as g_blinker's MDPS fault
    self.assertFalse(pkt["steerFaultTemporary"])
    sm.data["carState"].steerFaultTemporary = False
    sm.data["carState"].s20MdpsNotSteering = True  # the MDPS did not take the request for 0.5 s (g_blinker's fault)
    self.assertTrue(rh.build_packet(sm, None, None, None, rh.TripReport(), 1)["steerFaultPermanent"])

  def test_hud_settings_in_packet(self):
    for k, v in (("EonClusterHudMirror", "1"), ("EonClusterHudRoadZ", "-100"), ("EonClusterHudViewPitch", "20"),
                 ("EonClusterHudPathFlip", "1"), ("EonClusterHudJpegQuality", "500")):
      open(os.path.join(self.tmp.name, k), "w").write(v)
    pkt = rh.build_packet(SM(SERVICES), None, None, None, rh.TripReport(), 1)
    self.assertEqual((pkt["hudMirror"], pkt["hudRoadZ"], pkt["hudPathFlip"]), (1, -100, 1))
    self.assertEqual(pkt["hudJpegQuality"], 95)  # clamped
    self.assertEqual(pkt["hudNaviLayout"], 0)
    self.assertEqual(open(rh.LAYOUT_FILE).read(), "0")

  def test_navi_layout_auto(self):
    nl = rh.NaviLayout()
    self.assertEqual(nl.update(0, True, 0.0), 0)
    self.assertEqual(nl.update(1, False, 0.0), 1)
    self.assertEqual(nl.update(2, True, 10.0), 1)
    self.assertEqual(nl.update(2, False, 13.0), 1)  # reroute gap: keep navi mode
    self.assertEqual(nl.update(2, False, 16.0), 0)  # 5 s after the guidance ended

  def test_link_with_fake_app(self):
    params_extra.put_int("S20Hud", 1)
    app = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    app.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    app.bind(("127.0.0.1", rh.PORT))
    app.settimeout(3)
    got = []

    def app_loop():
      end = time.monotonic() + 4
      while time.monotonic() < end:
        try:
          data, addr = app.recvfrom(65507)
        except socket.timeout:
          return
        got.append(json.loads(data))
        app.sendto(b"HUD1", addr)
    t = threading.Thread(target=app_loop, daemon=True); t.start()
    map_port = 17211

    def map_client():
      time.sleep(0.3)
      c = socket.create_connection(("127.0.0.1", map_port), timeout=3)
      hdr = c.recv(8)
      got.append(("tcp", hdr[:4], struct.unpack(">I", hdr[4:8])[0]))
      c.close()
    threading.Thread(target=map_client, daemon=True).start()
    rh.main(target="127.0.0.1", sm=SM(SERVICES), map_port=map_port, max_loops=20)
    t.join(5)
    app.close()
    packets = [g for g in got if isinstance(g, dict)]
    self.assertGreaterEqual(len(packets), 10)
    self.assertTrue(all(p["t"] for p in packets))
    tcp = [g for g in got if isinstance(g, tuple)]
    self.assertTrue(tcp and tcp[0][1] == b"MAP1" and tcp[0][2] == len(rh.MAP_IDLE_JPEG))
    st = json.load(open(rh.STATUS_FILE))
    self.assertTrue(st["connected"])
    self.assertEqual(st["ip"], "127.0.0.1")

  def test_off_by_default_sends_nothing(self):
    self.assertEqual(params_extra.get_int("S20Hud"), 0)


if __name__ == "__main__":
  unittest.main()
