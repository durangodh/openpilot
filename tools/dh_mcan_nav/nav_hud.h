// Phone navigation -> Genesis DH stock HUD frames, without the EON. Port of openpilot's
// selfdrive/car/hyundai/mcan_hud.py (McanHud) and of the parts it uses of carrot_navi_server.py and
// navigation_route.py; tests/test_nav_hud.py runs both on the same input and compares every frame.
// Not ported: the optional text lines that are off by default there (clock, ETA, signal, 앞차 출발).
// No Arduino calls, so it also builds on a PC. Text is UTF-8.
#pragma once
#include <math.h>
#include <stdint.h>
#include <string.h>
#include <algorithm>
#include <string>
#include <vector>
#include <ArduinoJson.h>

namespace navhud {

enum Source { SRC_NONE = 0, SRC_TMAP, SRC_NAVER, SRC_KAKAO };
enum Item { IT_GUIDANCE, IT_NEXT, IT_LANE, IT_SPEED, IT_STATUS, IT_VEHICLE, IT_OTHER, IT_COUNT };

static const uint32_t STALE_MS = 3000;

struct Guidance {
  int turn = -1;
  double dist = -1.0, segment = -1.0;
  std::string text;
  int toll = 0;               // KRW, 0 unknown
  bool tollgate = false;
  std::string underpass;
};

struct Lane {
  bool valid = false;
  double dist = -1.0;
  std::vector<int> dirs;      // -1: not an integer
  std::vector<int8_t> rec;    // 1 / 0, -1: not an object
  bool hasLanes = false, hasDirs = false;
};

struct Camera {
  int type = -1;
  double dist = -1.0, limit = 0.0;
  bool rear = false;
  bool ok() const { return type >= 0 && dist > 0.0 && (limit > 0.0 || type == 22); }
};

struct Speed {
  bool valid = false;
  bool hasCamera = false, hasSection = false, trafficInfo = false;
  Camera camera;
  double secDist = -1.0, secLimit = 0.0, secAvg = 0.0;
};

struct Frame {
  uint32_t id;
  uint8_t len;
  uint8_t d[8];
};

// ---------- JSON helpers (navigation_route._number / _first) ----------
inline double number(JsonVariantConst v, double def) {
  double x;
  if (v.is<bool>()) x = v.as<bool>() ? 1.0 : 0.0;
  else if (v.is<double>()) x = v.as<double>();
  else if (v.is<const char *>()) {
    const char *s = v.as<const char *>();
    char *end = nullptr;
    x = strtod(s, &end);
    if (end == s) return def;
    while (*end == ' ') end++;
    if (*end) return def;
  } else return def;
  return isfinite(x) ? x : def;
}

inline JsonVariantConst first(JsonVariantConst o, std::initializer_list<const char *> names) {
  for (const char *n : names) {
    JsonVariantConst v = o[n];
    if (!v.isNull()) return v;
  }
  return JsonVariantConst();
}

inline bool truthy(JsonVariantConst v) {
  if (v.isNull()) return false;
  if (v.is<bool>()) return v.as<bool>();
  if (v.is<double>()) return v.as<double>() != 0.0;
  if (v.is<const char *>()) return v.as<const char *>()[0] != 0;
  return v.size() > 0;
}

inline std::string str(JsonVariantConst v) {
  return v.is<const char *>() ? std::string(v.as<const char *>()) : std::string();
}

inline bool has(const std::string &s, const char *w) { return s.find(w) != std::string::npos; }

inline std::string lower(std::string s) {
  for (char &c : s) if (c >= 'A' && c <= 'Z') c += 32;
  return s;
}

inline int pyRound(double x) { return (int)nearbyint(x); }   // half to even, as Python's round()

template <size_t N> inline bool in(int v, const int (&a)[N]) {
  for (int x : a) if (x == v) return true;
  return false;
}

// NavigationRouteData.classify() != "none"
inline bool classified(int t, const std::string &text) {
  static const int CODES[] = {12, 16, 1000, 13, 19, 1001, 7, 17, 44, 75, 76, 102, 105, 112, 115, 118, 1002, 1006,
                              6, 18, 43, 73, 74, 101, 104, 111, 114, 117, 123, 124, 1003, 1007, 14};
  if (in(t, CODES) || (t >= 131 && t < 143)) return true;
  std::string l = lower(text);
  for (const char *w : {"유턴", "u-turn", "uturn", "좌회전", "왼쪽", "left", "우회전", "오른쪽", "right"})
    if (has(l, w)) return true;
  return false;
}

// ---------- drawing (mcan_hud.py) ----------
static const int TURN_STRAIGHT = 11;
static const uint8_t BAR_NONE = 0xF, DIRECTION_NONE = 0x0F;

inline int hudTurnType(int t) {
  static const int R[] = {6, 43, 73, 74, 101, 104, 111, 114, 117, 123, 124, 195, 196};
  static const int L[] = {7, 44, 75, 76, 102, 105, 112, 115, 118};
  static const int S[] = {103, 106, 113, 116, 119, 120, 121, 122, 175, 151, 152, 185, 186, 187, 188, 189};
  if (in(t, R)) return 18;
  if (in(t, L)) return 17;
  if (in(t, S)) return TURN_STRAIGHT;
  return t == 15 ? 14 : t;
}

inline int straightPreview(int t) {
  switch (t) {
    case 13: case 19: return 67;
    case 18: case 21: return 66;
    case 12: case 16: case 17: case 20: return 70;
    case 14: return 72;
    default: return -1;
  }
}

inline int barTenths(int dist, int scale) {
  if (dist > scale) return 10;
  return std::max(1, std::min(10, dist / (scale / 10)));
}

inline int barPercent(double dist, int scale) {
  return std::max(1, std::min(100, pyRound(dist * 100.0 / scale)));
}

inline int barScale(double start) { return start > 500 ? 1000 : 300; }

inline bool isHighwayExit(int t, const std::string &s) {
  return t == 18 && (has(s, "IC") || has(s, "JC") || has(s, "분기점") || has(s, "출구"));
}

inline bool laneMatches(const Lane &l, double dist) {
  return l.valid && l.dist > 0.0 && fabs(l.dist - dist) <= 50;
}

inline bool uturnGuidance(int t, const std::string &text, const Lane &l, double dist) {
  if (t != 12) return false;
  if (has(text, "유턴")) return true;
  if (!laneMatches(l, dist) && !(l.valid && l.dist <= 0 && 0.0 < dist && dist <= 300)) return false;
  if (!l.hasLanes || !l.hasDirs || l.rec.size() != l.dirs.size()) return false;
  int picked = 0;
  for (size_t i = 0; i < l.rec.size(); i++) {
    if (l.rec[i] != 1) continue;
    picked++;
    if (l.dirs[i] != 8) return false;
  }
  return picked > 0;
}

inline bool laneForJunction(const Lane &l, double dist) {
  if (laneMatches(l, dist)) return true;
  if (!l.valid || l.dirs.empty()) return false;
  return l.dist <= 0.0 && 0.0 < dist && dist <= 300;
}

// -1: keep the crossroads
inline int laneSide(int t, const Lane &l) {
  if ((t != 12 && t != 13) || !l.valid || !l.hasDirs) return -1;
  int dirs = 0;
  for (int d : l.dirs) if (d > 0) dirs |= d;
  if (!(dirs & 7)) return -1;
  if (!(dirs & 1)) return 0x0810;
  int side = t == 12 ? 0x0800 : 0x0010;
  if (dirs & 1) side |= 0x0001;
  if (dirs & 2) side |= 0x0800;
  if (dirs & 4) side |= 0x0010;
  return side;
}

inline bool showTurn(int t, double dist, const Lane &l, bool afterExit) {
  bool preview = t == 12 || t == 13 || t == 14 || t == 16 || t == 19;
  if (!preview || afterExit || dist <= 300) return true;
  return dist <= 500 && laneMatches(l, dist);
}

struct TurnCode { int turn; uint8_t display, direction; uint16_t side; };
static const uint16_t SIDE_TURN = 0x0811;
static const TurnCode TURN_CODES[] = {
  {12, 13, 36, SIDE_TURN}, {13, 13, 12, SIDE_TURN}, {14, 31, 36, 0},      {16, 13, 32, SIDE_TURN}, {17, 13, 45, 0x4001},
  {18, 13, 3, 0x0003},     {19, 13, 16, SIDE_TURN}, {20, 13, 44, SIDE_TURN}, {21, 13, 4, SIDE_TURN},
};

struct TbtArgs {
  int turn = -1, next = -1, scale = 300, junction = -1, rotary = 0;
  double dist = -1.0;
  std::string text, underpass;
  bool afterExit = false, tollgate = false, preview = false;
};

// 0x115, or false to leave the AVN's frame alone
inline bool tbtPayload(const TbtArgs &a, uint8_t out[8]) {
  int dist = std::max(0, std::min(0xFFFFFF, pyRound(a.dist)));
  int value = dist < 1000 ? dist : std::min(0xFFFF, dist / 1000);
  uint8_t unit = dist < 1000 ? 0 : 0x10, tenths = dist < 1000 ? 0 : (dist % 1000) / 100;
  auto put = [&](int display, int side, int direction, int bar) {
    out[0] = display;
    out[1] = side >> 8;
    out[2] = side & 0xFF;
    out[3] = direction;
    out[4] = value >> 8;
    out[5] = value & 0xFF;
    out[6] = unit;
    out[7] = (bar << 4) | tenths;
    return true;
  };
  if (a.turn == 2 || a.turn == 201) {
    if (dist <= 15) {
      memset(out, 0, 8);
      out[0] = 3;
      out[7] = 0xF0;
      return true;
    }
    return put(112, 0, 0, BAR_NONE);
  }
  if (a.tollgate || (a.turn == TURN_STRAIGHT && has(a.text, "톨게이트")))
    return put(178, 0, DIRECTION_NONE, dist > 1000 ? BAR_NONE : barTenths(dist, 1000));
  if (a.underpass == "side_right" || a.underpass == "access_left" || a.underpass == "access_straight") {
    bool side = a.underpass == "side_right";
    if (a.preview) return put(side ? 84 : 91, 0, DIRECTION_NONE, BAR_NONE);
    return put(46, 0, side ? 12 : 36, barTenths(dist, a.scale));
  }
  if (a.rotary >= 1 && a.rotary <= 12) {
    int h = a.rotary;
    if (a.preview) return put(0x60 + h, 0, DIRECTION_NONE, BAR_NONE);
    int arm = (h >= 11 || h == 1) ? 0x0001 : (h >= 2 && h <= 5) ? 0x0010 : (h >= 7 && h <= 10) ? 0x0800 : 0;
    return put(32, arm | 0x0008, (h * 4) % 48, barTenths(dist, 300));
  }
  if (a.turn == TURN_STRAIGHT) {
    int p = straightPreview(a.next);
    return put(p < 0 ? 65 : p, 0, DIRECTION_NONE, BAR_NONE);
  }
  if (a.preview && straightPreview(a.turn) >= 0) return put(straightPreview(a.turn), 0, DIRECTION_NONE, BAR_NONE);
  if (isHighwayExit(a.turn, a.text) && dist > 1000) return put(164, 0, DIRECTION_NONE, BAR_NONE);
  for (const TurnCode &c : TURN_CODES) {
    if (c.turn != a.turn) continue;
    int display = c.display, side = c.side;
    if (a.turn == 12 || a.turn == 13) {
      if (a.afterExit) {
        display = 17;
        side = 0;
      } else if (a.junction >= 0) side = a.junction;
    }
    return put(display, side, c.direction, barTenths(dist, a.scale));
  }
  return false;
}

inline bool cameraPayload(int kind, double limit, double dist, double kph, uint8_t out[8]) {
  if (limit <= 0.0 || dist <= 0.0 || (kind != 0 && kind != 1 && kind != 7)) return false;
  int step = std::max(1, std::min(15, pyRound(limit / 10.0)));
  const uint8_t p[8] = {(uint8_t)(kind == 1 ? step : kind == 7 ? step << 4 : 0),
                        (uint8_t)((kind == 0 ? step << 4 : 0) | (kph > limit ? 4 : 0)), 0, 0, 0xF0, 0, 0x0F, 0xFF};
  memcpy(out, p, 8);
  return true;
}

inline std::string distanceText(double m) {
  char b[24];
  m = std::max(0.0, m);
  if (m < 1000.0) snprintf(b, sizeof(b), "%dm", std::max(1, (int)ceil(m / 50.0)) * 50);
  else snprintf(b, sizeof(b), "%.1fkm", ceil(m / 100.0) / 10.0);
  return b;
}

// 0xF0 + UTF-16LE; an empty text is just a terminator
inline std::vector<uint8_t> textBody(const std::string &s) {
  std::vector<uint8_t> b(1, 0xF0);
  auto unit = [&](uint32_t u) {
    if (b.size() < 121) {
      b.push_back(u & 0xFF);
      b.push_back(u >> 8);
    }
  };
  for (size_t i = 0; i < s.size();) {
    uint8_t c = s[i];
    int n = c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
    uint32_t cp = n == 1 ? c : c & (0xFF >> (n + 1));
    for (int k = 1; k < n && i + k < s.size(); k++) cp = (cp << 6) | (s[i + k] & 0x3F);
    i += n;
    if (cp >= 0x10000) {
      cp -= 0x10000;
      unit(0xD800 | (cp >> 10));
      unit(0xDC00 | (cp & 0x3FF));
    } else unit(cp);
  }
  if (b.size() == 1) b.resize(3, 0);
  return b;
}

// ---------- what the phone last sent ----------
class NavData {
 public:
  Source source = SRC_NONE;

