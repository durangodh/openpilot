#!/usr/bin/env python3
"""
Navigation data from the phone nav apps (TMAP / NAVER / Kakao) for the S20 FE, ported from g_blinker's
carrot_navi_server.py so the same LSPosed modules on the main phone work unchanged:
  - UDP broadcast {"ip": <this phone>, ...} on every Wi-Fi / hotspot network, port 7705, every second; the nav
    modules (S20 HUD or main phone) find us with it
  - WebSocket server on TCP 7714: /api/navi/ws/v2/json/<tmap|naver|kakao>/<stream> state sockets and a /control/
    socket (requirements_query / catalog_query -> subscription manifest). Text frames
    {"type":"item_update","name":<stream>,"present":true,"value":{...}} update the state.
  - the merged state goes to /dev/shm/s20navi_route.json (full) and s20navi_guide.json (no route polyline), at most
    5 times a second, with per-stream receive times; the speed control (s20/navi/speed.py) reads the guide file.
Only the JSON streams are subscribed: the S20 draws no map, so the map / guidance pictures are not requested.
The accepted app is S20NaviApp (s20/navi/params_extra.py): 1 TMAP, 2 NAVER, 3 Kakao, 4 any (default), 0 none.
"""
import base64, hashlib, json, os, socket, struct, threading, time, uuid

try:
  from s20.navi import params_extra
except ImportError:  # run as a script
  import params_extra  # type: ignore

PORT, DISCOVERY_PORT = 7714, 7705
SHM = os.getenv("S20_NAVI_DIR", "/dev/shm")
STATE_FILE, GUIDE_FILE = os.path.join(SHM, "s20navi_route.json"), os.path.join(SHM, "s20navi_guide.json")
JSON_NAMES = ("vehicle", "guidance_current", "guidance_next", "lane_current", "lane_ahead", "speed", "traffic_signal",
              "crossroad", "route", "navigation_status", "app_status", "camera_state", "composition_state")
IMAGE_NAMES = ("tbt_current_compact", "tbt_current_full", "tbt_next", "traffic_signal", "lane_top", "lane_bottom",
               "safety_primary", "safety_secondary", "safety_section", "crossroad_minimized", "crossroad_expanded",
               "center_tbt_icon", "center_tbt_text", "center_tbt_fee")
RENDER_NAMES = ("map_main",)
ENABLED = {"vehicle", "guidance_current", "guidance_next", "lane_current", "lane_ahead", "route", "navigation_status",
           "speed", "traffic_signal"}
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
PROTOCOL_VERSION = 2
STATE_WRITE_INTERVAL_S = 0.20
SOURCES = {1: "tmap", 2: "naver", 3: "kakao"}
# pictures for the S20 HUD (s20/hud/remote_hud.py forwards these files unchanged), only subscribed with S20Hud on
MAP_FILE = os.path.join(SHM, "carrot_navi_map.jpg")
OVERLAY_FILES = {
  "tbt_current_compact": os.path.join(SHM, "carrot_navi_tbt_current_compact.png"),
  "tbt_current_full": os.path.join(SHM, "carrot_navi_tbt_current_full.png"),
  "crossroad_expanded": os.path.join(SHM, "carrot_navi_crossroad.png"),
  "tbt_next": os.path.join(SHM, "carrot_navi_tbt_next.png"),
  "lane_bottom": os.path.join(SHM, "carrot_navi_lane_bottom.png"),
  "traffic_signal": os.path.join(SHM, "carrot_navi_traffic_signal.png"),
}
BINARY_HEADER = struct.Struct(">4sBBBBIIQQIHH")
MAX_MAP_FRAME_BYTES, MAX_LANE_FRAME_BYTES = 2 * 1024 * 1024, 512 * 1024
MAP_RENDER_WIDTH, MAP_RENDER_HEIGHT, MAP_WRITE_GATE_RATIO = 760, 720, 0.7


def hud_pictures() -> bool:
  return params_extra.get_int("S20Hud") == 1


def map_fps() -> int:
  return params_extra.get_raw_int("EonClusterHudMapFps", 3, 2, 5)


def binary_payload(packet: bytes):
  """(message type, format, sequence, image) of a CNV2 frame (or a raw image), None when invalid"""
  if len(packet) >= BINARY_HEADER.size and packet[:4] == b"CNV2":
    try:
      (_m, ver, mtype, fmt, _fl, _h, _r, seq, _ts, plen, w, h) = BINARY_HEADER.unpack_from(packet)
    except struct.error:
      return None
    body = packet[BINARY_HEADER.size:]
    if ver != PROTOCOL_VERSION or plen != len(body):
      return None
    if mtype == 4:
      return (mtype, fmt, seq, b"") if not body and w == 0 and h == 0 else None
    return (mtype, fmt, seq, body) if mtype == 1 else None
  return 1, 0, -1, packet


