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


def ws_send_bin(s, data):
  mask = os.urandom(4)
  masked = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
  n = len(data)
  hdr = struct.pack("!BB", 0x82, 0x80 | n) if n < 126 else struct.pack("!BBH", 0x82, 0x80 | 126, n)
  s.sendall(hdr + mask + masked)


def cnv2(mtype, fmt, body, w=760, h=720):
  return navid.BINARY_HEADER.pack(b"CNV2", navid.PROTOCOL_VERSION, mtype, fmt, 0, navid.BINARY_HEADER.size, 0, 1, 0,
                                  len(body), w, h) + body


def wait_file(path, cond=lambda d: True, timeout=3):
  end = time.monotonic() + timeout
  while time.monotonic() < end:
    try:
      d = open(path, "rb").read()
      if cond(d):
        return d
    except OSError:
      pass
    time.sleep(0.05)
  return None


class TestNavid(unittest.TestCase):
  def setUp(self):
    self.tmp = tempfile.TemporaryDirectory()
    params_extra._dir = self.tmp.name
    navid.STATE_FILE = os.path.join(self.tmp.name, "route.json")
    navid.GUIDE_FILE = os.path.join(self.tmp.name, "guide.json")
    navid.MAP_FILE = os.path.join(self.tmp.name, "map.jpg")
    navid.OVERLAY_FILES = {k: os.path.join(self.tmp.name, os.path.basename(v)) for k, v in navid.OVERLAY_FILES.items()}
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


  def test_manifest_pictures_only_with_hud(self):
    off = {x["name"] for x in navid.manifest("s", 1)["streams"] if x["enabled"] and x["kind"] != "json"}
    self.assertFalse(off & ({"map_main"} | set(navid.OVERLAY_FILES)))
    params_extra.put_int("S20Hud", 1)
    on = {x["name"]: x for x in navid.manifest("s", 1, navid.hud_pictures())["streams"] if x["enabled"]}
    self.assertIn("map_main", on)
    self.assertEqual(on["map_main"]["params"]["codec"], "jpeg")
    self.assertIn("tbt_current_full", on)

  def test_map_and_turn_pictures(self):
    jpeg = b"\xff\xd8" + b"map" * 10 + b"\xff\xd9"
    png = b"\x89PNG\r\n\x1a\n" + b"turn" * 10
    st = ws_connect(self.port, "/api/navi/ws/v2/render/naver/map_main")
    ws_send_bin(st, cnv2(1, 2, jpeg))
    time.sleep(0.3)
    self.assertFalse(os.path.exists(navid.MAP_FILE))  # S20Hud off: nothing written
    params_extra.put_int("S20Hud", 1)
    ws_send_bin(st, cnv2(1, 2, jpeg))
    self.assertEqual(wait_file(navid.MAP_FILE), jpeg)
    ov = ws_connect(self.port, "/api/navi/ws/v2/image/naver/tbt_current_full")
    ws_send(ov, {"type": "item_update", "name": "tbt_current_full", "value": {"data": base64.b64encode(png).decode()}})
    target = navid.OVERLAY_FILES["tbt_current_full"]
    self.assertEqual(wait_file(target), png)
    ws_send_bin(ov, cnv2(4, 0, b"", 0, 0))  # cleared by the app
    end = time.monotonic() + 3
    while os.path.exists(target) and time.monotonic() < end:
      time.sleep(0.05)
    self.assertFalse(os.path.exists(target))

  def test_discovery_wide_map_and_scales(self):
    navid.LAYOUT_FILE = os.path.join(self.tmp.name, "layout")
    m = navid.discovery_message("192.168.43.2", self.state)
    self.assertEqual((m["ip"], m["hud_wide_map"], m["hud_map_scale_tmap"]), ("192.168.43.2", 0, 70))
    params_extra.put_int("S20Hud", 1)
    params_extra.put_int("EonClusterHudNaviLayout", 2)
    params_extra.put_int("EonClusterHudMapScaleNaver", 50)
    self.assertEqual(navid.discovery_message("x", self.state)["hud_wide_map"], 0)  # not guiding
    with self.state.lock:
      self.state.values["route"] = {"remain_distance_m": 3000}
      self.state.updated_at["route"] = int(time.time() * 1000)
    m = navid.discovery_message("x", self.state)
    self.assertEqual((m["hud_wide_map"], m["hud_map_scale_naver"]), (1, 50))
    open(navid.LAYOUT_FILE, "w").write("0")  # the HUD sender's layout wins while fresh
    self.assertEqual(navid.discovery_message("x", self.state)["hud_wide_map"], 0)

  def test_bad_frames_ignored(self):
    self.assertIsNone(navid.binary_payload(cnv2(1, 2, b"abc")[:-1]))  # length mismatch
    self.assertIsNone(navid.binary_payload(cnv2(4, 0, b"x")))  # clear with a body
    self.assertEqual(navid.binary_payload(b"\xff\xd8raw")[3], b"\xff\xd8raw")


class TestDiscovery(unittest.TestCase):
  def test_targets(self):
    out = """1: lo    inet 127.0.0.1/8 scope host lo\\       valid_lft forever
33: wlan0    inet 192.168.1.7/24 brd 192.168.1.255 scope global wlan0\\       valid_lft forever
40: rmnet_data0    inet 10.1.2.3/30 scope global rmnet_data0
41: wlan1    inet 192.168.43.1/24 brd 192.168.43.255 scope global wlan1"""
    self.assertEqual(navid.broadcast_targets(out), [("192.168.1.7", "192.168.1.255"), ("192.168.43.1", "192.168.43.255")])


if __name__ == "__main__":
  unittest.main()
