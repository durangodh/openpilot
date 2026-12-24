#!/usr/bin/env python3
"""nav_hud.h must send exactly what the EON's mcan_hud.py sends for the same phone messages.

  python3 tools/dh_mcan_nav/tests/test_nav_hud.py <folder with ArduinoJson.h>
"""
import json, os, random, subprocess, sys, tempfile, types

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "../../.."))

# selfdrive.car needs cereal; on a PC only its folder and make_can_msg are needed.
car = types.ModuleType("selfdrive.car")
car.__path__ = [os.path.join(HERE, "../../../selfdrive/car")]
car.make_can_msg = lambda addr, dat, bus: [addr, 0, dat, bus]
sys.modules["selfdrive.car"] = car

import selfdrive.controls.lib.navigation_route as nr
from selfdrive.car.hyundai.mcan_hud import McanHud

SRC = {"tmap": 1, "naver": 2, "kakao": 3}
WORDS = ["", "병점, 정남", "북오산IC", "서오산분기점", "북오산톨게이트", "정남요금소", "노작로 유턴", "이인휴게소",
         "수원 방면 왼쪽", "우회전", "Seoul left", "😀 테스트", "동탄기흥로277번길"]
TURNS = [-1, 0, 2, 6, 7, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 43, 44, 119, 123, 131, 134, 139, 142, 151, 185, 201]
DISTS = [-1, 0, 5, 14, 15, 16, 45, 150, 199, 290, 300, 301, 399, 400, 480, 500, 640, 999, 1000, 1001, 1250, 6200, 66700, 512.5]


def guidance(r):
  g = {"turn_type": r.choice(TURNS), "distance_m": r.choice(DISTS), "main_text": r.choice(WORDS)}
  if r.random() < .3: g.update(turn_type=r.choice([18, 12, 13]), main_text=r.choice(["북오산IC", "병점, 정남"]))
  if r.random() < .2: g["tollgate"] = r.random() < .8
  if r.random() < .3: g["toll_fee_won"] = r.choice([900, 5800, 0, 905, None, True, 655350])
  if r.random() < .15: g["underpass"] = r.choice(["side_right", "access_left", "access_straight", "x"])
  if r.random() < .1: g["distance_m"] = str(g["distance_m"])
  return g


def lane(r):
  n = r.randint(0, 4)
  return {"distance_m": r.choice([None, 0, 290, 300, 480, 500]),
          "lanes": [{"recommended": r.random() < .5} for _ in range(n)],
          "dirs": [r.choice([1, 2, 4, 8, 3, 5, 0]) for _ in range(n if r.random() < .9 else n + 1)]}


def sdi(r):
  return {"type": r.choice([-1, 0, 1, 7, 22, 2]), "distance_m": r.choice([-1, 40, 350, 999, 1230]),
          "speed_limit_kph": r.choice([0, 30, 50, 55, 100, 110]), "rear": r.random() < .3}


def speed(r):
  s = {"road_limit_kph": 50}
  if r.random() < .8: s["sdi"] = sdi(r)
  if r.random() < .3: s["sdi_secondary"] = sdi(r)
  if r.random() < .3: s["notice"] = {"kind": r.choice(["traffic_info", "bump"]), "distance_m": r.choice([0, 200])}
  if r.random() < .3:
    s["section"] = {"active": r.random() < .7, "speed_limit_kph": 100, "remaining_distance_m": r.choice([0, 3140, 800]),
                    "average_kph": r.choice([0, 89.4])}
  if r.random() < .1: s.setdefault("sdi", {}).update(block_type=2, block_distance_m=2100, block_speed_kph=80)
  return s


MAKE = {"guidance_current": guidance, "guidance_next": guidance, "lane_current": lane, "speed": speed,
        "navigation_status": lambda r: {"off_route": r.random() < .3},
        "vehicle": lambda r: {"speed_kph": r.choice([0, 0.5, 48.5, 52.5, 98.5, 111.5])}}


