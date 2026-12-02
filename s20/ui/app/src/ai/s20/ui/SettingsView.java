package ai.s20.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Settings like the comma 3X (selfdrive/ui/layouts/settings): panels on the left, rows on the right.
 * openpilot params change through s20uid (commands in /data/s20pilot/share/cmd, see s20/ui/settings_bridge.py);
 * phone actions (reboot, openpilot restart, run mode) are done by the root loop of s20/android/autostart.sh.
 */
final class SettingsView extends FrameLayout {
  static final File CMD_DIR = new File("/data/s20pilot/share/cmd");
  static final int GREEN = Color.rgb(51, 171, 76), BTN = Color.rgb(57, 57, 57), LINE = Color.rgb(51, 51, 51),
      GREY = Color.rgb(170, 170, 170), RED = Color.rgb(201, 34, 49);
  private static final String[] PANELS = {"장치", "토글", "차로", "내비", "허드", "소프트웨어", "S20"};
  static final File SHARE = new File("/data/s20pilot/share");

  private final Supplier<JSONObject> ui;
  private final Runnable onClose;
  private final LinearLayout panelList, content;
  private final TextView banner;
  private final List<Runnable> refreshers = new ArrayList<>();
  private final Map<String, Long> pending = new HashMap<>();  // key -> time of our last change (ignore stale values)
  private final Map<String, Object> pendingVal = new HashMap<>();
  private int panel = 0;
  private String lastCmdId = "";
  private JSONObject vals = new JSONObject(), st = new JSONObject();
  private boolean online;

  SettingsView(Context c, Supplier<JSONObject> ui, Runnable onClose) {
    super(c);
    this.ui = ui; this.onClose = onClose;
    setBackgroundColor(Color.BLACK);
    setClickable(true);  // keep touches away from the view below
    LinearLayout row = new LinearLayout(c);
    row.setOrientation(LinearLayout.HORIZONTAL);
    addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

    panelList = new LinearLayout(c);
    panelList.setOrientation(LinearLayout.VERTICAL);
    panelList.setPadding(dp(20), dp(16), dp(8), dp(16));
    // scrolls: on the phone in landscape (~410 dp high) the close button + 5 panels did not fit and "S20" was cut off
    panelScroll = new ScrollView(c);
    panelScroll.addView(panelList);
    row.addView(panelScroll, new LinearLayout.LayoutParams(dp(200), LayoutParams.MATCH_PARENT));

    LinearLayout right = new LinearLayout(c);
    right.setOrientation(LinearLayout.VERTICAL);
    row.addView(right, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
    banner = text(c, "", 15, Color.WHITE, false);
    banner.setPadding(dp(20), dp(10), dp(20), dp(10));
    banner.setBackground(round(Color.rgb(160, 100, 20), 12));
    banner.setVisibility(GONE);
    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    blp.setMargins(dp(12), dp(16), dp(24), 0);
    right.addView(banner, blp);
    scroll = new ScrollView(c);
    content = new LinearLayout(c);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(12), dp(8), dp(36), dp(40));
    scroll.addView(content);
    right.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
    buildPanels();
    tick();
  }

  // ---------- refresh from ui.json ----------

  private void tick() {
    if (getVisibility() == VISIBLE) refresh();
    postDelayed(this::tick, 500);
  }

  private ScrollView panelScroll, scroll;

  /** always from the first panel (장치) at the top, like the comma 3X, not where it was last closed */
  void open() {
    setVisibility(VISIBLE);
    refresh();
    show(0);
    panelScroll.scrollTo(0, 0);
    scroll.scrollTo(0, 0);
  }

  private void refresh() {
    JSONObject u = ui.get();
    online = u != null && System.currentTimeMillis() / 1000.0 - u.optDouble("t") < 3.0 && u.has("settings");
    st = online ? u.optJSONObject("settings") : new JSONObject();
    if (st == null) st = new JSONObject();
    JSONObject v = st.optJSONObject("values");
    if (v != null) {
      // keep our own change until s20uid reports it (ui.json lags by up to a second)
      for (Map.Entry<String, Object> e : pendingVal.entrySet())
        if (fresh(e.getKey())) try { v.put(e.getKey(), e.getValue()); } catch (Exception ignored) {}
      vals = v;
    }
    banner.setVisibility(online ? GONE : VISIBLE);
    banner.setText("openpilot 연결 대기 중 — 재시작이나 모드 변경 직후면 20~30초 걸립니다 (S20 메뉴는 사용 가능)");
    JSONObject last = st.optJSONObject("last");
    if (last != null && !lastCmdId.isEmpty() && lastCmdId.equals(last.optString("id"))) {
      String msg = last.optString("msg");
      if (!msg.isEmpty() || !last.optBoolean("ok")) toast(msg.isEmpty() ? "실패" : msg);
      if (!last.optBoolean("ok")) pending.clear();
      lastCmdId = "";
    }
    if (last != null && last.optString("id").equals("github_keys") && !last.optString("msg").equals(lastAsyncMsg)) {
      lastAsyncMsg = last.optString("msg");
      if (!lastAsyncMsg.isEmpty() && getVisibility() == VISIBLE) toast(lastAsyncMsg);
    }
    for (Runnable r : refreshers) r.run();
  }

  private String lastAsyncMsg = "";

  private boolean fresh(String key) {  // our own change is newer than the value in ui.json
    Long t = pending.get(key);
    return t != null && System.currentTimeMillis() - t < 2500;
  }

  // ---------- commands to s20uid ----------

  private void send(String op, String key, Object value) {
    try {
      String id = Long.toString(System.nanoTime());
      JSONObject j = new JSONObject().put("id", id).put("op", op);
      if (key != null) { j.put("key", key); pending.put(key, System.currentTimeMillis()); pendingVal.put(key, value); vals.put(key, value); }
      if (value != null) j.put("value", value);
      if (!CMD_DIR.isDirectory()) CMD_DIR.mkdirs();
      File tmp = new File(CMD_DIR, id + ".tmp"), out = new File(CMD_DIR, id + ".json");
      try (FileOutputStream f = new FileOutputStream(tmp)) { f.write(j.toString().getBytes(StandardCharsets.UTF_8)); }
      tmp.setReadable(true, false); tmp.setWritable(true, false);
      if (!tmp.renameTo(out)) throw new Exception("rename failed");
      lastCmdId = id;
      for (Runnable r : refreshers) r.run();
    } catch (Exception e) {
      toast("설정 전달 실패: " + e.getMessage());
    }
  }

  /** phone actions go to the root loop of s20/android/autostart.sh (cmdloop): no Magisk prompt needed */
  private void root(String what, String action) {
    try {
      File dir = new File("/data/s20pilot/share/rootcmd");
      File tmp = new File(dir, System.nanoTime() + ".tmp"), out = new File(dir, tmp.getName().replace(".tmp", ".cmd"));
      try (FileOutputStream f = new FileOutputStream(tmp)) { f.write(action.getBytes(StandardCharsets.UTF_8)); }
      tmp.setReadable(true, false); tmp.setWritable(true, false);
      if (!tmp.renameTo(out)) throw new Exception("rename failed");
      // reboot / power off just happen; mode changes and restarts take a while, so say so
      if (action.equals("update")) toast("업데이트 확인 중...");
      else if (action.startsWith("bt_")) toast(what + " 요청함");
      else if (!action.equals("reboot") && !action.equals("poweroff")) toast(what + " 요청함 — 20~30초 뒤 화면이 바뀝니다");
      // openpilot restarts for a mode change / restart: close the settings so the spinner and then the new screen show
      if (action.startsWith("mode_") || action.startsWith("cam_") || action.equals("restart") || action.equals("rebuild")) { setVisibility(GONE); onClose.run(); }
    } catch (Exception e) {
      toast(what + " 실패: " + e.getMessage() + " (PC 에서 autostart.sh restart 후 다시)");
    }
  }

  private void confirm(String title, String msg, String ok, Runnable action) {
    new AlertDialog.Builder(getContext(), AlertDialog.THEME_DEVICE_DEFAULT_DARK)
        .setTitle(title).setMessage(msg)
        .setPositiveButton(ok, (d, w) -> action.run())
        .setNegativeButton("취소", null).show();
  }

  // ---------- panels ----------