  // One item_update. The caller drops the bulky items (route, map) and reports them with note().
  void update(Source src, const char *name, JsonVariantConst v, uint32_t now) {
    if (!select(src, now)) return;
    int it = item(name);
    stamp(it, now);
    bool obj = v.is<JsonObjectConst>();
    if (it == IT_GUIDANCE) {
      guidance = obj ? parseGuidance(v) : Guidance();
      rawDist = obj ? number(v["distance_m"], NAN) : NAN;
    } else if (it == IT_NEXT) {
      next = obj ? parseGuidance(v) : Guidance();
      double d = obj ? number(v["distance_m"], NAN) : NAN;
      // Naver and TMAP measure the next point from the car; the segment is from the current one.
      if ((src == SRC_NAVER || src == SRC_TMAP) && !isnan(d) && !isnan(rawDist)) {
        next.segment = std::max(0.0, nearbyint(d - rawDist));
        if (src == SRC_NAVER) next.dist = next.segment;
      }
    } else if (it == IT_LANE) {
      lane = obj ? parseLane(v) : Lane();
    } else if (it == IT_SPEED) {
      speed = obj ? parseSpeed(v) : Speed();
    } else if (it == IT_STATUS) {
      offRoute = obj && truthy(first(v, {"off_route", "offRoute"}));
    } else if (it == IT_VEHICLE) {
      kph = obj ? number(v["speed_kph"], 0.0) : 0.0;
    }
  }