def scenario(seed):
  r = random.Random(seed)
  source = r.choice(list(SRC))
  events = []
  held = {}
  for f in range(2500):
    quiet = (f // 600) % 3 == 2                      # the phone goes silent for a while
    if not quiet and f % 20 == 0:
      for name, make in MAKE.items():
        if name not in held or r.random() < .06:
          held[name] = None if r.random() < .08 else make(r)
          if r.random() < .1:
            held.pop(name)
            continue
        if name == "guidance_current" and held[name] and r.random() < .5 and isinstance(held[name]["distance_m"], (int, float)):
          held[name] = dict(held[name], distance_m=max(0, held[name]["distance_m"] - 7))
        events.append((f, source, name, held[name]))
  return events


def expected(events, frames, path):
  """The EON's own code on a simulated clock."""
  clock = [0.0]
  nr.time = types.SimpleNamespace(time=lambda: clock[0], monotonic=lambda: clock[0])
  os.path.exists(path) and os.unlink(path)
  nav, hud = nr.NavigationRouteData(path), McanHud(options={})
  hud._read_options = lambda frame: None             # the built-in defaults
  values, times, out, i, n = {}, {}, [], 0, 0
  for f in range(frames):
    changed = False
    while i < len(events) and events[i][0] == f:
      _, source, name, value = events[i]
      i += 1
      # NaviState.update(): the next item's distance from the current one
      if name == "guidance_next" and source != "kakao" and isinstance(value, dict):
        try:
          d = max(0, round(float(value["distance_m"]) - float(values["guidance_current"]["distance_m"])))
          value = dict(value, **{"distance_m" if source == "naver" else "display_distance_m": d})
        except (TypeError, KeyError):
          pass
      values[name], times[name] = value, 1000000 + f * 10 - 5
      changed = True
    if changed:
      n += 1
      with open(path, "w") as fp:
        json.dump(dict(values, updated_at_ms=max(times.values()), stream_updated_at_ms=times, pad="x" * (n % 7)), fp)
      nav.file_signature = None
      nr._SHARED_ROOTS.clear()
    clock[0] = 1000.0 + f / 100.0
    nav.last_read = -1.0
    state = nav.update()
    kph = 0.0
    if "vehicle" in times and 1000000 + f * 10 - times["vehicle"] <= 3000:
      kph = (values["vehicle"] or {}).get("speed_kph", 0.0)
    out.append("".join("%x:%s " % (m[0], bytes(m[2]).hex()) for m in hud.update(f, state, kph / 3.6)))
  return out


def main():
  tmp = tempfile.mkdtemp()
  exe = os.path.join(tmp, "host")
  subprocess.check_call(["g++", "-std=c++17", "-Wall", "-fsanitize=address,undefined", "-I", sys.argv[1], "-o", exe,
                         os.path.join(HERE, "host.cpp")])
  frames, sent, kinds = 2500, 0, set()
  for seed in range(int(os.environ.get("SEEDS", "60"))):
    events = scenario(seed)
    lines, i = [], 0
    for f in range(frames):
      while i < len(events) and events[i][0] == f:
        _, source, name, value = events[i]
        lines.append("u %d %d %s %s" % (1000000 + f * 10 - 5, SRC[source], name, json.dumps(value, ensure_ascii=False)))
        i += 1
      lines.append("f %d" % (1000000 + f * 10))
    got = subprocess.run([exe], input="\n".join(lines) + "\n", stdout=subprocess.PIPE, check=True,
                         encoding="utf-8").stdout.split("\n")[:-1]
    want = expected(events, frames, os.path.join(tmp, "state.json"))
    assert len(got) == frames
    for f, (a, b) in enumerate(zip(got, want)):
      assert a == b, "seed %d frame %d\n  board %s\n  EON   %s" % (seed, f, a, b)
      sent += len(a.split())
      kinds.update(x[:6] for x in a.split() if x.startswith("115:"))
  print("OK: %d frames identical, pictures: %s" % (sent, " ".join(str(int(k[4:], 16)) for k in sorted(kinds))))


if __name__ == "__main__":
  main()
