import base64, json, os, socket, struct, tempfile, threading, time, unittest

from s20.navi import params_extra, navid


def ws_connect(port, path):
  s = socket.create_connection(("127.0.0.1", port), timeout=5)
  key = base64.b64encode(os.urandom(16)).decode()
  s.sendall((f"GET {path} HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
             f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
  resp = b""
  while b"\r\n\r\n" not in resp:
    resp += s.recv(4096)
  assert b"101" in resp.split(b"\r\n")[0]
  return s


def ws_send(s, obj):
  data = json.dumps(obj).encode()
  mask = os.urandom(4)
  masked = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
  n = len(data)
  hdr = struct.pack("!BB", 0x81, 0x80 | n) if n < 126 else struct.pack("!BBH", 0x81, 0x80 | 126, n)
  s.sendall(hdr + mask + masked)


class TestNavid(unittest.TestCase):
  def setUp(self):
    self.tmp = tempfile.TemporaryDirectory()
    params_extra._dir = self.tmp.name
    navid.STATE_FILE = os.path.join(self.tmp.name, "route.json")
    navid.GUIDE_FILE = os.path.join(self.tmp.name, "guide.json")
    self.state = navid.NaviState()
    self.server = socket.socket(); self.server.bind(("127.0.0.1", 0)); self.server.listen(4)
    self.port = self.server.getsockname()[1]
    def accept():
      while True:
        try:
          c, _ = self.server.accept()
        except OSError:
          return
        threading.Thread(target=navid.handle_client, args=(c, self.state), daemon=True).start()
    threading.Thread(target=accept, daemon=True).start()

  def tearDown(self):
    self.server.close(); self.tmp.cleanup()

  def wait_guide(self, cond, timeout=3):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
      try:
        g = json.load(open(navid.GUIDE_FILE))
        if cond(g):
          return g
      except (OSError, ValueError):
        pass
      time.sleep(0.05)
    self.fail("guide file not written as expected")

  def test_manifest_and_speed(self):
    ctl = ws_connect(self.port, "/api/navi/ws/v2/control/naver")
    ws_send(ctl, {"type": "requirements_query"})
    ctl.settimeout(3)
    first, second = struct.unpack("!BB", ctl.recv(2))
    n = second & 0x7f
    if n == 126:
      n = struct.unpack("!H", ctl.recv(2))[0]
    data = b""
    while len(data) < n:
      data += ctl.recv(n - len(data))
    m = json.loads(data)
    self.assertEqual(m["type"], "subscription_manifest")
    enabled = {s["name"] for s in m["streams"] if s["enabled"]}
    self.assertIn("speed", enabled)
    self.assertNotIn("map_main", enabled)
    st = ws_connect(self.port, "/api/navi/ws/v2/json/naver/speed")
    ws_send(st, {"type": "item_update", "name": "speed", "present": True,
                 "value": {"source": "NAVER", "road_limit_kph": 60, "sdi": {"type": 1, "distance_m": 420, "speed_limit_kph": 60}}})
    g = self.wait_guide(lambda g: "speed" in g)
    self.assertEqual(g["speed"]["sdi"]["distance_m"], 420)
    self.assertEqual(g["source"], "naver")

  def test_selected_app_only(self):
    params_extra.put_int("S20NaviApp", 1)  # TMAP only
    st = ws_connect(self.port, "/api/navi/ws/v2/json/kakao/speed")
    ws_send(st, {"type": "item_update", "name": "speed", "value": {"road_limit_kph": 50}})
    time.sleep(0.5)
    self.assertNotIn("speed", self.state.snapshot())

  def test_route_polyline_not_in_guide(self):
    st = ws_connect(self.port, "/api/navi/ws/v2/json/tmap/route")
    ws_send(st, {"type": "item_update", "name": "route", "value": {"remain_distance_m": 5000, "polyline": [{"lat": 1, "lon": 2}] * 50}})
    g = self.wait_guide(lambda g: "route" in g)
    self.assertNotIn("polyline", g["route"])
    self.assertEqual(len(json.load(open(navid.STATE_FILE))["route"]["polyline"]), 50)


class TestDiscovery(unittest.TestCase):
  def test_targets(self):
    out = """1: lo    inet 127.0.0.1/8 scope host lo\\       valid_lft forever
33: wlan0    inet 192.168.1.7/24 brd 192.168.1.255 scope global wlan0\\       valid_lft forever
40: rmnet_data0    inet 10.1.2.3/30 scope global rmnet_data0
41: wlan1    inet 192.168.43.1/24 brd 192.168.43.255 scope global wlan1"""
    self.assertEqual(navid.broadcast_targets(out), [("192.168.1.7", "192.168.1.255"), ("192.168.43.1", "192.168.43.255")])


if __name__ == "__main__":
  unittest.main()
