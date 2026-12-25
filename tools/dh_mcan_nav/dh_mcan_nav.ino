// Genesis DH: phone navigation on the stock HUD without the EON (Waveshare ESP32-S3-RS485-CAN).
//
// The phone's navigation module (TMAP / Naver / Kakao) looks for the EON's broadcast on UDP 7705
// and sends its guidance to that address, WebSocket port 7714. This board answers in the EON's
// place, turns the guidance into the AVN's own HUD frames (nav_hud.h) and sends them on MM-CAN.
//   - Only 0x115, 0x123, 0x1E5 and 0x4A9 are ever sent.
//   - The AVN keeps sending its own "no guidance" frames at 5 Hz: ours follows each of them at once
//     (like the panda's echo in safety_hyundai_community.h).
//   - Guidance older than 3 s stops ours, and the AVN's frames are left alone.
//   - While an EON broadcasts on the same Wi-Fi, or another sender draws the HUD, the board is silent.
//   - Sending is off until it is switched on at http://<board IP>/ (kept over restarts). Off means
//     listen-only: the board does not even acknowledge frames.
//
// CAN: the board's own terminals (TX 15, RX 16, high-speed chip) on the HUD section of the MM-CAN
// (centre terminals of the toggle switch), where the EON's panda is tapped in too: the gateway panda
// then takes our frames for the EON's and holds the AVN's back. Jumper NC. 100 kbit/s.
// Arduino-ESP32 3.x, "ESP32S3 Dev Module", USB CDC On Boot: Enabled; library ArduinoJson 7.
#include <Arduino.h>
#include <stdarg.h>
#include <WiFi.h>
#include <WiFiUdp.h>
#include <WebServer.h>
#include <Preferences.h>
#include <Update.h>
#include <driver/twai.h>
#include <mbedtls/base64.h>
#include <mbedtls/sha1.h>
#include "nav_hud.h"

#define FW_VERSION "2026-12-24a"
#define SETUP_AP_SSID "DH-MCAN-NAV"
#define SETUP_AP_PASS "dhmcannav"
#define OTA_USER "dh"

#define CAN_TX_PIN 15
#define CAN_RX_PIN 16
#define DISCOVERY_PORT 7705
#define NAVI_PORT 7714

#define ECHO_MS 300          // our last frame is repeated after the AVN's for this long
#define EON_MS 5000          // another host's broadcast this recent: the phone belongs to it
#define BUS_ALIVE_MS 1000    // nothing is sent on a bus that says nothing
#define RIVAL_PER_S 12       // the AVN sends 0x115 at 5 Hz; more than this is another sender

static const char *const SRC_NAME[] = {"-", "티맵", "네이버", "카카오내비"};

struct Conn;   // before the prototypes the Arduino builder writes

static WebServer gWeb(80);
static WiFiServer gNavi(NAVI_PORT);
static WiFiUDP gUdp;
static Preferences gPrefs;
static bool webStarted = false, apOpen = false;
static uint32_t wifiTryMs = 0;
static String gSsid, gPass;

static navhud::NavData gNav;                 // under gNavLock
static SemaphoreHandle_t gNavLock;
static volatile bool gTxOn = false, gTxWanted = false, gCanUp = false, gHudActive = false;
static volatile uint32_t gEonMs = 0, gRivalMs = 0, gLastRxMs = 0;
static volatile bool gEonSeen = false, gRivalSeen = false, gRxSeen = false;
static volatile uint32_t gRx, gTx, gTxFail, gBusErr, gBusOff, gItems, gBadItems, gAvn;

// ---------- log ----------
#define LOG_RING 6000
static char logRing[LOG_RING];
static uint32_t logHead = 0;
static portMUX_TYPE logMux = portMUX_INITIALIZER_UNLOCKED;

void out(const char *s) {
  int n = (int)strlen(s);
  portENTER_CRITICAL(&logMux);
  for (int i = 0; i < n; i++) logRing[(logHead++) % LOG_RING] = s[i];
  portEXIT_CRITICAL(&logMux);
  if (Serial && Serial.availableForWrite() >= n) Serial.print(s);
}