  void note(Source src, uint32_t now) {
    if (select(src, now)) stamp(IT_OTHER, now);
  }

  bool fresh(int it, uint32_t now) const {
    if (seen[it]) return now - at[it] <= STALE_MS;
    if (it == IT_SPEED || it == IT_GUIDANCE) return anySeen && now - anyAt <= STALE_MS;
    return fresh(IT_GUIDANCE, now);
  }

  Guidance guidance, next;
  Lane lane;
  Speed speed;
  bool offRoute = false;
  double kph = 0.0;

  static int item(const char *n) {
    static const char *const N[] = {"guidance_current", "guidance_next", "lane_current", "speed", "navigation_status", "vehicle"};
    for (int i = 0; i < 6; i++) if (!strcmp(n, N[i])) return i;
    return IT_OTHER;
  }

 private:
  bool seen[IT_COUNT] = {}, anySeen = false;
  uint32_t at[IT_COUNT] = {}, anyAt = 0;
  double rawDist = NAN;

  void stamp(int it, uint32_t now) {
    seen[it] = true;
    at[it] = now;
    anySeen = true;
    anyAt = now;
  }

  // One app at a time: another one takes over only after the current one went quiet.
  bool select(Source src, uint32_t now) {
    if (src == source) return true;
    if (source != SRC_NONE && anySeen && now - anyAt <= STALE_MS) return false;
    *this = NavData();
    source = src;
    return true;
  }