def write_atomic(path, data):
  try:
    with open(path + ".tmp", "wb") as f:
      f.write(data)
    os.replace(path + ".tmp", path)
  except OSError:
    pass


def remove(path):
  try:
    os.unlink(path)
  except OSError:
    pass


def accept_json_envelope(message, name, session_id, revision, sequences, legacy_sequences):
  """v2 ordering check (as in g_blinker); bridges that send no metadata are accepted."""
  if not isinstance(message, dict) or name not in JSON_NAMES:
    return False
  if message.get("kind", "json") != "json":
    return False
  strict = any(key in message for key in ("session_id", "manifest_revision", "stream_handle"))
  if strict:
    handle = JSON_NAMES.index(name) + 1
    if (not session_id or message.get("session_id") != session_id or
        type(message.get("manifest_revision")) is not int or message["manifest_revision"] != revision or
        type(message.get("stream_handle")) is not int or message["stream_handle"] != handle or
        message.get("protocol_version", PROTOCOL_VERSION) != PROTOCOL_VERSION or
        message.get("schema_version", 1) != 1):
      return False
    target = sequences
  else:
    if legacy_sequences.get("_strict"):
      return False
    if "sequence" not in message:
      return True
    target = legacy_sequences
  sequence = message.get("sequence")
  if type(sequence) is not int or sequence < 0 or sequence <= target.get(name, -1):
    return False
  target[name] = sequence
  if strict:
    legacy_sequences["_strict"] = True
  return True


def manifest(session_id, revision, pictures=False):
  streams, handle = [], 1
  for kind, names in (("json", JSON_NAMES), ("image", IMAGE_NAMES), ("render", RENDER_NAMES)):
    for name in names:
      if kind == "json":
        enabled, params = name in ENABLED, {"delivery_mode": "on_change_with_heartbeat", "interval_ms": 500, "stale_timeout_ms": 30000}
      elif kind == "image":
        enabled, params = pictures and name in OVERLAY_FILES, {"format": "png", "max_fps": 2}
      else:  # the map for the S20 HUD, as g_blinker asked for it
        enabled, params = pictures and name == "map_main", {
          "composition": "map_route_vehicle", "width": MAP_RENDER_WIDTH, "height": MAP_RENDER_HEIGHT, "dpi": 160,
          "fps": map_fps(), "codec": "jpeg", "jpeg_quality": 65, "camera_mode": "app_sync", "map_theme": "auto",
          "stale_timeout_ms": 3000}
      streams.append({"kind": kind, "name": name, "schema_version": 1, "stream_handle": handle,
                      "enabled": enabled, "params": params})
      handle += 1
  return {"type": "subscription_manifest", "protocol_version": PROTOCOL_VERSION, "session_id": session_id,
          "revision": revision, "metrics_enabled": False, "streams": streams}