void outf(const char *fmt, ...) {
  char buf[200];
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(buf, sizeof(buf), fmt, ap);
  va_end(ap);
  out(buf);
}

// ---------- CAN ----------
static inline bool within(bool seen, uint32_t at, uint32_t ms) { return seen && (uint32_t)(millis() - at) < ms; }
static bool eonPresent() { return within(gEonSeen, gEonMs, EON_MS); }
static bool rivalPresent() { return within(gRivalSeen, gRivalMs, 3000); }

static bool canStart(bool tx) {
  twai_general_config_t g = TWAI_GENERAL_CONFIG_DEFAULT((gpio_num_t)CAN_TX_PIN, (gpio_num_t)CAN_RX_PIN,
                                                        tx ? TWAI_MODE_NORMAL : TWAI_MODE_LISTEN_ONLY);
  g.rx_queue_len = 64;
  g.tx_queue_len = tx ? 16 : 0;
  g.alerts_enabled = TWAI_ALERT_BUS_OFF | TWAI_ALERT_BUS_ERROR;
  twai_timing_config_t t = TWAI_TIMING_CONFIG_100KBITS();
  twai_filter_config_t f = TWAI_FILTER_CONFIG_ACCEPT_ALL();
  if (twai_driver_install(&g, &t, &f) != ESP_OK) return false;
  if (twai_start() != ESP_OK) {
    twai_driver_uninstall();
    return false;
  }
  return true;
}

static void canStop() {
  twai_stop();                 // refused after a bus-off, which already stopped it
  twai_driver_uninstall();
}

static int guideIndex(uint32_t id) { return id == 0x115 ? 0 : id == 0x123 ? 1 : id == 0x1E5 ? 2 : id == 0x4A9 ? 3 : -1; }

static bool canSend(const navhud::Frame &f) {
  if (guideIndex(f.id) < 0) return false;
  twai_message_t m = {};
  m.identifier = f.id;
  m.data_length_code = f.len;
  memcpy(m.data, f.d, f.len);
  bool ok = twai_transmit(&m, 0) == ESP_OK;
  if (ok) gTx++;
  else gTxFail++;
  return ok;
}