  static Guidance parseGuidance(JsonVariantConst v) {
    Guidance g;
    g.turn = (int)number(first(v, {"turn_type", "turnType", "nTBTTurnType", "tbt_turn_type"}), -1);
    g.dist = number(first(v, {"distance_m", "distance", "turn_distance", "nTBTDist", "tbt_dist"}), -1.0);
    g.segment = number(first(v, {"display_distance_m", "distance_m", "distance"}), -1.0);
    g.text = str(first(v, {"main_text", "text", "road_name", "szTBTMainText"}));
    JsonVariantConst fee = v["toll_fee_won"];
    double f = fee.is<bool>() ? -1.0 : number(fee, -1.0);
    if (f > 0 && f <= 655340 && fmod(f, 10) == 0) g.toll = (int)f;
    g.tollgate = v["tollgate"].is<bool>() && v["tollgate"].as<bool>();
    g.underpass = str(v["underpass"]);
    return g;
  }

  static Lane parseLane(JsonVariantConst v) {
    Lane l;
    l.valid = true;
    l.dist = number(v["distance_m"], -1.0);
    l.hasLanes = v["lanes"].is<JsonArrayConst>();
    l.hasDirs = v["dirs"].is<JsonArrayConst>();
    if (l.hasLanes)
      for (JsonVariantConst x : v["lanes"].as<JsonArrayConst>())
        l.rec.push_back(x.is<JsonObjectConst>() ? truthy(x["recommended"]) : -1);
    if (l.hasDirs)
      for (JsonVariantConst x : v["dirs"].as<JsonArrayConst>())
        l.dirs.push_back(x.is<int>() && !x.is<bool>() ? x.as<int>() : -1);
    return l;
  }