class NaviState:
  def __init__(self, write=True):
    self.lock = threading.Lock()
    self.cond = threading.Condition(self.lock)
    self.values, self.updated_at = {}, {}
    self.dirty, self.last_write = False, 0.0
    self.control_conn, self.control_send_lock = None, threading.Lock()
    self.session_id, self.manifest_revision, self.json_sequences = uuid.uuid4().hex, 1, {}
    self.active_source = None
    self.last_map_write, self.map_digest, self.overlay_digests = 0.0, None, {}
    if write:
      threading.Thread(target=self._writer_loop, daemon=True).start()

  def selected(self):
    return params_extra.get_int("S20NaviApp")

  def accepts(self, source: str) -> bool:
    sel = self.selected()
    if sel == 0:
      return False
    if sel in SOURCES:
      want = SOURCES[sel]
    else:  # any: the app that sent last; a different app clears the old one's state
      want = source
    with self.lock:
      if want != self.active_source:
        self.active_source = want
        self.values.clear(); self.updated_at.clear()
        self.dirty = True; self.cond.notify()
        for p in [MAP_FILE, *OVERLAY_FILES.values()]:
          remove(p)
    return source == want

  def update(self, source, name, value, envelope=None, legacy_sequences=None):
    if name not in JSON_NAMES or not self.accepts(source):
      return
    with self.lock:
      if envelope is not None and not accept_json_envelope(
          envelope, name, self.session_id if self.control_conn is not None else None, self.manifest_revision,
          self.json_sequences, legacy_sequences if legacy_sequences is not None else {}):
        return
      if name == "guidance_next" and isinstance(value, dict) and source in ("naver", "tmap"):
        # NAVER / TMAP give the next turn's distance from the vehicle; keep it and add the turn-to-turn distance
        cur = self.values.get("guidance_current")
        try:
          seg = float(value.get("distance_m")) - float(cur.get("distance_m"))
          value = dict(value, display_distance_m=max(0, round(seg)))
        except (TypeError, ValueError, AttributeError):
          pass
      self.values[name] = value
      self.updated_at[name] = int(time.time() * 1000)
      self.dirty = True
      self.cond.notify()

  def snapshot(self) -> dict:
    with self.lock:
      out = dict(self.values)
      out["source"] = self.active_source
      out["updated_at_ms"] = max(self.updated_at.values()) if self.updated_at else 0
      out["stream_updated_at_ms"] = dict(self.updated_at)
      out["received_mono"] = time.monotonic()
    return out

  @staticmethod
  def _write_json(path, payload):
    try:
      with open(path + ".tmp", "w") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
      os.replace(path + ".tmp", path)
    except OSError:
      pass

  def _writer_loop(self):
    while True:
      with self.cond:
        while not self.dirty:
          self.cond.wait()
        delay = self.last_write + STATE_WRITE_INTERVAL_S - time.monotonic()
        if delay > 0:
          self.cond.wait(delay)
          continue
        self.dirty, self.last_write = False, time.monotonic()
      out = self.snapshot()
      self._write_json(STATE_FILE, out)
      route = out.get("route")
      if isinstance(route, dict) and ("polyline" in route or "polyline_near" in route):
        out = dict(out, route={k: v for k, v in route.items() if k not in ("polyline", "polyline_near")})
      self._write_json(GUIDE_FILE, out)

  def update_map(self, source, payload):
    if not hud_pictures() or not self.accepts(source) or not payload or len(payload) > MAX_MAP_FRAME_BYTES:
      return
    parsed = binary_payload(payload)
    if parsed is None:
      return
    mtype, fmt, _seq, body = parsed
    if mtype == 4:  # the app cleared its map (route ended)
      remove(MAP_FILE)
      return
    if fmt not in (0, 2):
      return
    a, b = body.find(b"\xff\xd8"), body.rfind(b"\xff\xd9")
    if a < 0 or b < a:
      return
    image, now = body[a:b + 2], time.monotonic()
    if now < self.last_map_write + MAP_WRITE_GATE_RATIO / map_fps():
      return
    digest = hashlib.sha1(image).digest()
    if digest == self.map_digest and os.path.exists(MAP_FILE):
      return  # the app re-sends a still map; remote_hud has its own keepalive
    with self.lock:
      if source != self.active_source:
        return
    write_atomic(MAP_FILE, image)
    self.last_map_write, self.map_digest = now, digest

  def update_overlay(self, source, name, payload):
    target = OVERLAY_FILES.get(name)
    if not hud_pictures() or target is None or not self.accepts(source) or not payload or len(payload) > MAX_LANE_FRAME_BYTES:
      return
    parsed = binary_payload(payload)
    if parsed is None:
      return
    mtype, _fmt, _seq, body = parsed
    if mtype == 4:
      remove(target)
      return
    p, j = body.find(b"\x89PNG\r\n\x1a\n"), body.find(b"\xff\xd8")
    if p >= 0:
      image = body[p:]
    elif j >= 0 and body.rfind(b"\xff\xd9") >= j:
      image = body[j:body.rfind(b"\xff\xd9") + 2]
    else:
      return
    digest = hashlib.sha1(image).digest()
    if self.overlay_digests.get(name) == digest and os.path.exists(target):
      return
    write_atomic(target, image)
    self.overlay_digests[name] = digest

  def control_connected(self, conn):
    with self.lock:
      self.control_conn = conn
      self.session_id, self.manifest_revision = uuid.uuid4().hex, 1
      self.json_sequences.clear()

  def control_disconnected(self, conn):
    with self.lock:
      if self.control_conn is conn:
        self.control_conn = None

  def send_control(self, message):
    with self.lock:
      conn = self.control_conn
    if conn is None:
      return
    try:
      with self.control_send_lock:
        send_frame(conn, json.dumps(message, separators=(",", ":")))
    except OSError:
      pass