// Everything on the bus happens in this task: receive, repeat ours after the AVN's, 100 Hz steps.
static void canTask(void *) {
  static navhud::McanHud hud;
  static std::vector<navhud::Frame> out;
  static navhud::Frame last[3];
  uint32_t lastMs[3] = {0, 0, 0}, frame = 0, retryMs = 0, rateMs = 0, rate = 0;
  bool lastOk[3] = {false, false, false};
  TickType_t step = xTaskGetTickCount();
  for (;;) {
    if (!gCanUp || gTxOn != gTxWanted) {
      if (gCanUp) canStop();
      gCanUp = false;
      if ((int32_t)(millis() - retryMs) < 0) {     // after a bus-off
        vTaskDelay(pdMS_TO_TICKS(50));
        continue;
      }
      bool tx = gTxWanted;
      retryMs = millis() + 1000;
      if (!canStart(tx)) continue;
      gTxOn = tx;
      gCanUp = true;
      hud.yield();
      memset(lastOk, 0, sizeof(lastOk));
      retryMs = millis();
      outf("%9lu  CAN %s\n", (unsigned long)millis(), tx ? "sending on" : "listen only");
    }
    twai_message_t m;
    if (twai_receive(&m, 1) == ESP_OK) {
      gRx++;
      gLastRxMs = millis();
      gRxSeen = true;
      int i = m.extd ? -1 : guideIndex(m.identifier);
      if (i == 0) rate++;
      if (i >= 0 && i < 3) {
        gAvn++;
        if (gTxOn && lastOk[i] && millis() - lastMs[i] < ECHO_MS && !eonPresent() && !rivalPresent()) canSend(last[i]);
      }
    }
    uint32_t alerts = 0;
    if (twai_read_alerts(&alerts, 0) == ESP_OK) {
      if (alerts & TWAI_ALERT_BUS_ERROR) gBusErr++;
      if (alerts & TWAI_ALERT_BUS_OFF) {           // stay off the bus for 5 s, then start afresh
        gBusOff++;
        outf("%9lu  CAN bus-off, silent for 5 s\n", (unsigned long)millis());
        canStop();
        gCanUp = false;
        retryMs = millis() + 5000;
        continue;
      }
    }
    uint32_t now = millis();
    if (now - rateMs >= 1000) {
      if (rate > RIVAL_PER_S) {
        if (!rivalPresent()) outf("%9lu  another sender draws the HUD (0x115 %lu/s): silent\n", (unsigned long)now, (unsigned long)rate);
        gRivalMs = now;
        gRivalSeen = true;
      }
      rate = 0;
      rateMs = now;
    }
    if (xTaskGetTickCount() - step < pdMS_TO_TICKS(10)) continue;
    step = xTaskGetTickCount();
    if (!gTxOn || eonPresent() || rivalPresent() || !within(gRxSeen, gLastRxMs, BUS_ALIVE_MS)) {
      hud.yield();
      memset(lastOk, 0, sizeof(lastOk));
      gHudActive = false;
      continue;
    }
    if (xSemaphoreTake(gNavLock, 0) != pdTRUE) continue;   // being written: 10 ms later
    out.clear();
    hud.update(frame++, gNav, now, out);
    xSemaphoreGive(gNavLock);
    if (gHudActive != hud.active) outf("%9lu  guidance on the HUD: %s\n", (unsigned long)now, hud.active ? "on" : "off");
    gHudActive = hud.active;
    for (const navhud::Frame &f : out) {
      canSend(f);
      int i = guideIndex(f.id);
      if (i < 3) {
        last[i] = f;
        lastMs[i] = now;
        lastOk[i] = true;
      }
    }
  }
}

// ---------- phone ----------
// One WebSocket per stream. The state stream is read; the map is read and thrown away (refusing it
// makes the phone reconnect for every picture); other pictures are refused.
#define CONNS 8
#define MSG_MAX 12288
#define CONN_IDLE_MS 45000
enum Kind : uint8_t { K_NEW, K_STATE, K_MAP };
struct Conn {
  WiFiClient c;
  bool used = false;
  Kind kind = K_NEW;
  navhud::Source src = navhud::SRC_NONE;
  uint32_t lastMs = 0;
  std::string req;            // handshake
  uint8_t hdr[14];            // frame header so far
  uint8_t hlen = 0, op = 0, mask[4];
  bool inBody = false, skip = false;
  uint64_t len = 0, pos = 0;
  std::string body;
};
static Conn gConn[CONNS];

static void drop(Conn &k) {
  k.c.stop();
  k = Conn();
}

static void answer(Conn &k, uint8_t op, const std::string &s) {
  if (s.size() > 125) return;
  std::string f;
  f += (char)(0x80 | op);
  f += (char)s.size();
  f += s;
  k.c.write((const uint8_t *)f.data(), f.size());
}

static bool endsWith(const std::string &s, const char *e) {
  size_t n = strlen(e);
  return s.size() >= n && !s.compare(s.size() - n, n, e);
}