  static Camera parseCamera(JsonVariantConst v) {
    Camera c;
    c.type = (int)number(first(v, {"type", "sdi_type", "sdiType"}), -1);
    c.dist = number(first(v, {"distance_m", "sdi_distance_m", "sdiDistanceM"}), -1.0);
    c.limit = number(first(v, {"speed_limit_kph", "limit_kph", "sdi_speed_limit_kph", "sdiSpeedLimitKph"}), 0.0);
    c.rear = truthy(v["rear"]);
    return c;
  }

  // NavigationRouteData.speed_events / speed_notice
  static Speed parseSpeed(JsonVariantConst v) {
    Speed s;
    s.valid = true;
    JsonVariantConst sec = v["section"];
    if (sec.is<JsonObjectConst>()) {
      double limit = number(first(sec, {"speed_limit_kph", "limit_kph", "section_speed_limit_kph", "sectionSpeedLimitKph"}), 0.0);
      double dist = number(first(sec, {"remaining_distance_m", "distance_m", "section_remaining_distance_m", "sectionRemainingDistanceM"}), -1.0);
      if (truthy(first(sec, {"active", "section_active", "sectionActive"})) &&
          !truthy(first(sec, {"suspended", "section_suspended", "sectionSuspended"})) &&
          !truthy(first(sec, {"off_route", "offRoute"})) && limit > 0.0 && dist > 0.0) {
        s.hasSection = true;
        s.secLimit = limit;
        s.secDist = dist;
        s.secAvg = std::max(0.0, number(first(sec, {"average_speed_kph", "section_average_speed_kph", "sectionAverageSpeedKph", "average_kph"}), 0.0));
      }
    }
    JsonVariantConst p = v["sdi"].is<JsonObjectConst>() ? v["sdi"] : v;
    Camera c = parseCamera(p);
    int block = (int)number(first(p, {"block_type", "sdi_block_type", "sdiBlockType"}), -1);
    double blockDist = number(first(p, {"block_distance_m", "sdi_block_distance_m", "sdiBlockDistanceM"}), -1.0);
    double blockLimit = number(first(p, {"block_speed_kph", "sdi_block_speed_kph", "sdiBlockSpeedKph"}), 0.0);
    if (!s.hasSection && (block == 2 || block == 3) && blockDist > 0.0) {
      double limit = blockLimit > 0.0 ? blockLimit : c.limit;
      if (limit > 0.0) {
        s.hasSection = true;
        s.secLimit = limit;
        s.secDist = blockDist;
        s.secAvg = 0.0;
      }
    }
    if (!s.hasSection) {
      if (!c.ok() && v["sdi_secondary"].is<JsonObjectConst>()) c = parseCamera(v["sdi_secondary"]);
      if (c.ok()) {
        s.hasCamera = true;
        s.camera = c;
      }
    }
    JsonVariantConst n = v["notice"];
    s.trafficInfo = n.is<JsonObjectConst>() && str(n["kind"]) == "traffic_info" && number(n["distance_m"], -1.0) > 0.0;
    return s;
  }
};

// ---------- McanHud ----------
class McanHud {
 public:
  bool active = false;
  std::string text;