def recv_exact(sock, n):
  data = b""
  while len(data) < n:
    part = sock.recv(n - len(data))
    if not part:
      raise EOFError()
    data += part
  return data


def recv_frame(sock):
  first, second = struct.unpack("!BB", recv_exact(sock, 2))
  length = second & 0x7f
  if length == 126:
    length = struct.unpack("!H", recv_exact(sock, 2))[0]
  elif length == 127:
    length = struct.unpack("!Q", recv_exact(sock, 8))[0]
  mask = recv_exact(sock, 4) if second & 0x80 else None
  payload = recv_exact(sock, length)
  if mask:
    n = len(payload)
    payload = (int.from_bytes(payload, "little") ^ int.from_bytes((mask * (n // 4 + 1))[:n], "little")).to_bytes(n, "little")
  return first & 0x0f, payload


def send_frame(sock, payload, opcode=1):
  if isinstance(payload, str):
    payload = payload.encode("utf-8")
  n = len(payload)
  header = struct.pack("!B", 0x80 | opcode)
  header += struct.pack("!B", n) if n < 126 else struct.pack("!BH", 126, n) if n < 65536 else struct.pack("!BQ", 127, n)
  sock.sendall(header + payload)


def websocket_handshake(conn):
  request = b""
  while b"\r\n\r\n" not in request and len(request) < 16384:
    part = conn.recv(4096)
    if not part:
      raise EOFError()
    request += part
  lines = request.decode("iso-8859-1").split("\r\n")
  path = lines[0].split(" ")[1]
  headers = {k.strip().lower(): v.strip() for k, v in (l.split(":", 1) for l in lines[1:] if ":" in l)}
  key = headers.get("sec-websocket-key", "")
  if not key:
    raise ValueError("not a websocket request")
  accept = base64.b64encode(hashlib.sha1((key + WS_GUID).encode("ascii")).digest()).decode("ascii")
  conn.sendall(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept}\r\n\r\n").encode("ascii"))
  return path


def source_of(path: str) -> str:
  p = path.lower()
  return "kakao" if "/kakao/" in p else "naver" if "/naver/" in p else "tmap"


def client_loop(conn, state: NaviState):
  path = websocket_handshake(conn)
  source, is_control = source_of(path), "/control/" in path
  stream_name = None if is_control else path.rstrip("/").split("/")[-1]
  picture_socket = not is_control and ("/image/" in path or "/render/" in path)
  if is_control:
    state.control_connected(conn)
  legacy = {}
  try:
    while True:
      opcode, payload = recv_frame(conn)
      if opcode == 8:  # close
        with state.control_send_lock:
          send_frame(conn, b"", 8)
        return
      if opcode == 9:  # ping
        with state.control_send_lock:
          send_frame(conn, payload, 10)
        continue
      if opcode == 2:  # pictures (S20 HUD only): named overlay sockets first, other NAVER / Kakao binaries are maps
        if not is_control and stream_name in OVERLAY_FILES:
          state.update_overlay(source, stream_name, payload)
        elif not is_control and (stream_name == "map_main" or source in ("naver", "kakao")):
          state.update_map(source, payload)
        continue
      if opcode != 1:
        continue
      try:
        message = json.loads(payload.decode("utf-8"))
      except (ValueError, UnicodeDecodeError):
        continue
      if not isinstance(message, dict):
        continue
      kind = message.get("type")
      if is_control and kind in ("requirements_query", "catalog_query"):
        with state.lock:
          sid, rev = state.session_id, state.manifest_revision
        state.send_control(manifest(sid, rev, hud_pictures()))
      elif not is_control and kind == "item_update":
        name = message.get("name", stream_name)
        value = message.get("value") if message.get("present", True) else None
        if picture_socket and (name == "map_main" or name in OVERLAY_FILES):
          if name == "map_main" and value is None:
            remove(MAP_FILE)
          elif value is None:
            remove(OVERLAY_FILES[name])
          else:
            enc = value.get("data") if isinstance(value, dict) else value
            if isinstance(enc, str):
              if enc.startswith("data:") and "," in enc:
                enc = enc.split(",", 1)[1]
              try:
                img = base64.b64decode(enc)
              except ValueError:
                continue
              state.update_map(source, img) if name == "map_main" else state.update_overlay(source, name, img)
          continue
        if name in JSON_NAMES:
          state.update(source, name, message.get("value") if message.get("present", True) else None, message, legacy)
  finally:
    if is_control:
      state.control_disconnected(conn)


def handle_client(conn, state):
  try:
    conn.settimeout(45)
    client_loop(conn, state)
  except (EOFError, OSError, ValueError):
    pass
  finally:
    state.control_disconnected(conn)
    try:
      conn.close()
    except OSError:
      pass


def broadcast_targets(ip_addr_output: str):
  """(own ip, broadcast address) per IPv4 network from `ip -o -4 addr show`: Wi-Fi client and this phone's own
  hotspot alike, so the nav module on the S20 HUD (or the main phone) finds us whichever phone hosts the network.
  Loopback and mobile data (rmnet / ccmni) are skipped."""
  out = []
  for line in ip_addr_output.splitlines():
    f = line.split()
    if "inet" not in f:
      continue
    ifname = f[1]
    if ifname == "lo" or ifname.startswith(("rmnet", "ccmni", "dummy", "tun")):
      continue
    ip = f[f.index("inet") + 1].split("/")[0]
    brd = f[f.index("brd") + 1] if "brd" in f else "255.255.255.255"
    out.append((ip, brd))
  return out


LAYOUT_FILE = os.path.join(SHM, "hud_navi_layout")  # written by s20/hud/remote_hud.py (the layout in effect)
LAYOUT_MAX_AGE_S = 5.0
MAP_SCALES = (("EonClusterHudMapScaleTmap", "hud_map_scale_tmap"), ("EonClusterHudMapScaleKakao", "hud_map_scale_kakao"),
              ("EonClusterHudMapScaleNaver", "hud_map_scale_naver"))


def route_guiding(state, max_age_ms=5000) -> bool:
  if state is None:
    return False
  with state.lock:
    route, updated = state.values.get("route"), state.updated_at.get("route", 0)
  try:
    remain = float(route.get("remain_distance_m", 0) or 0) if isinstance(route, dict) else 0.0
  except (TypeError, ValueError):
    remain = 0.0
  return remain > 0 and 0 <= int(time.time() * 1000) - updated <= max_age_ms


def read_wide_map(guiding: bool) -> int:
  """g_blinker navi_layout.read_wide_map: 1 = the HUD is in navi mode, the nav module captures a wide map. 0 with the
  HUD link off."""
  if not hud_pictures():
    return 0
  setting = params_extra.get_int("EonClusterHudNaviLayout")
  if setting == 1:
    return 1
  try:
    if time.time() - os.path.getmtime(LAYOUT_FILE) > LAYOUT_MAX_AGE_S:
      raise OSError("stale")
    with open(LAYOUT_FILE) as f:
      return 1 if f.read().strip() == "1" else 0
  except (OSError, ValueError):
    return 1 if setting == 2 and guiding else 0  # before the HUD connects: from the guidance navid has


def discovery_message(ip: str, state=None) -> dict:
  msg = {"ip": ip, "navi_debug": 0, "hud_wide_map": read_wide_map(route_guiding(state))}
  for key, field in MAP_SCALES:  # navi-mode map size per app, % of the app's own scale
    msg[field] = params_extra.get_int(key)
  return msg


def discovery_loop(state=None):
  import subprocess
  sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
  sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
  while True:
    try:
      targets = broadcast_targets(subprocess.run(["ip", "-o", "-4", "addr", "show"], capture_output=True, text=True,
                                                 timeout=2).stdout)
    except (OSError, subprocess.SubprocessError):
      targets = []
    if not targets:  # no iproute2 in the chroot: the interface of the default route
      t = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
      try:
        t.connect(("10.255.255.255", 1))
        targets = [(t.getsockname()[0], "255.255.255.255")]
      except OSError:
        pass
      finally:
        t.close()
    for ip, brd in targets:
      for dst in {brd, "255.255.255.255"}:
        try:
          sock.sendto(json.dumps(discovery_message(ip, state), separators=(",", ":")).encode(), (dst, DISCOVERY_PORT))
        except OSError:
          pass
    time.sleep(1)


def main():
  state = NaviState()
  threading.Thread(target=discovery_loop, args=(state,), daemon=True).start()
  server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
  server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
  server.bind(("0.0.0.0", PORT))
  server.listen(16)
  print(f"s20navid: websocket {PORT}, discovery broadcast {DISCOVERY_PORT}, state {GUIDE_FILE}")
  while True:
    conn, _ = server.accept()
    threading.Thread(target=handle_client, args=(conn, state), daemon=True).start()


if __name__ == "__main__":
  main()