// false: refused
static bool handshake(Conn &k) {
  size_t a = k.req.find(' '), b = k.req.find(' ', a + 1);
  if (a == std::string::npos || b == std::string::npos) return false;
  std::string path = navhud::lower(k.req.substr(a + 1, b - a - 1)), low = navhud::lower(k.req);
  size_t h = low.find("\r\nsec-websocket-key:");
  if (h == std::string::npos) return false;
  size_t s = h + 20, e = k.req.find("\r\n", s);
  std::string key = k.req.substr(s, e - s);
  while (key.size() && key[0] == ' ') key.erase(0, 1);
  while (key.size() && key.back() == ' ') key.pop_back();
  if (endsWith(path, "/state")) k.kind = K_STATE;
  else if (endsWith(path, "/map_main")) k.kind = K_MAP;
  else return false;
  k.src = path.find("/kakao/") != std::string::npos ? navhud::SRC_KAKAO
          : path.find("/naver/") != std::string::npos ? navhud::SRC_NAVER : navhud::SRC_TMAP;
  for (Conn &o : gConn)       // the phone reconnected: the old socket of the same stream is dead
    if (&o != &k && o.used && o.kind == k.kind && (o.src == k.src || k.kind == K_MAP)) drop(o);
  key += "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
  uint8_t sha[20], b64[32];
  size_t n = 0;
  mbedtls_sha1((const uint8_t *)key.data(), key.size(), sha);
  mbedtls_base64_encode(b64, sizeof(b64), &n, sha, sizeof(sha));
  std::string r = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ";
  r.append((const char *)b64, n);
  r += "\r\n\r\n";
  k.c.write((const uint8_t *)r.data(), r.size());
  if (k.kind == K_STATE) outf("%9lu  phone connected (%s)\n", (unsigned long)millis(), SRC_NAME[k.src]);
  return true;
}

// The modules write {"type":"item_update","name":"...", first: the name tells what to skip.
static std::string itemName(const std::string &s) {
  size_t a = s.find("\"name\":\"");
  if (a == std::string::npos || a > 80) return "";
  size_t e = s.find('"', a + 8);
  return e == std::string::npos ? "" : s.substr(a + 8, e - a - 8);
}

static void stateMessage(Conn &k, const std::string &s) {
  std::string name = itemName(s);
  bool wanted = navhud::NavData::item(name.c_str()) != navhud::IT_OTHER;
  JsonDocument doc;
  if (wanted && deserializeJson(doc, s.data(), s.size())) {
    gBadItems++;
    return;
  }
  gItems++;
  JsonVariantConst v = doc["value"];
  if (doc["present"].is<bool>() && !doc["present"].as<bool>()) v = JsonVariantConst();
  xSemaphoreTake(gNavLock, portMAX_DELAY);
  if (wanted) gNav.update(k.src, name.c_str(), v, millis());
  else gNav.note(k.src, millis());
  xSemaphoreGive(gNavLock);
}

static bool frameDone(Conn &k) {               // false: close
  k.inBody = false;
  k.hlen = 0;
  if (k.op == 8) {
    answer(k, 8, "");
    return false;
  }
  if (k.op == 9) answer(k, 10, k.body);
  else if (k.op == 1 && k.kind == K_STATE) stateMessage(k, k.body);
  return true;
}

static bool feed(Conn &k, const uint8_t *p, size_t n) {   // false: close
  while (n) {
    if (!k.inBody) {
      k.hdr[k.hlen++] = *p++;
      n--;
      if (k.hlen < 2) continue;
      uint8_t l7 = k.hdr[1] & 0x7F, ext = l7 == 126 ? 2 : l7 == 127 ? 8 : 0;
      bool masked = k.hdr[1] & 0x80;
      if (k.hlen < 2 + ext + (masked ? 4 : 0)) continue;
      k.len = l7;
      if (ext) {
        k.len = 0;
        for (int i = 0; i < ext; i++) k.len = (k.len << 8) | k.hdr[2 + i];
      }
      memset(k.mask, 0, 4);
      if (masked) memcpy(k.mask, k.hdr + 2 + ext, 4);
      k.op = k.hdr[0] & 0x0F;
      k.pos = 0;
      k.body.clear();
      // Too long (a route): its first bytes still name it, the rest is thrown away.
      k.skip = k.kind != K_STATE || k.op == 2 || k.len > MSG_MAX;
      k.inBody = true;
      if (k.len == 0 && !frameDone(k)) return false;
      continue;
    }
    size_t take = (size_t)std::min<uint64_t>(n, k.len - k.pos);
    size_t keep = k.op == 2 || k.kind != K_STATE ? (k.op >= 8 ? 125 : 0) : k.skip ? 128 : MSG_MAX;
    for (size_t i = 0; i < take && k.body.size() < keep; i++) k.body += (char)(p[i] ^ k.mask[(k.pos + i) & 3]);
    k.pos += take;
    p += take;
    n -= take;
    if (k.pos == k.len && !frameDone(k)) return false;
  }
  return true;
}