  // One 10 ms step: the frames to send now.
  void update(uint32_t frame, const NavData &n, uint32_t now, std::vector<Frame> &out) {
    const bool stream = n.fresh(IT_GUIDANCE, now);
    const bool guided = stream && !n.offRoute;
    const Lane noLane;
    const Lane &lane = guided && n.fresh(IT_LANE, now) ? n.lane : noLane;
    const bool speedOk = n.speed.valid && n.fresh(IT_SPEED, now) && !n.offRoute;
    const double kph = n.fresh(IT_VEHICLE, now) ? n.kph : 0.0;

    uint8_t cam[8];
    bool haveCam = speedOk && n.speed.hasCamera && cameraPayload(n.speed.camera.type, n.speed.camera.limit, n.speed.camera.dist, kph, cam);
    bool rear = haveCam && n.speed.camera.rear, front = haveCam && !rear, section = false;
    if (!haveCam && speedOk && n.speed.hasSection) haveCam = section = cameraPayload(1, n.speed.secLimit, n.speed.secDist, kph, cam);
    if (!haveCam && speedOk && n.speed.trafficInfo) {
      static const uint8_t NOTICE[8] = {0xff, 0xf0, 0x09, 0x00, 0xf0, 0x0f, 0x0f, 0xff};
      memcpy(cam, NOTICE, 8);
      haveCam = true;
    }
    const bool send = frame % 5 == 0;
    if (send && haveCam) push(out, 0x1E5, cam, 8);

    uint8_t p[8];
    bool have = false, rerouting = false;
    double dist = n.guidance.dist;
    std::string label = n.guidance.text;
    int toll = stream && guided ? n.guidance.toll : 0;
    if (guided) {
      const Guidance &g = n.guidance;
      bool nextOk = n.fresh(IT_NEXT, now) && n.next.dist >= 0.0 && classified(n.next.turn, n.next.text);
      int nextTurn = nextOk ? hudTurnType(n.next.turn) : -1;
      int turn = hudTurnType(g.turn);
      bool tollgate = g.tollgate;
      if (uturnGuidance(turn, label, lane, dist)) turn = 14;
      // a tollgate that is the next item after a keep-going one
      bool ahead = hudTurnType(g.turn) == TURN_STRAIGHT && !g.tollgate && nextOk &&
                   (n.next.tollgate || (nextTurn == TURN_STRAIGHT && (has(n.next.text, "톨게이트") || has(n.next.text, "요금소")))) &&
                   n.next.segment >= 0.0 && dist >= 0.0;
      if (ahead) {
        dist += n.next.segment;
        label = n.next.text;
        tollgate = true;
        toll = 0;
      }
      if (!haveManeuver || turn != manTurn || label != manText) {
        prevExit = curExit;
        curExit = isHighwayExit(turn, label);
        haveManeuver = true;
        manTurn = turn;
        manText = label;
        shown = false;
        junction = -1;
      }
      if (laneForJunction(lane, dist)) {
        int s = laneSide(turn, lane);
        if (s >= 0) junction = s;
      }
      std::string under = ahead ? "" : g.underpass;
      if (under.empty() && !ahead) under = g.turn == 119 ? "access_straight" : g.turn == 123 ? "side_right" : "";
      bool underKnown = under == "side_right" || under == "access_left" || under == "access_straight";
      int rotary = !ahead && g.turn >= 131 && g.turn <= 142 ? g.turn - 130 : 0;
      bool show = shown || (rotary || underKnown ? dist <= 400 : showTurn(turn, dist, lane, prevExit));
      if ((show && !shown) || dist > manStart + 100.0) manStart = dist;
      shown = show;
      TbtArgs a;
      a.turn = turn;
      a.dist = dist;
      a.text = label;
      a.next = nextTurn;
      a.scale = barScale(manStart);
      a.afterExit = prevExit;
      a.tollgate = tollgate;
      a.preview = !show;
      a.underpass = under;
      a.junction = junction;
      a.rotary = rotary;
      have = tbtPayload(a, p);
    } else if (stream) {
      static const uint8_t REROUTE[8] = {0x09, 0, 0, 0x0f, 0, 0x05, 0, 0xf0};
      memcpy(p, REROUTE, 8);
      have = rerouting = true;
    }

    std::string alert;
    if (have && !rerouting) {
      if (rear) alert = "후면단속" + distanceText(n.speed.camera.dist);
      else if (section) {
        alert = "구간" + distanceText(n.speed.secDist);
        if (n.speed.secAvg > 0.0) alert += " " + std::to_string(pyRound(n.speed.secAvg));
      } else if (front && keepGoing(p[0])) alert = "카메라" + distanceText(n.speed.camera.dist);
    }

    if (have && (p[0] == 112 || p[0] == 3) && dist <= 200) {
      goal = true;
      goalFrame = frame;
      arrived = false;
    } else if (!have && goal) {
      if (frame - goalFrame <= 100) {
        arrived = true;
        arrivedUntil = frame + 500;
      }
      goal = false;
    } else if (have) {
      goal = arrived = false;
    }
    if (!have && arrived && (int32_t)(frame - arrivedUntil) < 0) {
      static const uint8_t ARRIVED[8] = {3, 0, 0, 0, 0, 0, 0, 0xF0};
      memcpy(p, ARRIVED, 8);
      have = true;
      label.clear();
    }

    if (!have) {
      if (active) {
        queueText("");
        active = false;
      }
    } else {
      active = true;
      if (rerouting) label.clear();
      if (!alert.empty()) label = alert;
      if (!haveText || label != text) queueText(label);
      if (send) {
        push(out, 0x115, p, 8);
        uint8_t bar[8] = {0, 0, 0, 0xc0, 0xff, 0xff, 0x0f, 0};
        if (p[0] == 178) {
          if (dist <= 1000) {
            const uint8_t gate[8] = {0, 0, 0, 0x40, (uint8_t)(toll / 10 >> 8), (uint8_t)(toll / 10), (uint8_t)(toll ? 1 : 0),
                                     (uint8_t)barPercent(dist, 1000)};
            memcpy(bar, gate, 8);
          }
        } else if (keepGoing(p[0]) || p[0] == 164 || p[0] == 3 || (p[0] > 0x60 && p[0] <= 0x60 + 12)) {
          bar[7] = 0;
        } else {
          bar[7] = rerouting ? 100 : barPercent(dist, p[0] == 32 ? 300 : barScale(manStart));
        }
        push(out, 0x123, bar, 8);
      }
    }

    if (!queue.empty()) {
      if (textWait > 0) textWait--;
      else {
        Frame f = queue.front();
        queue.erase(queue.begin());
        out.push_back(f);
        if (f.d[0] >> 4 == 1) textWait = 3;   // the HUD answers a first frame with flow control
      }
    }
  }