  private void buildPanels() {
    Context c = getContext();
    Button close = new Button(c);
    close.setText("✕");
    close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
    close.setTextColor(Color.WHITE);
    close.setBackground(round(BTN, 60));
    close.setOnClickListener(v -> { setVisibility(GONE); onClose.run(); });
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(60), dp(60));
    clp.bottomMargin = dp(12);
    panelList.addView(close, clp);
    for (int i = 0; i < PANELS.length; i++) {
      final int idx = i;
      TextView t = text(c, PANELS[i], 21, GREY, true);
      t.setPadding(dp(8), dp(11), dp(8), dp(11));
      t.setOnClickListener(v -> show(idx));
      panelList.addView(t);
    }
  }

  private void show(int idx) {
    panel = idx;
    for (int i = 0; i < PANELS.length; i++)
      ((TextView) panelList.getChildAt(i + 1)).setTextColor(i == idx ? Color.WHITE : GREY);
    content.removeAllViews();
    refreshers.clear();
    switch (idx) {
      case 0: device(); break;  // with the network rows (the 네트워크 panel was merged into it)
      case 1: toggles(); break;
      case 2: lanes(); break;
      case 3: navi(); break;
      case 4: hud(); break;
      case 5: software(); break;  // with the developer rows (the 개발자 panel was merged into it)
      default: s20(); break;
    }
    for (Runnable r : refreshers) r.run();
  }

  private void device() {
    textRow("차량", () -> {
      if (!st.optString("car").isEmpty()) return st.optString("car");
      String last = st.optString("car_last");
      return last.isEmpty() ? "인식 안 됨 (판다 연결 + 시동 켜면 인식)" : last + " (마지막 인식, 지금 시동 꺼짐)";
    });
    buttonRow("캘리브레이션 초기화", this::calibDesc, "초기화", true,
        () -> confirm("캘리브레이션 초기화", "캘리브레이션을 초기화할까요?", "초기화", () -> send("reset_calib", null, null)));
    buttonRow("전체 재빌드", () -> "빌드 결과를 모두 지우고 openpilot 을 처음부터 다시 빌드합니다 (주행 모델 포함, 30~90분). "
        + "업데이트 뒤에도 이상할 때만 쓰세요. 진행: 시작 화면 퍼센트 / APM tmux log.", "재빌드", false,
        () -> confirm("전체 재빌드", "빌드 결과를 모두 지우고 처음부터 다시 빌드할까요? 30~90분 걸리고 그동안 openpilot 을 쓸 수 없습니다.", "재빌드",
            () -> root("전체 재빌드", "rebuild")));
    section("네트워크");
    network();
    section("소리");
    extraStepper("S20AlertVolume", "경고음 크기", "openpilot 경고음·효과음 (콤마 소리 그대로). 위급 경고는 4초에 걸쳐 최대로 커집니다.", 10, " %", 20, 100);
    extraToggle("S20AlertWarning", "일반 경고음", "'핸들을 잡아 주세요' 같은 일반 경고 소리. 끄면 화면 경고만 나옵니다. "
        + "인게이지·해제·거부 효과음은 그대로 납니다.");
    extraToggle("S20AlertCritical", "위급 경고음", "'즉시 핸들을 잡으세요' 같은 위급 경고 소리. 끄면 화면 경고만 나옵니다 "
        + "(주행 중 openpilot 이 멈췄을 때 소리도 같이 꺼짐).");
  }

  /** like comma's settings (device.py): mount limits, where the device points now, steering calibration progress */
  private String calibDesc() {
    StringBuilder d = new StringBuilder("openpilot 은 장치가 좌우 4°, 위 5°, 아래 9° 안으로 달려 있어야 합니다.");
    JSONArray rpy = st.optJSONArray("calib_rpy");
    String status = st.optString("calib_status");
    if (rpy != null && rpy.length() == 3 && !status.isEmpty() && !status.equals("none") && !status.equals("uncalibrated")) {
      double pitch = rpy.optDouble(1), yaw = rpy.optDouble(2), roll = rpy.optDouble(0);
      d.append(String.format(Locale.US, " 지금 장치는 %s %.1f°, %s %.1f° 틀어져 있습니다 (기울기 %.1f°).",
          yaw > 0 ? "왼쪽" : "오른쪽", Math.abs(yaw), pitch > 0 ? "아래" : "위", Math.abs(pitch), roll));
      if (Math.abs(yaw) > 4 || pitch < -5 || pitch > 9) d.append(" 범위를 넘었습니다: 거치 각도를 고쳐 주세요.");
    } else {
      int perc = st.optInt("calib_perc");
      d.append(perc > 0 ? " 캘리브레이션 중 " + perc + "% (직선 도로를 몇 분 달리면 끝납니다)." : " 아직 캘리브레이션 전입니다.");
    }
    int lag = st.optInt("lag_perc", -1), tq = st.optInt("torque_perc", -1);
    if (lag >= 0) d.append(lag < 100 ? "\n조향 지연 캘리브레이션 " + lag + "%." : "\n조향 지연 캘리브레이션 완료.");
    if (tq >= 0) d.append(tq < 100 ? " 조향 토크 반응 캘리브레이션 " + tq + "%." : " 조향 토크 반응 캘리브레이션 완료.");
    d.append("\nopenpilot 은 계속 캘리브레이션하므로 초기화는 거의 필요 없습니다. 초기화하면 시동이 켜져 있을 때 openpilot 이 다시 시작됩니다.");
    return d.toString();
  }

  private void toggles() {
    toggleRow("OpenpilotEnabledToggle", "openpilot 사용",
        "openpilot 으로 차간거리 크루즈와 차로 유지 보조를 사용합니다. 운전자는 항상 주의를 기울여야 합니다. "
            + "바꾸면 시동이 켜져 있을 때 openpilot 이 다시 시작됩니다.", true);
    toggleRow("DisengageOnAccelerator", "가속 페달로 해제", "켜면 가속 페달을 밟을 때 openpilot 이 해제됩니다.", false);
    extraToggle("MadModeEnabled", "핸들 버튼 (MAD)",
        "크루즈 메인 버튼 = 조향만 켜기 / 끄면 전부 해제. SET·RES = 가감속도 켜기 "
            + "(SET 현재 속도, RES 이전 속도, 짧게 ±1, 길게 10 단위). 취소·브레이크 = 가감속만 멈춤 (조향 유지). "
            + "갭 짧게 = 차간거리 단계, 1.5초 길게 = 티맵↔네이버. 후진 뒤 D 에서 5 km/h 넘으면 조향 다시 켜짐. "
            + "제네시스 DH + SCC 하네스 + 판다 펌웨어(S20 패치) 필요. 바꾸면 다음 시동부터.");
    extraToggle("AutoResumeFromGas", "가속 페달로 재개",
        "MAD: 브레이크로 멈춘 가감속을 30 km/h 이상에서 가속 페달을 밟으면 다시 켭니다 (핸들 20° 이내, 깜빡이 끔).");
    choiceRow("LongitudinalPersonality", "주행 성향",
        "표준을 추천합니다. 공격적은 앞차를 더 가깝게 따라가고 가감속이 강합니다. 편안함은 앞차와 더 멀리 떨어집니다. "
            + "지원 차량은 핸들의 차간거리 버튼으로도 바꿀 수 있습니다.", new String[]{"공격적", "표준", "편안함"});
    // s20: no 초기 최대 속도 row (MAD sets the speed from SET / RES, g_blinker); speedRow() stays for a revert
    toggleRow("IsLdwEnabled", "차선 이탈 경고", "50 km/h 이상에서 깜빡이 없이 차선을 넘으면 경고합니다.", false);
    toggleRow("IsMetric", "미터법 사용", "속도를 mph 대신 km/h 로 표시합니다.", false);
    note("운전자 모니터링(실내 카메라)과 마이크 녹음은 S20 에서 쓰지 않아 뺐습니다.");
  }

  /** navigation apps on the main phone (TMAP / NAVER / Kakao LSPosed modules, like g_blinker) -> s20navid -> speed control */
  private void navi() {
    textRow("내비 연결", () -> {
      JSONObject n = latestNavi();
      if (n == null || !n.optBoolean("conn")) return "연결 안 됨 — 메인폰 내비 모듈이 같은 와이파이에서 S20 을 자동으로 찾습니다";
      String src = n.optString("source");
      return "연결됨: " + (src.equals("tmap") ? "티맵" : src.equals("naver") ? "네이버" : src.equals("kakao") ? "카카오내비" : src);
    });
    extraChoice("S20NaviApp", "내비 앱", "받을 내비 앱. 자동은 지금 보내고 있는 앱을 씁니다.",
        new String[]{"끔", "티맵", "네이버", "카카오", "자동"}, new int[]{0, 1, 2, 3, 4});
    extraToggle("S20NaviSpeedCtrl", "과속카메라·방지턱 감속",
        "내비의 과속카메라, 방지턱, 구간단속에 맞춰 openpilot 이 미리 감속합니다 (openpilot 종방향 제어일 때). "
            + "끄면 표시만 합니다.");
    extraStepper("AutoNaviSpeedBumpSpeed", "방지턱 통과 속도", "방지턱 위를 지나는 속도", 5, " km/h");
    extraStepper("AutoNaviSpeedSafetyFactor", "카메라 목표 속도", "제한속도 대비 % (105 = 제한 60 이면 63 km/h, 계기판 오차 보정)", 1, " %");
    extraStepper("AutoNaviSpeedCtrlEnd", "카메라 도착 여유", "카메라 몇 초 전까지 목표 속도로 줄일지", 1, " 초");
    extraStepper("AutoNaviSpeedDecelRate", "감속 세기", "카메라 앞 감속 (80 = 0.8 m/s²)", 10, "");
    extraStepper("AutoNaviSectionBoost", "구간단속 보상 가속", "구간 평균이 낮을 때 제한보다 더 낼 수 있는 속도 (0 = 끔)", 5, " km/h");
    note("S20 허드 폰에 내비 모듈(티맵/네이버/카카오 LSPosed)이 있어야 합니다. 같은 와이파이(핫스팟)면 따로 설정할 것은 없습니다. "
        + "허드 앱 연동과 화면 설정은 '허드' 메뉴에 있습니다.");
  }

  // g_blinker Bluetooth remote: functions (hud_remote.ALL_COMMANDS) and their names on the screen
  private static final String[] REMOTE_ACTIONS = {"res", "set", "cancel", "gap", "res_long", "set_long", "lane_left", "lane_right",
      "nav_toggle", "nav_tmap", "nav_naver", "hud_box", "voice", "noo_toggle"};
  private static final String[] REMOTE_NAMES = {"RES (+1)", "SET (-1)", "취소", "갭", "RES 길게 (+10)", "SET 길게 (-10)", "차로 좌",
      "차로 우", "맵 전환", "티맵", "네이버", "정보 박스", "음성", "NOO 켜기/끄기"};
  private static final String[] GESTURES = {"short", "long", "double"};
  private int learnGesture = 0;

  /** g_blinker lane changes: lane change assist, NOO, the Bluetooth remote and the DH B-CAN ESP32 blinker (s20/glb) */
  private void lanes() {
    section("차로 안 위치");
    extraStepper("LatOffsetCm", "좌우 오프셋", "차로 안에서 달리는 위치 (+ 왼쪽, - 오른쪽, 드래곤파일럿과 같은 방식). 폰이 앞유리 가운데가 "
        + "아니게 달려 차가 한쪽으로 치우치면 그 반대로 맞추세요. ±5 cm 부터 조금씩. 1초 안에 반영.", 1, " cm", -15, 15);
    section("조향 튜닝");
    note("기본은 콤마 자동 학습 그대로입니다 (토크·SR·지연). 아래를 바꾸면 1초 안에 반영되고, 숫자를 기본값으로 돌리면 원래대로입니다.");
    extraToggle("LateralTorqueCustom", "토크 직접 설정", "켜면 학습값(torqued) 대신 아래 토크 값으로 조향합니다. 끄면 다시 학습값을 씁니다. "
        + "DH 기본 튜닝: 토크 계수 2780, 마찰 98.");
    extraStepper("LateralTorqueAccelFactor", "토크 계수 (LatAccelFactor)", "×0.001. 클수록 같은 커브에 토크를 적게 씀 (조향이 약해짐), "
        + "작을수록 강해짐. 토크 직접 설정이 켜져 있을 때만", 20, "", 500, 5000);
    extraStepper("LateralTorqueFriction", "마찰 (Friction)", "×0.001. 작은 조향에서 미는 힘. 크면 직진에서 꿈틀댈 수 있음. "
        + "토크 직접 설정이 켜져 있을 때만", 2, "", 0, 300);
    extraStepper("LateralTorqueKpV", "P 게인 (고속)", "×0.01. 목표와 차이를 바로 고치는 힘 (콤마 기본 80). 크면 빠르지만 출렁일 수 있음. "
        + "토크 직접 설정이 켜져 있을 때만", 5, "", 10, 300);
    extraStepper("LateralTorqueKiV", "I 게인", "×0.01. 남는 차이를 천천히 고치는 힘 (콤마 기본 15). 토크 직접 설정이 켜져 있을 때만", 1, "", 0, 100);
    extraStepper("LateralTorqueKf", "피드포워드 배율", "×0.01. 예측 토크의 세기 (100 = 그대로). 커브가 약하면 올리고 과하면 내림. "
        + "토크 직접 설정이 켜져 있을 때만", 5, " %", 50, 200);
    extraStepper("SteerRatioRate", "SR 배율", "학습된 조향비(SR)에 곱하는 비율 (100 = 학습값 그대로). 커브에서 덜 돌면 낮추고, 더 돌면 높임", 1, " %", 30, 200);
    extraStepper("CustomSR", "SR 고정", "×0.1. 0 = 끔 (학습값 사용). 값을 넣으면 학습값과 배율 대신 이 조향비로 고정", 1, "", 0, 300);
    extraStepper("SteerActuatorDelay", "조향 지연", "×0.01초. 0 = 학습값(lagd) 사용. 값을 넣으면 그 지연으로 고정 (커브 진입이 늦으면 올림)", 1, "", 0, 100);
    extraToggle("NNFF", "NNFF (신경망 피드포워드)", "제네시스 DH 신경망 모델(2023년 다른 DH 차량 데이터)로 조향 토크를 예측합니다. "
        + "핸들을 잡지 않을 때(조향 꺼짐)만 바뀝니다. 순정 토크 한도 기준으로 학습돼서, 토크 409 차량은 반응이 다를 수 있습니다.");

    section("차로변경");
    extraToggle("LaneChangeEnabled", "차로변경 보조", "깜빡이와 핸들 입력으로 차로변경을 돕습니다 (끄면 콤마 기본). "
        + "리모컨·NOO 차로변경도 이 설정이 켜져 있어야 합니다. 주변은 운전자가 확인하세요.");
    extraToggle("AutoLaneChangeEnabled", "자동 차로변경", "깜빡이 뒤 핸들 입력 없이 차로변경을 시작합니다 (시험 기능).");
    extraChoice("AutoLaneChangeTimer", "자동 차로변경 대기", "깜빡이 뒤 기다리는 시간",
        new String[]{"즉시", "0.1초", "0.5초", "1초", "1.5초", "2초"}, new int[]{0, 1, 2, 3, 4, 5});
    extraStepper("AutoLaneChangeSpeed", "차로변경 최저 속도", "깜빡이·자동 차로변경을 허용하는 최저 속도", 5, " km/h", 0, 100);
    extraChoice("LaneChangeNeedTorque", "리모컨·NOO 차로변경 시작", "사용 안 함 / 조건이 맞으면 바로 / 핸들을 같은 방향으로 살짝 밀어야 시작",
        new String[]{"안 함", "바로", "핸들 밀기"}, new int[]{-1, 0, 1});

    section("커브 감속");
    extraToggle("TurnVisionControl", "커브 감속", "카메라(모델)가 보는 앞길의 커브로 미리 감속합니다 (오파 가감속일 때). "
        + "NOO 가 켜져 있으면 내비 경로선의 커브도 씁니다. 콤마 기본 커브 감속은 그대로 있고 더 느린 쪽이 적용됩니다.");
    extraStepper("AutoCurveSpeedFactor", "카메라 커브 민감도", "카메라로 본 커브를 몇 % 로 볼지 (클수록 더 일찍·많이 감속)", 10, " %", 50, 300);
    extraStepper("MapTurnSpeedFactor", "경로 커브 속도 비율", "내비 경로 곡률로 계산한 통과 속도에 곱하는 % (작을수록 더 느리게)", 5, " %", 50, 150);
    extraStepper("AutoCurveSpeedLowerLimit", "커브 최저 속도", "커브 목표 속도가 이 아래로는 안 내려감", 5, " km/h", 5, 80);
    extraStepper("AutoCurveSpeedDecelRate", "커브 감속 세기", "0 = 카메라 감속 세기와 같게 (×0.01 m/s²)", 10, "", 0, 300);

    section("NOO (내비 연동 주행)");
    extraToggle("NavigationOnOpenpilot", "NOO", "내비 경로로 회전조향과 분기·권장차로 차로변경을 합니다. 차로변경은 현재 차로·차로 수·도로경계·BSD 가 "
        + "모두 확실할 때만 합니다. 내비(티맵 권장) 연결 필요.");
    extraChoice("NooMode", "NOO 모드", "회전조향+차로준비+회전감속 / 회전조향+차로준비 / 차로준비만 / 회전감속만",
        new String[]{"전부", "감속 없이", "차로만", "감속만"}, new int[]{0, 1, 2, 3});
    extraStepper("NooLaneChangeSpeed", "NOO 차로준비 최저 속도", "일반 NOO 차로준비 최저 속도", 5, " km/h", 10, 60);
    extraToggle("NooTurnPocket", "회전차로 저속 대기", "좌·우회전 차로 준비를 정차 중에도 유지합니다 (10 km/h 이상, 옆 차로·경계·BSD 확인 후 진입).");
    extraStepper("NooHighwayPrepare", "고속도로 출구 준비 거리", "고속도로 분기에서 차로 준비를 시작하는 최대 거리", 100, " m", 0, 2000);
    extraStepper("NooLaneChangeDelay", "NOO 차로변경 대기", "깜빡이 켜고 기다린 뒤 시작 (10 = 1초)", 1, "", 0, 30);
    extraStepper("NooTurnSpeed", "NOO 회전 속도", "NOO 회전 구간 목표 속도 (모드 '전부'·'감속만', 오파 가감속일 때)", 5, " km/h", 20, 60);
    extraStepper("NooTurnEndTime", "NOO 회전감속 준비", "회전 몇 초 전까지 목표 속도로 줄일지", 1, " 초", 2, 12);
    extraChoice("NooRouteSteer", "경로 모양 조향", "회전 60 m 앞, 50 km/h 이하에서 내비 경로선의 모양을 조향에 섞습니다 (20 km/h 이하 최대 60%). "
        + "핸들을 잡거나 반대로 틀면 바로 꺼짐. 표시만: 섞는 비율만 계산해 보여 줌.",
        new String[]{"끔", "표시만", "조향"}, new int[]{0, 1, 2});
    textRow("경로 조향 비율", () -> {
      JSONObject n = latestNavi();
      JSONObject r = n != null ? n.optJSONObject("route_steer") : null;
      return r == null ? "–" : String.format(java.util.Locale.US, "%d%%%s", Math.round(r.optDouble("blend") * 100), r.optInt("mode") == 1 ? " (표시만)" : "");
    });
    textRow("NOO 상태", () -> {
      JSONObject n = latestNavi();
      return n != null && n.optBoolean("conn") ? "내비 연결됨" : "내비 연결 안 됨 (내비 메뉴 참고)";
    });

    section("블루투스 리모컨");
    extraToggle("BtRemoteEnabled", "리모컨 사용", "S20(오파)에 직접 페어링한 블루투스 리모컨으로 크루즈 버튼·차로변경·맵 전환 등을 보냅니다. "
        + "오파 가감속을 처음 켜는 건 핸들의 SET/RES 로 하세요 (판다는 차의 실제 버튼만 믿음). 바꾸면 다음 시동부터.");
    textRow("리모컨 연결", () -> {
      JSONObject n = latestNavi();
      JSONObject r = n != null ? n.optJSONObject("remote") : null;
      if (r == null) return vals.optInt("BtRemoteEnabled") == 1 ? "상태 없음 (리모컨 대기)" : "꺼짐";
      int link = r.optInt("link");
      return link == 2 ? "연결됨" : link == 1 ? "절전 · 눌러 깨우기" : link == 3 ? "연결 끊김 (비정상)" : "연결 안 됨";
    });
    buttonRow("리모컨 페어링", () -> "안드로이드 블루투스 설정을 엽니다. 리모컨을 페어링 모드로 두고 목록에서 고르세요.", "열기", false,
        () -> root("블루투스 설정", "bt_settings"));
    LinearLayout gr = row("학습할 누름", "아래 기능의 '학습' 을 누른 뒤 리모컨 버튼을 누르세요 (P단 정차 또는 시동 끈 상태).");
    Button[] gb = new Button[3];
    String[] gl = {"짧게", "길게", "두 번"};
    for (int i = 0; i < 3; i++) {
      final int idx = i;
      gb[i] = button(gl[i], BTN);
      gb[i].setOnClickListener(v -> { learnGesture = idx; paint(gb, idx); });
    }
    actions(gr, gb);
    paint(gb, learnGesture);
    for (int i = 0; i < REMOTE_ACTIONS.length; i++) {
      final String action = REMOTE_ACTIONS[i];
      buttonRow(REMOTE_NAMES[i], () -> learnedFor(action), "학습", true,
          () -> send("remote_learn", null, action + "|" + GESTURES[learnGesture]));
    }
    textRow("학습 상태", () -> {
      if (!vals.optString("BtRemoteLearn").isEmpty()) return "리모컨 버튼을 누르세요...";
      return or(vals.optString("BtRemoteStatus"), "–");
    });
    buttonRow("학습 지우기", () -> "배운 버튼과 리모컨을 모두 지웁니다 (다음에 학습한 리모컨이 새로 정해짐).", "지우기", true,
        () -> confirm("리모컨 학습 지우기", "배운 버튼을 모두 지울까요?", "지우기", () -> send("remote_clear", null, null)));
    extraStepper("RemoteLaneChangeDelay", "리모컨 차로변경 대기", "깜빡이 켜고 기다린 뒤 시작 (10 = 1초)", 1, "", 0, 30);
    extraStepper("CruiseButtonLongDelay", "길게 누름 판정", "RES/SET 길게 누름 판정 시간 (×0.01초)", 5, "", 30, 150);

    section("ESP32 자동 깜빡이 (B-CAN)");
    extraToggle("DhBcanBlinker", "자동 깜빡이", "리모컨·NOO 차로변경 때 B-CAN ESP32(같은 핫스팟)에 원터치 깜빡이를 요청해 외부 램프를 5번 깜빡입니다. "
        + "레버로 시작한 차로변경은 건드리지 않습니다.");
    extraToggle("DhBcanBlinkerCancel", "차로변경 끝나면 끄기", "차선을 넘으면(차선 인식, 없으면 2초 뒤) 남은 원터치 점멸을 끕니다.");
    extraToggle("DhBcanBlinkerHold", "리모컨 깜빡이 유지", "리모컨 좌/우를 누르면 반대쪽을 누를 때까지 계속 깜빡입니다.");
    textRow("ESP32 연결", () -> {
      JSONObject n = latestNavi();
      JSONObject b = n != null ? n.optJSONObject("blinker") : null;
      if (b == null) return vals.optInt("DhBcanBlinker") == 1 ? "상태 없음 (ESP32 가 같은 핫스팟에 있는지 확인)" : "꺼짐";
      String base = b.optInt("link") == 2 ? "연결됨 (신호 " + b.optInt("rssi") + " dBm)" : "연결 안 됨";
      if (b.has("dir")) base += " · 최근 " + b.optString("dir") + (b.optBoolean("ok") ? " 성공" : " 실패 " + b.optString("why"));
      return base;
    });
  }

  private String learnedFor(String action) {
    try {
      JSONObject m = new JSONObject(or(vals.optString("BtRemoteMapping"), "{}"));
      StringBuilder sb = new StringBuilder();
      for (java.util.Iterator<String> it = m.keys(); it.hasNext(); ) {
        String k = it.next();
        if (action.equals(m.optString(k))) {
          String g = k.substring(k.lastIndexOf('@') + 1);
          sb.append(sb.length() > 0 ? ", " : "").append(k.substring(0, k.lastIndexOf('@'))).append(' ')
              .append(g.equals("short") ? "짧게" : g.equals("long") ? "길게" : "두 번");
        }
      }
      return sb.length() > 0 ? "학습됨: " + sb : "학습 안 됨";
    } catch (Exception e) {
      return "학습 안 됨";
    }
  }

  /** the S20 HUD phone's Remote HUD app (s20/hud/remote_hud.py), settings as g_blinker's S20HUD group */
  private void hud() {
    extraToggle("S20Hud", "S20 허드 연동",
        "S20 허드 폰의 Remote HUD 앱에 속도·설정속도·차선·앞차·카메라 감속·경로 안내·지도를 보냅니다 "
            + "(UDP 7210, 그림 TCP 7211). 허드 앱이 자동으로 찾아 붙습니다.");
    textRow("허드 연결", () -> {
      JSONObject n = latestNavi();
      JSONObject h = n != null ? n.optJSONObject("hud") : null;
      if (vals.optInt("S20Hud") != 1) return "꺼짐";
      if (h == null || !h.optBoolean("connected")) return "허드 앱을 찾는 중 (같은 와이파이·핫스팟인지, 허드 앱이 켜져 있는지 확인)";
      return "연결됨: " + h.optString("ip");
    });
    extraChoice("S20NaviApp", "내비 앱", "허드 앱이 띄우고 오파가 받을 내비 (내비 메뉴와 같은 설정). 허드 연동 때는 '자동' 대신 쓰는 앱을 고르세요.",
        new String[]{"끔", "티맵", "네이버", "카카오", "자동"}, new int[]{0, 1, 2, 3, 4});

    section("화면 구성");
    extraChoice("EonClusterHudOutputMode", "출력 모드", "주행·지도·시스템 / 실시간 디버그 / S20 리모트(폰 상태 진단)",
        new String[]{"주행", "디버그", "리모트"}, new int[]{1, 2, 3});
    extraChoice("EonClusterHudLayoutMode", "배치", "3분할: 주행 + 지도 + 시스템 정보 / 2분할: 주행 + 지도만 (오른쪽 정보판 숨김, 지도 폭 확장)",
        new String[]{"3분할", "2분할"}, new int[]{1, 2});
    extraChoice("EonClusterHudNaviLayout", "네비모드", "주행모드: 위 배치 그대로 / 네비모드: 지도 8 : 주행 2 / 자동: 길안내 중 네비모드, "
            + "안내가 끝나고 5초 뒤 주행모드. 네비모드에서는 내비 지도도 가로로 넓게 받습니다.",
        new String[]{"주행", "네비", "자동"}, new int[]{0, 1, 2});
    extraStepper("EonClusterHudMapScaleTmap", "네비모드 지도 크기 · 티맵", "내비 앱 원본 지도 = 100. 작을수록 넓게, 최대 200. 기본 70", 5, " %", 30, 200);
    extraStepper("EonClusterHudMapScaleNaver", "네비모드 지도 크기 · 네이버", "내비 앱 원본 지도 = 100. 작을수록 넓게, 최대 200. 기본 70", 5, " %", 30, 200);
    extraStepper("EonClusterHudMapScaleKakao", "네비모드 지도 크기 · 카카오", "내비 앱 원본 지도 = 100. 작을수록 넓게, 최대 200. 기본 70", 5, " %", 30, 200);
    extraChoice("EonClusterHudScreenMode", "화면 모드", "자동(길안내 / 주행리포트) / 실시간 디버그 / 주행리포트 고정",
        new String[]{"자동", "디버그", "리포트"}, new int[]{1, 2, 3});
    extraChoice("EonClusterHudInfoBox", "정보 박스", "주행패널 오른쪽: HUD 정보(온도·CPU·TPMS·LIMIT) / 주행요약(시간·거리·속도·자동주행·급가감속). "
            + "경고 팝업은 어느 쪽이든 그 위에 뜹니다.",
        new String[]{"HUD 정보", "주행요약"}, new int[]{1, 2});
    extraChoice("EonClusterHudRadarInfo", "앞차 정보", "숨김 / 상대속도 / 거리 + 상대속도",
        new String[]{"숨김", "상대속도", "거리+속도"}, new int[]{0, 3, 4});
    extraToggle("EonClusterHudNavRoute", "내비 경로 선", "가까운 거리에서 모델 경로와 맞을 때만 내비 경로를 반투명 선으로 표시합니다.");
    extraChoice("EonClusterHudJunction", "분기 실사", "티맵 분기 실사 이미지와 도착정보 바: 끔 / 실사만 / 실사 + 도착·분·km 바",
        new String[]{"끔", "실사", "실사+바"}, new int[]{0, 1, 2});
    extraToggle("EonClusterHudTmapIcon", "티맵 회전 그림",
        "끔(기본): 앱 내장 화살표. 켬: 티맵 compact 그림(화살표+거리+도로명 배너라 검은 박스나 중복으로 보일 수 있음).");
    extraChoice("EonClusterHudLanguage", "언어", "허드 앱 글자", new String[]{"한국어", "English"}, new int[]{0, 1});

    section("밝기·테마");
    extraStepper("EonClusterHudBrightness", "밝기", "0 = 주야간 자동, 1~100 고정", 5, "", 0, 100);
    extraStepper("EonClusterHudDayBrightness", "주간 밝기", "자동 밝기(0)일 때 오전 7시 ~ 오후 7시", 5, "", 1, 100);
    extraStepper("EonClusterHudNightBrightness", "야간 밝기", "자동 밝기(0)일 때 오후 7시 ~ 다음 날 오전 7시", 5, "", 1, 100);
    extraChoice("EonClusterHudTheme", "테마", "자동: 지도 배경 밝기에 맞춰 전환 (판별 안 되면 시간 기준) / 다크 / 라이트",
        new String[]{"자동", "다크", "라이트"}, new int[]{0, 1, 2});

    section("주행 화면");
    extraToggle("EonClusterHudGuardrail", "가드레일", "모델이 인식한 도로 경계 위에만 세웁니다. 경계가 없으면 안 나옵니다.");
    extraStepper("EonClusterHudHaze", "원경 흐림", "지평선 근처를 배경색으로 흐리는 정도 (0 끔, 기본 55)", 5, " %", 0, 100);
    extraStepper("EonClusterHudRoadZ", "오르막·내리막 강도", "100 = 모델 그대로, 0 = 평지, 음수 = 위아래 반전 (오르막이 꺼져 보이면 -100)", 10, " %", -300, 300);
    extraStepper("EonClusterHudPitchDyn", "차체 기울기 반영", "가감속·요철로 차가 기울 때 수평선이 따라 움직이는 정도 (0 끔, 기본 60)", 10, " %", 0, 200);
    extraStepper("EonClusterHudViewPitch", "수평선 보정", "0.1도 단위. + 면 도로가 아래로, - 면 위로. 정지 상태에서 실제 도로 소실점에 맞추세요.", 1, " ×0.1°", -50, 50);

    section("화면 방향");
    extraChoice("EonClusterHudOrientation", "회전", "허드 폰 거치 방향", new String[]{"기본", "180도"}, new int[]{0, 2});
    extraToggle("EonClusterHudMirror", "좌우 미러", "유리 반사용: 화면 전체를 좌우로 뒤집습니다.");
    extraToggle("EonClusterHudPathFlip", "주행화면 좌우반전", "주행 장면만(경로·차선·차량·배경·가드레일) 뒤집고 글자는 그대로 둡니다.");

    section("순정 HUD (M-CAN)");
    extraToggle("McanHudTbt", "순정 HUD 회전 안내",
        "내비 회전 안내(화살표·거리·방면)·과속카메라·톨게이트를 차의 순정 HUD 에 M-CAN(판다 버스 1)으로 보냅니다. "
            + "판다와 차 M-CAN 사이에 저속(내결함)↔고속 CAN 변환기가 있어야 합니다. 변환기 없이 켜지 마세요. "
            + "순정 내비는 목적지 없이 두세요. 판다 펌웨어(S20 패치) 필요, 다음 시동부터 적용.");
    extraToggle("McanHudCameraText", "카메라 거리 글자", "카메라350m, 후면단속300m, 구간3.2km 89 처럼 남은 거리(구간은 평균속도). 끄면 후면단속·구간단속 글자만.");
    extraToggle("McanHudClock", "시계", "방향 글자 자리에 시계(오후 3:25): 다음 안내까지 1km 이상 직진과 정차 중에만.");
    extraToggle("McanHudEta", "도착 시각", "1km 이상 직진 구간에서 방향 이름 대신 도착 예정 시각(도착 오후 3:40). 끄면 시계 설정을 따름.");
    extraToggle("McanHudSignalTime", "신호 남은 시간", "정차 중 앞 신호가 빨간불이고 신호 정보(C-ITS)가 있으면 남은 시간(신호 23초).");
    extraToggle("McanHudLeadGo", "앞차 출발", "정차 중 앞차가 출발했는데 내 차가 서 있으면 '앞차 출발' (최대 10초).");

    section("성능");
    extraStepper("EonClusterHudFps", "허드 FPS", "주행정보 송신·허드 렌더링 속도. 권장 10, 0 = 화면 정지(연결 유지)", 1, "", 0, 15);
    extraStepper("EonClusterHudMapFps", "지도 FPS", "내비 지도 수신·전송 속도. 권장 3, 부하 최소 2, 움직임 우선 5", 1, "", 2, 5);
    extraStepper("EonClusterHudJpegQuality", "JPEG 품질", "허드 앱이 만드는 화면 품질. 권장 55, 선명도 우선 60", 5, "", 20, 95);
    note("값은 바로 허드 앱에 반영됩니다 (1초 안). APM 의 S20HUD 항목과 같은 설정입니다.");
  }

  private JSONObject latestNavi() {
    try { return ui.get().optJSONObject("navi"); } catch (Exception e) { return null; }
  }

  private void extraToggle(String key, String title, String desc) {
    LinearLayout r = row(title, desc);
    Button sw = button("", BTN);
    sw.setMinWidth(dp(120));
    sw.setOnClickListener(v -> send("put_extra", key, vals.optInt(key) == 1 ? 0 : 1));
    actions(r, sw);
    refreshers.add(() -> {
      boolean on = vals.optInt(key) == 1;
      sw.setText(on ? "켜짐" : "꺼짐");
      sw.setBackground(round(on ? GREEN : Color.rgb(90, 90, 90), 30));
      sw.setEnabled(online); sw.setAlpha(online ? 1f : 0.4f);
    });
  }

  private void extraChoice(String key, String title, String desc, String[] labels, int[] values) {
    LinearLayout r = row(title, desc);
    Button[] bs = new Button[labels.length];
    for (int i = 0; i < labels.length; i++) {
      final int idx = i;
      bs[i] = button(labels[i], BTN);
      bs[i].setOnClickListener(v -> { send("put_extra", key, values[idx]); paint(bs, idx); });
    }
    actions(r, bs);
    refreshers.add(() -> {
      for (Button b : bs) { b.setEnabled(online); b.setAlpha(online ? 1f : 0.4f); }
      if (!fresh(key)) for (int i = 0; i < values.length; i++) if (values[i] == vals.optInt(key)) paint(bs, i);
    });
  }

  private void extraStepper(String key, String title, String desc, int step, String unit) {
    extraStepper(key, title, desc, step, unit, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  private void extraStepper(String key, String title, String desc, int step, String unit, int lo, int hi) {
    extraStepper(key, title, desc, step, unit, lo, hi, null);
  }

  /** label: what the current value means, shown under the description (null: none) */
  private void extraStepper(String key, String title, String desc, int step, String unit, int lo, int hi,
                            java.util.function.IntFunction<String> label) {
    LinearLayout r = row(title, desc);
    TextView v = text(getContext(), "", 22, Color.WHITE, true);
    v.setGravity(Gravity.CENTER); v.setMinWidth(dp(150));
    TextView meaning = null;
    if (label != null) {
      meaning = text(getContext(), "", 17, Color.rgb(120, 200, 255), true);
      meaning.setPadding(0, dp(8), dp(24), 0);
      r.addView(meaning);
    }
    final TextView mv = meaning;
    Button minus = button("–", BTN), plus = button("+", BTN);
    minus.setOnClickListener(x -> { int n = Math.max(lo, Math.min(hi, vals.optInt(key) - step)); send("put_extra", key, n); v.setText(n + unit); if (mv != null) mv.setText(label.apply(n)); });
    plus.setOnClickListener(x -> { int n = Math.max(lo, Math.min(hi, vals.optInt(key) + step)); send("put_extra", key, n); v.setText(n + unit); if (mv != null) mv.setText(label.apply(n)); });
    actions(r, minus, v, plus);
    refreshers.add(() -> {
      minus.setEnabled(online); plus.setEnabled(online);
      if (!fresh(key)) { v.setText(vals.optInt(key) + unit); if (mv != null) mv.setText(label.apply(vals.optInt(key))); }
    });
  }

  /** what a main camera focus value (S20CamFocus, x100 HAL units) means */
  static String focusLabel(int n) {
    if (n <= 0) return "지금: 자동 초점 — 카메라가 스스로 맞춤 (주행 중 화각이 흔들릴 수 있어 비추천)";
    String where = n < 140 ? "먼 곳보다 더 멀리 (먼 곳도 흐려질 수 있음)"
        : n < 150 ? "먼 곳에 맞춤 (가까운 곳은 흐림)"
        : n < 160 ? "먼 곳 위주"
        : n <= 170 ? "먼 곳과 가까운 곳 사이 (권장)"
        : n < 190 ? "가까운 곳 위주 (먼 곳이 조금 흐려질 수 있음)"
        : n <= 210 ? "약 3m 앞에 맞춤 (먼 곳은 흐림)"
        : "아주 가까운 곳 (주행에 맞지 않음)";
    return "지금: " + where + (n == 155 ? " · 기본값" : "");
  }

  private void software() {
    textRow("버전", () -> or(vals.optString("Version"), "–"));
    textRow("브랜치", () -> or(vals.optString("GitBranch"), "–"));
    textRow("커밋", () -> {
      String cm = vals.optString("GitCommit");
      return cm.isEmpty() ? "–" : cm.substring(0, Math.min(10, cm.length())) + "  " + vals.optString("GitCommitDate");
    });
    note("업데이트: 우분투 창에서 cd /root/openpilot && git pull 후 S20 메뉴의 'openpilot 다시 시작'.");
    section("개발자");
    developer();
  }

  private void developer() {
    extraToggle("ShowCarrotHud", "왼쪽 HUD 박스", "켜짐: 주행 화면 왼쪽 아래 정보 박스(속도·크루즈·GAP·기어·주행모드·온도)를 표시합니다. "
        + "꺼짐: 숨김.");
    toggleRow("ShowDebugInfo", "UI 디버그 모드", "주행 화면 맨 위 와이파이 주소 옆에 상태 줄(카메라 fps, 캘리브레이션, 계획)을 표시합니다.", false);
    toggleRow("SshEnabled", "SSH 사용", "EON 처럼 포트 8022 로 SSH 접속 (키로만, 비밀번호 없음). APM 과 콤마 기본 키로 접속됩니다. "
        + "접속 주소는 네트워크 메뉴에 나옵니다.", false);
    LinearLayout k = row("SSH 키 (GitHub)", " ");
    TextView kd = (TextView) k.getTag();
    Button kb = button("설정", BTN);
    kb.setOnClickListener(v -> askText("GitHub 아이디", "이 아이디의 공개 SSH 키로도 접속할 수 있게 합니다 (비우면 삭제).",
        vals.optString("GithubUsername"), false, user -> send("github_keys", null, user)));
    actions(k, kb);
    refreshers.add(() -> {
      String u = vals.optString("GithubUsername");
      kd.setText(u.isEmpty() ? "콤마 기본 키(APM)만 접속 가능. GitHub 아이디를 넣으면 그 계정의 키도 허용합니다." : "GitHub " + u + " 의 키 + 콤마 기본 키");
      kb.setEnabled(online); kb.setAlpha(online ? 1f : 0.4f);
    });
    if (vals.optBoolean("IsReleaseBranch")) { note("릴리즈 브랜치에서는 개발자 토글이 숨겨집니다."); return; }
    toggleRow("JoystickDebugMode", "조이스틱 디버그 모드", "조이스틱으로 차를 직접 조작하는 테스트 모드입니다.", false);
    toggleRow("LongitudinalManeuverMode", "종방향 기동 모드", "가감속 기동 테스트 모드입니다 (openpilot 종방향 제어 차량).", false);
    toggleRow("LateralManeuverMode", "횡방향 기동 모드", "조향 기동 테스트 모드입니다.", false);
    View alpha = toggleRow("AlphaLongitudinalEnabled", "openpilot 종방향 제어 (알파)",
        "openpilot 이 가감속합니다 (알파). 이 차(SCC 버스 2 개조)는 레이더가 켜진 채라 레이더 AEB 가 유지되고, "
            + "레이더가 AEB 를 거는 동안은 레이더 신호가 그대로 차로 갑니다. 바꾸면 시동이 켜져 있을 때 openpilot 이 다시 시작됩니다.", true);
    refreshers.add(() -> alpha.setVisibility(st.optBoolean("alpha_avail") || vals.optBoolean("AlphaLongitudinalEnabled") ? VISIBLE : GONE));
  }

  // ---------- network (Wi-Fi, like the comma 3X network panel; done by the root loop of autostart.sh) ----------

  static JSONObject readJson(File f) {
    try { return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)); }
    catch (Exception e) { return new JSONObject(); }
  }

  /** the last build from launch_s20.sh: built.txt "<epoch> <commit>", building.txt "<start>\n<percent>" while scons runs,
   *  op_error.txt "<epoch>\n[build] <commit>..." when it failed */
  static String buildState() {
    String[] b = readText(new File(SHARE, "building.txt")).trim().split("\n");
    if (b.length > 1 && !b[0].isEmpty()) return "진행 중 " + b[1].trim() + "%";
    String[] d = readText(new File(SHARE, "built.txt")).trim().split("\\s+");
    long builtAt = d.length > 1 ? epoch(d[0]) : 0;
    String[] e = readText(new File(SHARE, "op_error.txt")).split("\n");
    if (e.length > 1 && e[1].startsWith("[build]") && epoch(e[0].trim()) > builtAt) {  // a later good build clears it
      String c = e[1].substring(7).trim();
      return "실패" + (c.length() >= 7 ? " (" + c.substring(0, 7) + ")" : "") + " — APM tmux log 에서 확인";
    }
    if (d.length < 2 || d[1].length() < 7) return "기록 없음 (다음 업데이트 때부터 표시)";
    String when = builtAt > 0
        ? " " + new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.KOREA).format(new java.util.Date(builtAt * 1000)) : "";
    return d[1].substring(0, 7) + " 완료" + when;
  }

  static long epoch(String s) {
    try { return Long.parseLong(s.trim()); } catch (Exception ignored) { return 0; }
  }

  static String readText(File f) {
    try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
  }

  private void network() {
    textRow("와이파이", () -> {
      JSONObject n = readJson(new File(SHARE, "net.json"));
      if (!n.optBoolean("wifi")) return "꺼짐";
      String ssid = n.optString("ssid");
      return ssid.isEmpty() ? "켜짐 (연결 안됨)" : ssid + "   " + n.optInt("rssi") + " dBm";
    });
    textRow("IP 주소", () -> {
      JSONObject n = readJson(new File(SHARE, "net.json"));
      String ip = n.optString("ip"), hs = n.optString("hotspot_ip");
      return (ip.isEmpty() ? "–" : ip) + (hs.isEmpty() ? "" : "   핫스팟 " + hs);
    });
    textRow("SSH 접속", () -> {
      JSONObject n = readJson(new File(SHARE, "net.json"));
      if (!n.has("t") || System.currentTimeMillis() / 1000 - n.optLong("t") > 20)
        return "상태 모름 (폰 쪽 스크립트가 안 돎: PC 에서 autostart.sh restart)";
      if (!n.optBoolean("ssh")) return "꺼짐 (개발자 → SSH 사용)";
      if (!n.optBoolean("ssh_up")) return "켜는 중... (처음엔 설치로 1분, 로그 share/log/ssh.log)";
      String ip = n.optString("ip").isEmpty() ? n.optString("hotspot_ip") : n.optString("ip");
      return "root@" + (ip.isEmpty() ? "127.0.0.1" : ip) + "  포트 8022";
    });
    LinearLayout w = row("와이파이 켜기 / 끄기", null);
    Button on = button("켜기", BTN), off = button("끄기", BTN);
    on.setOnClickListener(v -> root("와이파이 켜기", "wifi_on"));
    off.setOnClickListener(v -> confirm("와이파이 끄기", "와이파이를 끌까요? 핫스팟과 SSH 접속에 영향이 있을 수 있습니다.", "끄기", () -> root("와이파이 끄기", "wifi_off")));
    actions(w, on, off);

    LinearLayout sc = row("와이파이 목록", "찾기를 누르면 몇 초 뒤 주변 와이파이가 나옵니다. 연결을 누르고 비밀번호를 넣으세요.");
    Button find = button("찾기", BTN);
    find.setOnClickListener(v -> root("와이파이 찾기", "wifi_scan"));
    actions(sc, find);
    LinearLayout list = new LinearLayout(getContext());
    list.setOrientation(LinearLayout.VERTICAL);
    content.addView(list);
    TextView result = text(getContext(), "", 15, GREY, false);
    content.addView(result);
    final long[] shown = {0};
    refreshers.add(() -> {
      File f = new File(SHARE, "wifi_scan.txt");
      if (f.lastModified() != shown[0]) { shown[0] = f.lastModified(); fillWifiList(list, readText(f)); }
      String r = readText(new File(SHARE, "wifi_result.txt")).trim();
      result.setText(r.isEmpty() ? "" : "마지막 연결 시도: " + r);
    });
  }

  /** `cmd wifi list-scan-results`: BSSID Frequency RSSI Age SSID Flags, one network per line */
  private void fillWifiList(LinearLayout list, String scan) {
    list.removeAllViews();
    Map<String, int[]> best = new java.util.LinkedHashMap<>();
    Map<String, String> secOf = new HashMap<>();
    for (String line : scan.split("\n")) {
      String[] t = line.trim().split("\\s+");
      if (t.length < 5 || !t[0].matches("([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}")) continue;
      int rssi;
      try { rssi = Integer.parseInt(t[2]); } catch (Exception e) { continue; }
      StringBuilder ssid = new StringBuilder();
      StringBuilder flags = new StringBuilder();
      for (int i = 4; i < t.length; i++) {
        if (t[i].startsWith("[")) flags.append(t[i]);
        else if (flags.length() == 0) ssid.append(ssid.length() > 0 ? " " : "").append(t[i]);
      }
      String name = ssid.toString();
      if (name.isEmpty()) continue;  // hidden network
      String fl = flags.toString();
      String sec = fl.contains("SAE") || fl.contains("WPA3") ? "wpa3" : fl.contains("OWE") ? "owe"
          : fl.contains("PSK") || fl.contains("WPA") || fl.contains("RSN") ? "wpa2" : "open";
      int freq = 0;
      try { freq = Integer.parseInt(t[1]); } catch (Exception ignored) {}
      if (!best.containsKey(name) || best.get(name)[0] < rssi) { best.put(name, new int[]{rssi, freq}); secOf.put(name, sec); }
    }
    if (best.isEmpty()) { list.addView(text(getContext(), "  (찾은 와이파이 없음 — 찾기를 누르세요)", 15, GREY, false)); return; }
    java.util.List<Map.Entry<String, int[]>> nets = new ArrayList<>(best.entrySet());
    nets.sort((a, b) -> b.getValue()[0] - a.getValue()[0]);
    for (Map.Entry<String, int[]> e : nets) {
      String name = e.getKey(), sec = secOf.get(name);
      int rssi = e.getValue()[0];
      LinearLayout r = new LinearLayout(getContext());
      r.setOrientation(LinearLayout.HORIZONTAL);
      r.setGravity(Gravity.CENTER_VERTICAL);
      r.setPadding(dp(16), dp(8), 0, dp(8));
      TextView tv = text(getContext(), name, 18, Color.WHITE, false);
      android.graphics.drawable.Drawable wi = WifiIcon.get(getContext(), WifiIcon.level(rssi), WifiIcon.band(e.getValue()[1]));
      wi.setBounds(0, 0, dp(30), dp(30));
      tv.setCompoundDrawables(wi, null, null, null);  // the phone's Wi-Fi icon before the name
      tv.setCompoundDrawablePadding(dp(12));
      r.addView(tv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
      Button c = button("연결", BTN);
      c.setOnClickListener(v -> {
        if (sec.equals("open")) connectWifi(name, "", sec);
        else askText(name + " 비밀번호", "와이파이 비밀번호를 넣으세요.", "", true, pw -> connectWifi(name, pw, sec));
      });
      r.addView(c, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(56)));
      list.addView(r);
    }
  }

  private void connectWifi(String ssid, String password, String sec) {
    try {
      File dir = new File(SHARE, "rootcmd");
      File f = new File(dir, "wifi_connect.txt");
      try (FileOutputStream o = new FileOutputStream(f)) {
        o.write((ssid + "\n" + password + "\n" + sec + "\n").getBytes(StandardCharsets.UTF_8));
      }
      root(ssid + " 연결", "wifi_connect");
    } catch (Exception e) {
      toast("연결 요청 실패: " + e.getMessage());
    }
  }

  private void askText(String title, String msg, String initial, boolean password, java.util.function.Consumer<String> done) {
    android.widget.EditText in = new android.widget.EditText(getContext());
    in.setSingleLine(true);
    in.setText(initial);
    if (password) in.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
    new AlertDialog.Builder(getContext(), AlertDialog.THEME_DEVICE_DEFAULT_DARK)
        .setTitle(title).setMessage(msg).setView(in)
        .setPositiveButton("확인", (d, w) -> done.accept(in.getText().toString()))
        .setNegativeButton("취소", null).show();
  }

  private void s20() {
    LinearLayout m = row("실행 모드", "manager: 보통 (판다와 차가 있으면 주행). demo: 판다 없이 모델만 돌려 주행 화면 확인 (GPU 사용, 폰이 뜨거워짐).");
    TextView cur = text(getContext(), "", 20, Color.WHITE, true);
    Button bm = button("manager", BTN), bd = button("demo", BTN);
    bm.setOnClickListener(v -> root("manager 모드", "mode_manager"));
    bd.setOnClickListener(v -> confirm("demo 모드", "판다 없이 모델만 돌려 주행 화면을 보여줍니다. GPU 를 계속 써서 폰이 따뜻해집니다.", "demo", () -> root("demo 모드", "mode_demo")));
    actions(m, cur, bm, bd);
    refreshers.add(() -> cur.setText(readMode() + "   "));
    extraStepper("S20CamFocus", "주 카메라 초점", "주행 영상 카메라의 고정 초점 (누르면 1초 안에 바로 적용, 다시 시작 없음). "
        + "숫자가 클수록 가까운 곳이 선명하고, 작을수록 먼 곳이 선명합니다. 먼 곳 143, 3m 앞 200 정도, 기본 155. "
        + "0 = 자동 초점. 주행에는 먼 곳이 더 중요하니 150~175 사이를 권합니다.", 5, "", 0, 300, SettingsView::focusLabel);
    LinearLayout bw = row("언락 경고 건너뛰기 (실험)", " ");
    TextView bwd = (TextView) bw.getTag();
    Button bwb = button("", BTN);
    bwb.setMinWidth(dp(120));
    bwb.setOnClickListener(v -> {
      boolean on = readText(new File(SHARE, "bootwarn.txt")).trim().startsWith("on");
      if (on) confirm("언락 경고 건너뛰기 끄기", "다음 부팅부터 원래대로 잠금 해제 경고가 나옵니다.", "끄기",
          () -> root("언락 경고 건너뛰기 끄기", "bootwarn_off"));
      else confirm("언락 경고 건너뛰기 (실험)", "misc 파티션 맨 앞에 'qmmi' 를 써서, 다음 부팅부터 삼성 부트로더가 공장 테스트(QMMI) 모드로 "
          + "부팅하며 잠금 해제 경고를 건너뜁니다. 안드로이드도 그 모드로 켜지므로 처음 한 번은 "
          + "재부팅해서 화면·openpilot·와이파이가 평소대로인지 확인해 주세요. 이상하면 여기서 끄면 됩니다. "
          + "안드로이드가 안 켜지면: 리커버리 → adb shell → dd if=/dev/zero of=/dev/block/by-name/misc bs=8 count=1", "켜기",
          () -> root("언락 경고 건너뛰기 켜기", "bootwarn_on"));
    });
    actions(bw, bwb);
    refreshers.add(() -> {
      // "<on|off|other> <ro.bootmode> <soc manufacturer>" from autostart.sh
      String[] f = (readText(new File(SHARE, "bootwarn.txt")).trim() + "\n").split("\n")[0].trim().split("\\s+");
      String state = f.length > 0 ? f[0] : "", mode = f.length > 1 ? f[1] : "";
      boolean on = state.equals("on"), known = on || state.equals("off");
      bwb.setText(on ? "켜짐" : "꺼짐");
      bwb.setBackground(round(on ? GREEN : Color.rgb(90, 90, 90), 30));
      bwb.setEnabled(known); bwb.setAlpha(known ? 1f : 0.4f);
      bwd.setText("부팅 때 '부트로더 잠금 해제' 경고 화면을 건너뜁니다 (스냅드래곤 삼성폰, 다음 부팅부터). "
          + (state.equals("other") ? "지금은 misc 에 다른 부팅 명령이 있어 바꿀 수 없습니다. " : state.isEmpty() ? "상태 확인 전 (openpilot 다시 시작 후). " : "")
          + (mode.isEmpty() ? "" : "이번 부팅 모드: " + mode + (mode.equals("qmmi") ? " (경고 건너뜀)" : "")));
    });
    LinearLayout u = row("업데이트", " ");
    TextView ud = (TextView) u.getTag();
    Button ub = button("업데이트", BTN);
    final long[] asked = {0}, shownResult = {0};
    ub.setOnClickListener(v -> { asked[0] = System.currentTimeMillis() / 1000; root("업데이트 확인", "update"); });
    actions(u, ub);
    refreshers.add(() -> {
      // "<epoch> <message>" from autostart.sh update
      String r = readText(new File(SHARE, "update_result.txt")).trim();
      long ts = 0;
      String msg = r;
      int sp = r.indexOf(' ');
      if (sp > 0) { try { ts = Long.parseLong(r.substring(0, sp)); msg = r.substring(sp + 1); } catch (Exception ignored) {} }
      ud.setText("새 버전이 있으면 받아서(git pull) 앱을 다시 설치하고 openpilot 을 다시 시작합니다. 다시 시작할 때 "
          + "새 코드는 자동으로 빌드됩니다 (몇 분). 없으면 그대로 둡니다."
          + (msg.isEmpty() ? "" : "\n마지막: " + msg) + "\n빌드: " + buildState());
      // "확인 중..." is only the row text; the toast waits for the result
      if (asked[0] > 0 && ts >= asked[0] && ts != shownResult[0] && !msg.endsWith("...")) { shownResult[0] = ts; toast(msg); }
    });
    // right under the update (moved from the 장치 panel)
    LinearLayout pw = row("재부팅 / 전원 끄기", "폰 전체를 다시 켜거나 끕니다.");
    Button rb = button("재부팅", BTN), off = button("전원 끄기", RED);
    rb.setOnClickListener(v -> confirm("재부팅", "폰을 재부팅할까요?", "재부팅", () -> root("재부팅", "reboot")));
    off.setOnClickListener(v -> confirm("전원 끄기", "폰을 끌까요?", "전원 끄기", () -> root("전원 끄기", "poweroff")));
    actions(pw, rb, off);
    LinearLayout r = row("openpilot 다시 시작", "카메라 브리지와 openpilot 을 다시 시작합니다 (git pull 후 등).");
    Button rs = button("다시 시작", BTN);
    rs.setOnClickListener(v -> confirm("openpilot 다시 시작", "다시 시작할까요?", "다시 시작", () -> root("openpilot 다시 시작", "restart")));
    actions(r, rs);
    LinearLayout a = row("안드로이드 화면", "'화면': 폰 원래 런처(앱 목록). 홈 버튼(또는 아래에서 위로 쓸기)으로 돌아옵니다. 시동 꺼진 홈 화면에서 "
        + "오른쪽→왼쪽으로 빠르게 쓸어도 열립니다. '설정': 블루투스, 화면 밝기 등 (와이파이는 네트워크 메뉴). "
        + "'홈 앱': 기본 홈 앱 바꾸기.");
    Button ah = button("화면", BTN), as = button("설정", BTN), home = button("홈 앱", BTN);
    ah.setOnClickListener(v -> MainActivity.openAndroidHome(getContext()));
    as.setOnClickListener(v -> getContext().startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
    home.setOnClickListener(v -> getContext().startActivity(new Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
    actions(a, ah, as, home);
    note("로그: /data/s20pilot/share/log  ·  PC 에서 상태: autostart.sh status");
  }

  private static String readCamMode() {
    try { return new String(Files.readAllBytes(new File("/data/s20pilot/camera.mode").toPath()), StandardCharsets.UTF_8).trim(); }
    catch (Exception e) { return "main"; }
  }

  private static String readMode() {
    try { return new String(Files.readAllBytes(new File("/data/s20pilot/autostart.mode").toPath()), StandardCharsets.UTF_8).trim(); }
    catch (Exception e) { return "manager"; }
  }

  // ---------- rows ----------

  private LinearLayout row(String title, String desc) {
    Context c = getContext();
    LinearLayout box = new LinearLayout(c);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(0, dp(22), 0, dp(22));
    LinearLayout top = new LinearLayout(c);
    top.setOrientation(LinearLayout.HORIZONTAL);
    top.setGravity(Gravity.CENTER_VERTICAL);
    TextView t = text(c, title, 22, Color.WHITE, true);
    top.addView(t, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
    box.addView(top);
    if (desc != null && !desc.isEmpty()) {
      TextView d = text(c, desc, 15, GREY, false);
      d.setPadding(0, dp(8), dp(24), 0);
      box.addView(d);
      box.setTag(d);
    }
    content.addView(box);
    View line = new View(c);
    line.setBackgroundColor(LINE);
    content.addView(line, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1)));
    return box;
  }

  private void actions(LinearLayout row, View... vs) {
    LinearLayout top = (LinearLayout) row.getChildAt(0);
    for (View v : vs) {
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(64));
      lp.leftMargin = dp(10);
      top.addView(v, lp);
    }
  }

  private void textRow(String title, Supplier<String> value) {
    LinearLayout r = row(title, null);
    TextView v = text(getContext(), "", 20, GREY, false);
    v.setMaxWidth(dp(520)); v.setSingleLine(true); v.setEllipsize(TextUtils.TruncateAt.END);
    ((LinearLayout) r.getChildAt(0)).addView(v);
    refreshers.add(() -> v.setText(value.get()));
  }

  private void buttonRow(String title, Supplier<String> desc, String label, boolean needsOnline, Runnable action) {
    LinearLayout r = row(title, " ");
    Button b = button(label, BTN);
    b.setOnClickListener(v -> action.run());
    actions(r, b);
    TextView d = (TextView) r.getTag();
    refreshers.add(() -> { d.setText(desc.get()); b.setEnabled(!needsOnline || online); b.setAlpha(b.isEnabled() ? 1f : 0.4f); });
  }

  private View toggleRow(String key, String title, String desc, boolean restart) {
    LinearLayout r = row(title, desc);
    // an ON/OFF pill: android.widget.Switch draws nothing with the app's legacy Theme.Black
    Button sw = button("", BTN);
    sw.setMinWidth(dp(120));
    sw.setOnClickListener(v -> send("put_bool", key, !vals.optBoolean(key)));
    actions(r, sw);
    refreshers.add(() -> {
      boolean locked = restart && st.optBoolean("engaged");
      boolean on = vals.optBoolean(key);
      sw.setText(on ? "켜짐" : "꺼짐");
      sw.setBackground(round(on ? GREEN : Color.rgb(90, 90, 90), 30));
      sw.setEnabled(online && !locked); sw.setAlpha(sw.isEnabled() ? 1f : 0.4f);
    });
    return r;
  }

  private void choiceRow(String key, String title, String desc, String[] labels) {
    LinearLayout r = row(title, desc);
    Button[] bs = new Button[labels.length];
    for (int i = 0; i < labels.length; i++) {
      final int idx = i;
      bs[i] = button(labels[i], BTN);
      bs[i].setOnClickListener(v -> { send("put_int", key, idx); paint(bs, idx); });
    }
    actions(r, bs);
    refreshers.add(() -> {
      // like the comma UI: only with openpilot longitudinal control once the car is known
      boolean en = online && (st.optString("car").isEmpty() || st.optBoolean("has_long"));
      for (Button b : bs) { b.setEnabled(en); b.setAlpha(en ? 1f : 0.4f); }
      if (!fresh(key)) paint(bs, vals.optInt(key, 1));
    });
  }

  private void paint(Button[] bs, int sel) {
    for (int i = 0; i < bs.length; i++) bs[i].setBackground(round(i == sel ? GREEN : BTN, 16));
  }

  /** Initial Max Speed: 5 km/h (or mph) steps from 40 to 145 km/h, stored in km/h like the comma UI */
  private void speedRow() {
    LinearLayout r = row("초기 최대 속도", "openpilot 을 켤 때의 최대 속도. 이미 더 빨리 달리고 있으면 현재 속도를 씁니다. "
        + "다음 인게이지부터 적용됩니다 (openpilot 종방향 제어 차량).");
    TextView v = text(getContext(), "", 22, Color.WHITE, true);
    v.setGravity(Gravity.CENTER); v.setMinWidth(dp(150));
    Button minus = button("–", BTN), plus = button("+", BTN);
    minus.setOnClickListener(x -> step(-1, v));
    plus.setOnClickListener(x -> step(1, v));
    actions(r, minus, v, plus);
    refreshers.add(() -> {
      boolean en = online;
      minus.setEnabled(en); plus.setEnabled(en);
      v.setText(speedText(vals.optInt("InitialCruiseSpeedKph", 40)));
    });
  }

  private double conv() { return vals.optBoolean("IsMetric") ? 1.0 : 0.621371; }

  private String speedText(int kph) {
    return Math.round(kph * conv()) + (vals.optBoolean("IsMetric") ? " km/h" : " mph");
  }

  private void step(int dir, TextView v) {
    double cv = conv();
    int lo = (int) Math.round(40 * cv), hi = (int) Math.round(145 * cv);
    int cur = (int) Math.round(vals.optInt("InitialCruiseSpeedKph", 40) * cv);
    int idx = Math.round((cur - lo) / 5f) + dir;
    int shown = Math.max(lo, Math.min(hi, lo + idx * 5));
    int kph = (int) Math.max(40, Math.min(145, Math.round(shown / cv)));
    send("put_int", "InitialCruiseSpeedKph", kph);
    v.setText(speedText(kph));
  }

  private void section(String s) {  // a heading between groups of rows
    TextView t = text(getContext(), s, 19, Color.WHITE, true);
    t.setPadding(0, dp(28), 0, dp(4));
    content.addView(t);
  }

  private void note(String s) {
    TextView t = text(getContext(), s, 15, GREY, false);
    t.setPadding(0, dp(20), 0, 0);
    content.addView(t);
  }

  // ---------- helpers ----------

  private Button button(String label, int color) {
    Button b = new Button(getContext());
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
    b.setTextColor(Color.WHITE);
    b.setPadding(dp(26), 0, dp(26), 0);
    b.setBackground(round(color, 16));
    return b;
  }

  private TextView text(Context c, String s, int sp, int color, boolean bold) {
    TextView t = new TextView(c);
    t.setText(s);
    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    t.setTextColor(color);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    return t;
  }

  private static GradientDrawable round(int color, int radiusDp) {
    GradientDrawable g = new GradientDrawable();
    g.setColor(color);
    g.setCornerRadius(radiusDp * 3f);
    return g;
  }

  private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

  private static String or(String s, String d) { return s == null || s.isEmpty() ? d : s; }

  private void toast(String s) { Toast.makeText(getContext(), s, Toast.LENGTH_SHORT).show(); }
}