static void naviTick() {
  static uint8_t buf[4096];
  while (true) {
    WiFiClient c = gNavi.accept();
    if (!c) break;
    Conn *slot = NULL;
    for (Conn &k : gConn) if (!k.used) { slot = &k; break; }
    if (!slot || eonPresent()) {
      c.stop();
      break;
    }
    slot->used = true;
    slot->c = c;
    slot->c.setNoDelay(true);
    slot->lastMs = millis();
  }
  for (Conn &k : gConn) {
    if (!k.used) continue;
    uint32_t idle = k.kind == K_NEW ? 3000 : CONN_IDLE_MS;
    if (eonPresent() || (!k.c.connected() && !k.c.available()) || millis() - k.lastMs > idle) {
      drop(k);
      continue;
    }
    int avail = k.c.available();
    if (avail <= 0) continue;
    int n = k.c.read(buf, std::min<int>(avail, sizeof(buf)));
    if (n <= 0) continue;
    k.lastMs = millis();
    if (k.kind == K_NEW) {
      k.req.append((const char *)buf, n);
      size_t end = k.req.find("\r\n\r\n");
      if (end == std::string::npos) {
        if (k.req.size() > 2048) drop(k);
        continue;
      }
      std::string rest = k.req.substr(end + 4);
      k.req.resize(end + 2);
      if (!handshake(k)) {
        k.c.print("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
        drop(k);
        continue;
      }
      k.req.clear();
      if (!feed(k, (const uint8_t *)rest.data(), rest.size())) drop(k);
    } else if (!feed(k, buf, n)) {
      drop(k);
    }
  }
}

// The EON's broadcast in its place, unless an EON is there.
static void discoveryTick(uint32_t now) {
  static uint32_t sentMs = 0;
  char b[512];
  while (gUdp.parsePacket() > 0) {
    int n = gUdp.read((uint8_t *)b, sizeof(b) - 1);
    if (n <= 0) continue;
    JsonDocument doc;
    if (deserializeJson(doc, b, n)) continue;
    const char *ip = doc["ip"] | "";
    if (!ip[0] || WiFi.localIP().toString() == ip) continue;
    if (!eonPresent()) outf("%9lu  an EON (%s) is on this Wi-Fi: silent\n", (unsigned long)now, ip);
    gEonMs = now;
    gEonSeen = true;
  }
  if (now - sentMs < 1000 || eonPresent()) return;
  sentMs = now;
  int n = snprintf(b, sizeof(b), "{\"ip\":\"%s\",\"navi_debug\":0}", WiFi.localIP().toString().c_str());
  gUdp.beginPacket(WiFi.broadcastIP(), DISCOVERY_PORT);
  gUdp.write((const uint8_t *)b, n);
  gUdp.endPacket();
}

// ---------- web ----------
static const char *PAGE_HEAD =
    "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,"
    "initial-scale=1'><title>DH HUD</title><style>body{font-family:sans-serif;margin:16px}"
    "input,button{font-size:18px;margin:8px 0;width:100%}td{padding:2px 10px 2px 0}</style></head><body>";

static String row(const char *k, const String &v) { return String("<tr><td>") + k + "</td><td>" + v + "</td></tr>"; }

void webRoot() {
  bool conn = false;
  for (Conn &k : gConn) conn |= k.used && k.kind == K_STATE;
  bool bus = within(gRxSeen, gLastRxMs, BUS_ALIVE_MS);
  xSemaphoreTake(gNavLock, portMAX_DELAY);
  bool guide = gNav.fresh(navhud::IT_GUIDANCE, millis());
  std::string text = gNav.guidance.text;
  int turn = gNav.guidance.turn, dist = (int)gNav.guidance.dist;
  navhud::Source src = gNav.source;
  xSemaphoreGive(gNavLock);
  String safe;
  for (char c : text) safe += c == '<' || c == '&' ? ' ' : c;
  String o = PAGE_HEAD;
  o += "<meta http-equiv='refresh' content='3'><h2>폰 내비 → 순정 HUD</h2><p>펌웨어 " FW_VERSION "</p><table>";
  o += row("1. 차 신호(M-CAN)", bus ? "받는 중" : "<b>없음</b> (배선·시동 확인)");
  o += row("2. 폰 내비", eonPresent() ? "이온이 켜져 있어 쉬는 중" : conn ? String(SRC_NAME[src]) + " 연결됨" : "<b>연결 안 됨</b>");
  o += row("3. 안내", guide ? String(dist) + " m, 코드 " + turn + ", " + safe : "없음");
  o += row("4. HUD로 보내기", !gTxWanted ? "<b>꺼짐</b>" : rivalPresent() ? "다른 장치가 보내고 있어 쉬는 중"
                                       : gHudActive ? "나가는 중" : "켜짐 (안내 기다리는 중)");
  o += "</table><form method='post' action='/tx'><input type='hidden' name='on' value='";
  o += gTxWanted ? "0" : "1";
  o += gTxWanted ? "'><button>HUD로 보내기 끄기</button></form>" : "'><button>HUD로 보내기 켜기</button></form>";
  char b[200];
  snprintf(b, sizeof(b), "<p>받음 %lu / 순정 안내 %lu / 보냄 %lu / 못 보냄 %lu / 버스오류 %lu / 버스오프 %lu / 폰 자료 %lu (오류 %lu)</p>",
           (unsigned long)gRx, (unsigned long)gAvn, (unsigned long)gTx, (unsigned long)gTxFail, (unsigned long)gBusErr,
           (unsigned long)gBusOff, (unsigned long)gItems, (unsigned long)gBadItems);
  o += b;
  o += "<p><a href='/log'>기록</a> · <a href='/update'>펌웨어 업데이트</a> · <a href='/wifi'>Wi-Fi 설정</a></p></body></html>";
  gWeb.send(200, "text/html; charset=utf-8", o);
}

static void setTx(bool on) {
  gTxWanted = on;
  gPrefs.putBool("tx", on);
}

void webTx() {
  setTx(gWeb.arg("on") == "1");
  gWeb.sendHeader("Location", "/");
  gWeb.send(303, "text/plain", "");
}

void webLog() {
  uint32_t n = logHead < LOG_RING ? logHead : LOG_RING;
  String o;
  o.reserve(n + 64);
  o += "now ";
  o += String((unsigned long)millis());
  o += " ms\n";
  for (uint32_t i = logHead - n; i != logHead; i++) {
    char ch = logRing[i % LOG_RING];
    if (ch) o += ch;
  }
  gWeb.send(200, "text/plain; charset=utf-8", o);
}

void webWifiPage() {
  String o = PAGE_HEAD;
  o += "<h2>Wi-Fi 설정</h2><p>지금 저장된 핫스팟: ";
  o += gSsid.length() ? gSsid : String("(없음)");
  o += "</p><form method='post' action='/wifi'>이름(SSID)<input name='ssid' maxlength='32' autocapitalize='none'>"
       "비밀번호<input name='pass' maxlength='64' autocapitalize='none'><button type='submit'>저장</button></form></body></html>";
  gWeb.send(200, "text/html; charset=utf-8", o);
}

void webWifiSave() {
  String ssid = gWeb.arg("ssid"), pass = gWeb.arg("pass");
  ssid.trim();
  if (!ssid.length()) return gWeb.send(400, "text/plain; charset=utf-8", "이름이 비었습니다");
  gPrefs.putString("ssid", ssid);
  gPrefs.putString("pass", pass);
  gWeb.send(200, "text/html; charset=utf-8", "<meta charset='utf-8'><h2>저장했습니다. 보드를 다시 시작합니다.</h2>");
  delay(500);
  ESP.restart();
}

static bool otaAuthed = false, otaStarted = false;

void webUpdatePage() {
  if (!gWeb.authenticate(OTA_USER, SETUP_AP_PASS)) return gWeb.requestAuthentication();
  String o = PAGE_HEAD;
  o += "<h2>펌웨어 업데이트</h2><p>현재 버전: " FW_VERSION "</p><p><b>P단에서</b> 하세요.</p><form method='post' action='/update' enctype='multipart/form-data'>"
       "<input type='file' name='fw' accept='.bin'><button type='submit'>올리기</button></form></body></html>";
  gWeb.send(200, "text/html; charset=utf-8", o);
}

void webUpdateDone() {
  bool ok = otaAuthed && otaStarted && !Update.hasError();
  if (!otaAuthed) return gWeb.requestAuthentication();
  gWeb.send(200, "text/html; charset=utf-8",
            ok ? "<meta charset='utf-8'><h2>완료. 보드를 다시 시작합니다.</h2>"
               : "<meta charset='utf-8'><h2>실패. 기존 펌웨어 그대로입니다.</h2><a href='/update'>다시</a>");
  if (ok) {
    out("firmware update done, restarting\n");
    delay(500);
    ESP.restart();
  }
}

void webUpdateUpload() {
  HTTPUpload &u = gWeb.upload();
  if (u.status == UPLOAD_FILE_START) {
    otaAuthed = gWeb.authenticate(OTA_USER, SETUP_AP_PASS);
    otaStarted = false;
    if (!otaAuthed) return;
    outf("firmware update: %s\n", u.filename.c_str());
    otaStarted = Update.begin(UPDATE_SIZE_UNKNOWN);
  } else if (u.status == UPLOAD_FILE_WRITE) {
    if (otaStarted && Update.write(u.buf, u.currentSize) != u.currentSize) otaStarted = false;
  } else if (u.status == UPLOAD_FILE_END) {
    if (otaStarted) otaStarted = Update.end(true);
    outf("firmware update: %u bytes, %s\n", (unsigned)u.totalSize, otaStarted ? "ok" : "FAILED");
  } else if (u.status == UPLOAD_FILE_ABORTED) {
    if (otaStarted) Update.abort();
    otaStarted = false;
  }
}

static void startWeb() {
  if (webStarted) return;
  gWeb.on("/", webRoot);
  gWeb.on("/tx", HTTP_POST, webTx);
  gWeb.on("/log", webLog);
  gWeb.on("/wifi", HTTP_GET, webWifiPage);
  gWeb.on("/wifi", HTTP_POST, webWifiSave);
  gWeb.on("/update", HTTP_GET, webUpdatePage);
  gWeb.on("/update", HTTP_POST, webUpdateDone, webUpdateUpload);
  gWeb.begin();
  webStarted = true;
}

// The saved hotspot, tried again every 15 s (the phone may switch it on later). After 30 s (3 s
// with nothing saved) the setup Wi-Fi opens too, and closes a minute after the hotspot connects.
static void wifiTick(uint32_t now) {
  static bool wasUp = false;
  static uint32_t upMs = 0, beginMs = 0;
  bool up = WiFi.status() == WL_CONNECTED;
  if (up && !wasUp) {
    outf("%9lu  Wi-Fi \"%s\" (http://%s/)\n", (unsigned long)now, gSsid.c_str(), WiFi.localIP().toString().c_str());
    startWeb();
    gUdp.begin(DISCOVERY_PORT);
    gNavi.begin();
    gNavi.setNoDelay(true);
    upMs = now;
  } else if (!up && wasUp) {
    outf("%9lu  Wi-Fi lost\n", (unsigned long)now);
    for (Conn &k : gConn) if (k.used) drop(k);
    gUdp.stop();
    gNavi.end();
    wifiTryMs = now;
  }
  wasUp = up;
  if (up) {
    if (apOpen && now - upMs > 60000 && WiFi.softAPgetStationNum() == 0) {
      WiFi.softAPdisconnect(true);
      WiFi.mode(WIFI_STA);
      apOpen = false;
    }
    return;
  }
  bool visitor = apOpen && WiFi.softAPgetStationNum() > 0;   // trying a hotspot would cut them off
  if (gSsid.length() && !visitor && now - beginMs > 15000) {
    beginMs = now;
    WiFi.begin(gSsid.c_str(), gPass.c_str());
  }
  if (!apOpen && now - wifiTryMs > (gSsid.length() ? 30000UL : 3000UL)) {
    WiFi.mode(WIFI_AP_STA);
    WiFi.softAP(SETUP_AP_SSID, SETUP_AP_PASS);
    apOpen = true;
    outf("%9lu  setup Wi-Fi \"%s\" open (http://192.168.4.1/)\n", (unsigned long)now, SETUP_AP_SSID);
    startWeb();
  }
}

// ---------- serial ----------
static void serialLine(char *line) {
  while (*line == ' ') line++;
  if (line[0] == 'w' && line[1] == ' ') {       // w NAME|PASSWORD
    char *bar = strchr(line + 2, '|');
    if (!bar) return out("w NAME|PASSWORD\n");
    *bar = 0;
    gPrefs.putString("ssid", line + 2);
    gPrefs.putString("pass", bar + 1);
    out("hotspot saved, restarting\n");
    delay(300);
    ESP.restart();
  } else if (!strcmp(line, "on") || !strcmp(line, "off")) {
    setTx(line[1] == 'n');
  } else if (line[0]) {
    outf("tx %s, rx %lu avn %lu sent %lu failed %lu buserr %lu busoff %lu, items %lu\n"
         "s = status   on / off = send to the HUD   w NAME|PASSWORD = save the hotspot\n",
         gTxWanted ? "on" : "off", (unsigned long)gRx, (unsigned long)gAvn, (unsigned long)gTx, (unsigned long)gTxFail,
         (unsigned long)gBusErr, (unsigned long)gBusOff, (unsigned long)gItems);
  }
}

void setup() {
  Serial.begin(115200);
  outf("\nGenesis DH phone navigation -> HUD, firmware " FW_VERSION "\n");
  gNavLock = xSemaphoreCreateMutex();
  gPrefs.begin("mcannav", false);
  gSsid = gPrefs.getString("ssid", "");
  gPass = gPrefs.getString("pass", "");
  gTxWanted = gPrefs.getBool("tx", false);
  xTaskCreatePinnedToCore(canTask, "can", 8192, NULL, configMAX_PRIORITIES - 3, NULL, 1);
  WiFi.persistent(false);
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  WiFi.setAutoReconnect(false);
  if (gSsid.length()) WiFi.begin(gSsid.c_str(), gPass.c_str());
  wifiTryMs = millis();
}

void loop() {
  static char line[120];
  static int len = 0;
  static uint32_t lastReport = 0;
  uint32_t now = millis();
  wifiTick(now);
  if (WiFi.status() == WL_CONNECTED) {
    discoveryTick(now);
    naviTick();
  }
  if (webStarted) gWeb.handleClient();
  while (Serial.available()) {
    char ch = (char)Serial.read();
    if (ch == '\n' || ch == '\r') {
      line[len] = 0;
      if (len) serialLine(line);
      len = 0;
    } else if (len < (int)sizeof(line) - 1) {
      line[len++] = ch;
    }
  }
  if (now - lastReport >= 60000) {
    lastReport = now;
    outf("%9lu  rx %lu avn %lu sent %lu failed %lu buserr %lu busoff %lu | items %lu bad %lu | heap %lu\n",
         (unsigned long)now, (unsigned long)gRx, (unsigned long)gAvn, (unsigned long)gTx, (unsigned long)gTxFail,
         (unsigned long)gBusErr, (unsigned long)gBusOff, (unsigned long)gItems, (unsigned long)gBadItems,
         (unsigned long)ESP.getFreeHeap());
  }
  delay(2);
}