  // Someone else (the EON) draws the HUD now: say nothing, start afresh later.
  void yield() { *this = McanHud(); }

 private:
  bool haveManeuver = false, shown = false, prevExit = false, curExit = false;
  int manTurn = -1, junction = -1;
  std::string manText;
  double manStart = 0.0;
  bool goal = false, arrived = false, haveText = false;
  uint32_t goalFrame = 0, arrivedUntil = 0;
  std::vector<Frame> queue;
  int textWait = 0;

  static bool keepGoing(uint8_t d) { return d == 65 || d == 66 || d == 67 || d == 70 || d == 72; }

  static void push(std::vector<Frame> &out, uint32_t id, const uint8_t *d, uint8_t len) {
    Frame f;
    f.id = id;
    f.len = len;
    memcpy(f.d, d, len);
    out.push_back(f);
  }

  // ISO-TP, padded with 0xAA; starts 120 ms after the new 0x115 like the AVN's
  void queueText(const std::string &s) {
    text = s;
    haveText = true;
    textWait = 12;
    queue.clear();
    std::vector<uint8_t> b = textBody(s);
    uint8_t d[8];
    if (b.size() <= 7) {
      memset(d, 0xAA, 8);
      d[0] = b.size();
      memcpy(d + 1, b.data(), b.size());
      push(queue, 0x4A9, d, 8);
      return;
    }
    d[0] = 0x10;
    d[1] = b.size();
    memcpy(d + 2, b.data(), 6);
    push(queue, 0x4A9, d, 8);
    int seq = 1;
    for (size_t i = 6; i < b.size(); i += 7, seq++) {
      memset(d, 0xAA, 8);
      d[0] = 0x20 | (seq & 0xF);
      memcpy(d + 1, b.data() + i, std::min<size_t>(7, b.size() - i));
      push(queue, 0x4A9, d, 8);
    }
  }
};

}  // namespace navhud
