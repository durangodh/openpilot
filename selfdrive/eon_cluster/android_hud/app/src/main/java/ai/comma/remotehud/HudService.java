package ai.comma.remotehud;

import android.annotation.SuppressLint;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Picture;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.RadialGradient;
import android.graphics.SweepGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * v0.19 변경점
 *
 *  1. 주행씬을 ModelWorldGL 의 실제 핀홀 원근투영으로 교체 (완전 3D).
 *  2. 프레임 버퍼 재사용 — v0.18 은 매 프레임 1920x462 비트맵을 만들고
 *     거기에 회전 복사본을 하나 더 만들었다(약 3.5MB/프레임, 8fps 면 28MB/s).
 *     이제 462x1920 세로 버퍼 하나만 잡아 두고 캔버스 행렬로 회전한다.
 *  3. Paint / Path / RectF 를 필드로 돌려 써 프레임당 할당을 없앴다.
 *  4. EON UDP 가 끊기면 마지막 상태를 그대로 얼려 두지 않고 화면에 알린다.
 *     (v0.18 은 속도 0 인 채로 굳어 패널이 멈춘 것처럼 보였다)
 *  5. USB halt 처리 정리 + 패널 무응답 감시는 TurzxDisplay v0.19 참고.
 *
 */
public final class HudService extends Service {

    private static volatile HudService activeInstance;
    private HudNaverMusic naverMusic;

    private static final int UDP_PACKET_MAX_BYTES = 65507;

    static final String ACTION_RESCAN_USB = "ai.comma.remotehud.RESCAN_USB";
    static final String ACTION_SELECT_NAV = "ai.comma.remotehud.SELECT_NAV";
    /**
     * 폰 내비 모듈(티맵·네이버·카카오)이 자기 앱 화면이 앞으로 나왔을 때 보낸다(extra "app" 1~3).
     * 엔미러는 S9 기본 화면을 차량에 비추므로, 엔미러 바탕화면에서 내비를 누르면 HUD 앱에 들어가지
     * 않아도 HUD·EON 선택이 그 내비로 바뀌고 이전 내비는 종료된다(2026-10-16 요청).
     */
    static final String ACTION_NAV_FOREGROUND = "ai.comma.remotehud.NAV_FOREGROUND";
    static final String EXTRA_NAV_FOREGROUND_LAUNCHED =
            "ai.comma.remotehud.NAV_FOREGROUND_LAUNCHED";
    static volatile boolean navSelectionSupported;
    private long lastNavRequestAt;
    private String lastNavRequestId = "";
    static final String EXTRA_FROM_BOOT = "ai.comma.remotehud.FROM_BOOT";

    private static final String CHANNEL = "remote_hud";

    private static final int WIDTH = 1920;
    // 12.3인치(1920x720) 전용 논리 화면. 위젯은 예전 462 높이·952 폭 기준
    // 좌표로 그리고 beginElement 가 새 화면으로 옮긴다(글자 크기 그대로).
    private static final int HEIGHT = 720;
    private static final int HEIGHT_123 = 720;
    /** 예전 1920x462 패널 출력 버퍼 높이(12.3인치 전용이 되면서 축소 출력만). */
    private static final int LEGACY_HEIGHT = 462;
    private static final int DESIGN_HEIGHT = 462;
    private static final float EXTRA_HEIGHT = HEIGHT - DESIGN_HEIGHT;
    /** 이 높이 아래에 기준점이 있는 위젯(카드·경고·NOO)은 화면 아래로 내린다. */
    private static final float BOTTOM_ANCHOR_Y = 280f;
    // 위젯 배치 기준(예전 주행패널 952 폭). 실제 주행패널은 6:4 의 1152 폭.
    private static final int DRIVE_RIGHT = 952;
    private static final float DRIVE_CX = 476f;
    private static final int DRIVE_W = 1152;
    private static final float DRIVE_MID = DRIVE_W / 2f;
    private static final float DRIVE_SCALE_X = DRIVE_W / (float) DRIVE_RIGHT;
    /** 자차 접지선(ModelWorldGL.EGO_BASELINE 과 같다). */
    private static final float EGO_Y = 403f + EXTRA_HEIGHT;
    /** 현재 HUD 자차 폭을 유지한다. */
    private static final float EGO_CAR_WIDTH = 94f;
    /** 자차 후미등 아래 방향지시등을 같은 주기로 점멸한다. */
    private static final long TURN_SIGNAL_BLINK_MS = 500L;
    private static final String LEFT_BLINK_START = "hudLeftBlinkStart";
    private static final String RIGHT_BLINK_START = "hudRightBlinkStart";
    /** 원래 HUD 크기를 유지한다. */
    private static final float TURN_LAMP_SCALE = 1.00f;
    // 야간 전조등 불빛: 자차 앞에서 도로 위로 퍼지는 두 줄기(좌/우 램프).
    private static final float HEADLIGHT_REACH = 112f;      // 차 앞에서 위로 뻗는 길이(px)
    private static final float HEADLIGHT_NEAR_HALF = 0.26f; // 램프 위치 폭(차폭 비율)
    private static final float HEADLIGHT_FAR_HALF = 1.15f;  // 끝부분 폭(차폭 비율), 두 줄기가 겹친다
    private static final float HEADLIGHT_SPREAD = 0.22f;    // 끝부분이 바깥으로 벌어지는 정도(차폭 비율)
    private static final BlurMaskFilter HEADLIGHT_BLUR =
            new BlurMaskFilter(14f, BlurMaskFilter.Blur.NORMAL);
    private Bitmap headlightBitmap;               // 렌더 스레드 전용
    private float headlightLeft, headlightTop, headlightCarTop = Float.NaN;
    private static final PorterDuffXfermode HEADLIGHT_BLEND =
            new PorterDuffXfermode(PorterDuff.Mode.SCREEN);
    private static final int MAP_LEFT = DRIVE_W + 8;
    private static final int MAP_RIGHT = 1720;
    private static final int SYSTEM_LEFT = 1728;
    // 네비모드(hudNaviLayout=1): 지도가 왼쪽 0~1536 전체, 주행 화면은 오른쪽 좁은 칸.
    // 게이지·과속카메라는 지금 좌표 그대로 지도 위에, 회전 안내·EON 박스·도착정보는
    // 지금 TBT 자리(MAP_LEFT+2, 폭 342)를 오른쪽 칸으로 삼아 세로로 쌓는다.
    private static final int NAVI_MAP_RIGHT = 1536;
    // 지도와 주행 화면 사이에 검은 8px 띠를 두지 않는다. 지도 오른쪽의 기존
    // smoothstep 페이드와 주행 배경이 같은 바탕색으로 바로 만나 자연스럽게 이어진다.
    private static final int NAVI_DRIVE_LEFT = NAVI_MAP_RIGHT;
    private static final float NAVI_DRIVE_CX = (NAVI_DRIVE_LEFT + WIDTH) / 2f;
    // 오른쪽 칸 = EON 박스 원래 크기(270 폭, 위아래 225~507 이 왼쪽 게이지 위·아래 선과 같다).
    // 위에서부터 GPS·내비 이름 → 회전 안내(1·2행) → EON 박스 → NOO. 도착정보는 칸 왼쪽 아래.
    // 회전 안내·도착정보는 원래 342 폭 그림을 이 폭으로 줄여 그린다.
    private static final float NAVI_COL_W = 270f;
    private static final float NAVI_COL_RIGHT = NAVI_MAP_RIGHT - 20f;
    private static final float NAVI_COL_LEFT = NAVI_COL_RIGHT - NAVI_COL_W;
    private static final float NAVI_GUIDE_SCALE = NAVI_COL_W / 342f;
    private static final float NAVI_BADGE_TOP = 8f;
    /** 네비모드 핸들 상태: 팝업 오른쪽 경계 옆. 바깥 원 위끝(반지름 36 x SIGN_SCALE 0.85)을 팝업 상단선(225)에 맞춘다. */
    private static final float NAVI_WHEEL_X = NAVI_COL_RIGHT + 60f;
    private static final float NAVI_WHEEL_Y = 225f + 36f * 0.85f;
    /** 네비모드 하늘은 지도 공간을 가리지 않도록 낮고 옅게, 경계는 길게 푼다. */
    private static final int NAVI_SKY_HEIGHT = 150;
    private static final int NAVI_SKY_FADE_DEPTH = 80;
    private static final int NAVI_SKY_ALPHA = 165;
    private static final int NAVI_SKY_ALPHA_OVERCAST_NIGHT = 215;
    private static final float NAVI_TBT_TOP = 62f;
    private static final float NAVI_BOX_CX = NAVI_COL_LEFT + NAVI_COL_W / 2f;
    private static final float NAVI_BOX_CY = (225f + 507f) / 2f;
    /**
     * 네비모드 냉각수·총주행거리: 오른쪽 칸 맨 아래. 'C' 글자 왼쪽 끝(원래 약 859)을 칸 왼쪽에
     * 맞추면 총주행거리 오른쪽 끝(원래 1128)도 칸 오른쪽(±1px)에 온다.
     */
    private static final float NAVI_INFO_DX = NAVI_COL_LEFT - 859f;
    /**
     * 네비모드 NOO 상태줄 기준선. 화살표 위끝~상태줄(125 x 0.8 = 100px) 묶음을 EON 박스 아래(507)와
     * 냉각수 줄 위(약 655) 사이 세로 가운데에 둔다(2026-10-16: 박스에 붙어 보였다).
     */
    private static final float NAVI_NOO_Y = (507f + 655f) / 2f + 50f;
    /** 네비모드 교통정보 바(네이버): 오른쪽 칸 바로 왼쪽 세로 띠. 아래끝 = 현재 위치, 위끝 = 목적지. */
    private static final float NAVI_CONGESTION_CX = NAVI_COL_LEFT - 14f;
    private static final float NAVI_CONGESTION_W = 10f;
    private static final float NAVI_CONGESTION_TOP = 62f;
    // 아래끝: 도착정보 바 위끝(INFO_Y 702 - 58x270/340 = 656) 바로 위.
    private static final float NAVI_CONGESTION_BOTTOM = 650f;
    /**
     * 네비모드 accel·steer 게이지(carrot-wip 클러스터 방식): EON 박스 아래 오른쪽 끝에 두 칸.
     * NOO 는 교통정보 바부터 게이지 왼쪽까지의 가운데(2026-10-17 요청).
     */
    private static final float NAVI_GAUGE_W = 40f;
    private static final float NAVI_GAUGE_TOP = 537f;
    private static final float NAVI_GAUGE_BOTTOM = 617f;
    private static final float NAVI_STEER_CX = NAVI_COL_RIGHT - NAVI_GAUGE_W / 2f;
    private static final float NAVI_ACCEL_CX = NAVI_STEER_CX - NAVI_GAUGE_W - 12f;
    private static final float NAVI_NOO_CX =
            (NAVI_CONGESTION_CX + NAVI_ACCEL_CX - NAVI_GAUGE_W / 2f) / 2f;
    /** accel 게이지가 꽉 차는 명령 가속도(m/s²). */
    private static final float NAVI_ACCEL_FULL = 2.5f;
    /** 네비모드 도착정보 바: 교통정보 바 왼쪽에 오른쪽 끝을 두고, 아래끝은 INFO_Y(702). */
    private static final float NAVI_ETA_RIGHT = NAVI_CONGESTION_CX - NAVI_CONGESTION_W / 2f - 10f;
    /** 네비모드: 주행 장면(도로·차)을 위로 올려 맨 아래 이벤트 표시와 자차가 겹치지 않게. */
    private static final float NAVI_WORLD_LIFT = 40f;
    /** 네비모드 이벤트 표시(경고 문구·차량 데이터 대기) 가운데 높이. 자차 아래끝(약 621) 바로 밑. */
    private static final float NAVI_ALERT_CY = 656f;
    /** 네비모드 차로 안내 범위: 게이지 칸 오른쪽 ~ 오른쪽 칸 사이, 그 가운데. */
    private static final float NAVI_LANE_LEFT = 400f;
    private static final float NAVI_LANE_CX = (NAVI_LANE_LEFT + NAVI_COL_LEFT) / 2f;
    /** 네비모드 차로 띠 높이: 도착정보 바(58)의 1.5배. */
    private static final float NAVI_LANE_H = 87f;
    /** 네비모드 차로 띠: 가로 가운데 = 차량 마커(세 앱 모두 지도 가로 가운데), 아래끝 = INFO_Y(702). */
    private static final float NAVI_LANE_MARKER_CX = NAVI_MAP_RIGHT / 2f;
    private static final float NAVI_LANE_BOTTOM = 702f;
    /** 네비모드 양옆 지도 연하게: 왼쪽 게이지 칸 끝, 오른쪽 칸 시작, 경계 번짐 폭, 덮는 진하기. */
    private static final float NAVI_LEFT_FADE_END = 390f;
    private static final float NAVI_RIGHT_FADE_START = NAVI_COL_LEFT - 8f;
    private static final float NAVI_FADE_EDGE = 160f;
    /**
     * 네비모드 비 내리는 효과(날씨 비·뇌우일 때만, 2026-10-18 요청). 오른쪽 주행 칸은 날씨
     * 패널 아래~도로 위 하늘, 지도는 위쪽만. 둘 다 아래로 갈수록 옅어져 사라진다.
     */
    private static final float NAVI_RAIN_DRIVE_TOP = 185f;
    private static final float NAVI_RAIN_DRIVE_BOTTOM = 480f;
    private static final float NAVI_RAIN_MAP_TOP = 0f;
    private static final float NAVI_RAIN_MAP_BOTTOM = 270f;
    private static final int NAVI_RAIN_DRIVE_DROPS = 90;
    private static final int NAVI_RAIN_MAP_DROPS = 110;
    /** 빗줄기가 칸 높이만큼 떨어지는 시간(ms). */
    private static final long NAVI_RAIN_FALL_MS = 1400L;
    private static final float NAVI_RAIN_SLANT = 0.22f;
    /** 네비모드 지도 아래쪽 연하게(순정 계기판처럼): 위에서 이 높이만큼 서서히 진해진다. */
    private static final float NAVI_BOTTOM_FADE_H = 220f;
    // 2026-10-13 실차: 110 은 낮 지도(밝은 회색 위 밝은 회색)에서 거의 티가 안 났다.
    private static final int NAVI_SIDE_FADE_ALPHA = 175;
    private static final int SYSTEM_RIGHT = 1920;

    /**
     * NOO 안내. 화살표·거리·상태줄 모두 깜박이지 않고 고정이며, 상태줄은 안내가
     * 없을 때도 항상 떠 있는다.
     * 과속카메라 아이콘(882, 171)·그 거리표시(y=231) 아래, TPMS 카드(위끝 376)
     * 위의 빈 공간에 세운다. 가로 기준은 TPMS 카드 가운데(865).
     */
    // 바로 아래 TPMS 카드(791~939) 의 가운데 865 에 맞춘다. 과속카메라 아이콘의
    // 882 를 쓰면 안내가 없어 상태줄만 남았을 때 카드보다 오른쪽으로 치우쳐 보인다.
    private static final float NOO_CX = 865f;
    // 위에서부터 화살표(278) → 남은거리(340) → 차선변경 진단(372) 순으로 쌓고,
    // 맨 아래 진단 글자가 TPMS 카드(위끝 376) 바로 위에 닿게 잡는다.
    private static final float NOO_CY = 278f;
    private static final float NOO_ARROW_SCALE = 1.4f;
    private static final float NOO_TEXT_DY = 62f;
    /** 차선변경 진단 문자열. TPMS 카드 바로 위, 깜박이지 않고 계속 떠 있는다. */
    private static final float NOO_LANE_DY = 94f;
    private static final float NOO_LANE_SIZE = 17f;
    private static final float NOO_ICON_H = 62f;
    /** 적용속도 표시는 SET 원(반지름 36) 오른쪽으로 이만큼 띄운다. */
    private static final float APPLY_DX = 52f;
    private static final int APPLY_OCHRE = Color.rgb(214, 168, 60);


    private static final int USB_RESET_AFTER_ERRORS = 3;
    private static final int USB_SLOWDOWN_AFTER_ERRORS = 5;
    /** Only a genuinely stable ten-minute session clears accumulated USB failures. */
    private static final long USB_ERROR_STABLE_RESET_MS = 10 * 60_000L;
    /**
     * 열기·초기화가 연속으로 이만큼 실패하면 포트를 재바인딩(재열거)한다. 패널이 멈추면
     * 같은 연결에서는 초기화가 계속 실패해, 예전 5회는 복구까지 20초 넘게 걸렸다.
     */
    private static final int USB_OPEN_STALL_ATTEMPTS = 2;
    /** 포트 재바인딩 재시도 간격. 너무 자주 하면 재열거만 반복된다. */
    private static final long USB_OPEN_STALL_COOLDOWN_MS = 15000L;
    /** 부팅 직후 Android USB 서비스와 Magisk가 준비될 때까지 첫 검색을 늦춘다. */
    private static final long BOOT_USB_SCAN_DELAY_MS = 5000L;
    /** Treat service creation during the first two uptime minutes as boot recovery. */
    private static final long RECENT_BOOT_UPTIME_MS = 120_000L;
    /** A manual service restart later in the drive only needs a short handoff gap. */
    private static final long USB_RESTART_PREP_DELAY_MS = 350L;
    /** 첫 검은 프레임으로 패널 JPEG 디코더를 깨운 뒤 안내 프레임을 보낸다. */
    private static final long USB_PRIMER_WARMUP_MS = 350L;
    /** 기존 2초 안정화 시간을 유지하면서 두 번째 프레임이 정착할 시간을 준다. */
    private static final long USB_PRIMER_SETTLE_MS = 1650L;
    /** EON 주소를 받기 전 지도 소켓 스레드의 대기 간격. 짧은 구간에만 동작한다. */
    private static final long MAP_ADDRESS_WAIT_MS = 100L;
    /** 지도 TCP 연결이 끊겼을 때의 재시도 간격. */
    private static final long MAP_RETRY_WAIT_MS = 200L;
    /** nMirror가 부팅/화면 재생성 중 첫 방송을 놓쳐도 선택값을 받도록 재전송한다. */
    private static final int NMIRROR_SYNC_ATTEMPTS = 4;
    private static final long NMIRROR_SYNC_RETRY_MS = 500L;
    /** 네이버지도 6.9.1.3은 Android 16에서 경로안내 확인 화면 렌더 중 죽을 수 있다. */
    private static final int NAVER_CRASH_WATCH_ATTEMPTS = 25;
    // 재실행을 반복할수록 안드로이드 자체의 "계속 중단됨" 반복크래시
    // 판정(ANR 다이얼로그)을 유발할 위험이 커진다 — 그 다이얼로그는 화면을
    // 가로막아서 복구 시도 자체를 무력화한다. 1회만 시도하고, 그래도
    // 안 되면 바로 이전 앱으로 되돌린다(재시도를 더 늘리는 것보다 안전).
    private static final int NAVER_MAX_RELAUNCHES = 1;
    // 강제종료 직후 곧바로 재실행하면 죽은 프로세스 정리와 겹쳐 반복크래시
    // 판정에 더 잘 걸린다. 여유를 좀 더 둔다.
    private static final long NAVER_RELAUNCH_DELAY_MS = 1000L;
    /** 자체 nMirror 감시 없이, 우리가 시작한 전환끼리만 겹치지 않게 막는다. */
    private static final AtomicInteger navSwitchGeneration = new AtomicInteger();
    /** displayAwareLaunchCommand 가 실제 사용한 디스플레이 번호를 stdout 에
     * 찍을 때 붙이는 마커 — 이 줄만 파싱해서 캐시(AppPrefs)를 갱신한다. */
    private static final String DISPLAY_ID_ECHO_PREFIX = "REMOTEHUD_DISPLAY:";

    /** EON 텔레메트리가 이보다 오래 끊기면 화면에 표시한다 */
    private static final long EON_STALE_MS = 3000L;
    /** 와이퍼 조작 직후 상태표시 강조 시간. */
    private static final long WIPER_MODE_HIGHLIGHT_MS = 2500L;

    private static volatile boolean serviceRunning;
    private static volatile boolean mapConnected;
    private static volatile boolean usbConnected;
    private static volatile boolean usbError;
    private static volatile float measuredFps;
    private static volatile int lastJpegBytes;
    private static volatile long lastJpegSentElapsed;
    private static volatile long lastRenderElapsed;
    private static volatile long lastEonRxElapsed;
    private static volatile String lastEonAddress = "--";
    private static volatile boolean udpReceiverBound;
    private static volatile long udpRawPacketCount;
    private static volatile int udpLastRawBytes;
    private static volatile long udpLastRawRxElapsed;
    private static volatile String udpReceiverError = "";
    private static volatile String usbStatus = "미연결 · 1CBE:0092 / 1CBE:0123";
    // 재검색 시 장치가 안 보일 때 루트로 읽은 sysfs 진단 문자열 (동작 변경 없음, 표시용)
    private static volatile String usbDiag = "";

    private TurzxDisplays display;
    private Bitmap egoCar;
    private final float[] leadSpriteInfo = new float[3];
    // 채도 0 + 밝기 0.82. 자차 그림을 앞차로 재사용할 때만 적용한다.
    private static final ColorMatrixColorFilter leadTint = buildLeadTint();
    private static final ColorMatrixColorFilter visionLeadTint = buildVisionLeadTint();

    private static ColorMatrixColorFilter buildLeadTint() {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(0f);
        ColorMatrix dim = new ColorMatrix(new float[] {
                0.82f, 0f, 0f, 0f, 0f,
                0f, 0.82f, 0f, 0f, 0f,
                0f, 0f, 0.82f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
        });
        m.postConcat(dim);
        return new ColorMatrixColorFilter(m);
    }

    private static ColorMatrixColorFilter buildVisionLeadTint() {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(0f);
        ColorMatrix cyan = new ColorMatrix(new float[] {
                0.42f, 0f, 0f, 0f, 0f,
                0f, 0.88f, 0f, 0f, 0f,
                0f, 0f, 1.02f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
        });
        m.postConcat(cyan);
        return new ColorMatrixColorFilter(m);
    }
    private Bitmap speedBumpImage;
    /** 회전종류(TURN_*) 별 실제 화살표 그림. 없는 칸은 벡터로 폴백한다. */
    private final Bitmap[] turnImages = new Bitmap[10];
    private Bitmap wheelImage;   // res/drawable-nodpi/hud_wheel.png (없으면 기존 벡터 핸들)
    private Bitmap statusIcons;  // 순정 계기판 스타일: 미등/전조등/안전벨트/문 열림 PNG 스프라이트
    private Thread receiverThread;
    private Thread mapThread;
    private Thread renderThread;
    private volatile Thread bootNavigationThread;
    private volatile Thread bootUsbThread;
    private volatile Thread usbRecoveryThread;
    private volatile DatagramSocket receiverSocket;
    private long lastGpsReportAt;
    private volatile Socket assetSocket;
    // 같은 S9 의 네비 모듈이 지도를 바로 보내는 로컬 경로(127.0.0.1:7213, LocalHudMap).
    // 이 지도가 LOCAL_MAP_FRESH_MS 안에 들어오고 있으면 EON 이 되돌려 주는 지도는 무시한다.
    private static final int LOCAL_MAP_PORT = 7213;
    private static final long LOCAL_MAP_FRESH_MS = 3000L;
    private Thread localMapThread;
    private volatile java.net.ServerSocket localMapServer;
    private volatile long lastLocalMapElapsed = 0L;
    // 네이버 HUD 지도 모듈이 알려 주는 내 차 자리(지도 세로 천분율, 상대 방향 0.1도).
    // 지도 위 내 차 자리, 네비 앱 번호별(1 티맵 CAR3, 2 네이버 CAR2). 앱마다 따로 둬서 뒤에서 도는
    // 다른 네비 모듈의 -1 이 덮어쓰지 않게 한다.
    private final long[] naverCarElapsedByApp = new long[4];
    private final int[] naverCarPlacementByApp = {-1, -1, -1, -1};
    private final int[] naverCarBearingByApp = new int[4];
    private int usbErrorStreak;
    private long lastUsbErrorElapsed;
    private boolean usbReceiverRegistered;
    private android.hardware.display.DisplayManager mirrorDisplays;
    /** Last nMirror capture geometry handled by the boot handoff. */
    private volatile String mirrorDisplaySignature = "";
    private volatile int mirrorCaptureDisplayId = -1;
    /**
     * Do not accept frames produced against the pre-Android-Auto display while
     * nMirror is rebuilding its capture surface.  Without this gate a late
     * dongle connection can leave a correctly shaped JPEG whose contents were
     * rendered at the old phone density, so the HUD map looks hugely zoomed.
     */
    private volatile long mapResumeElapsed;
    private final android.hardware.display.DisplayManager.DisplayListener mirrorDisplayListener =
            new android.hardware.display.DisplayManager.DisplayListener() {
        public void onDisplayAdded(int id) { logDisplayEvent("added", id); mirrorDisplayChanged(id); }
        public void onDisplayChanged(int id) {
            logDisplayEvent("changed", id);
            checkPhoneDensity(id);
            mirrorDisplayChanged(id);
        }
        public void onDisplayRemoved(int id) { logDisplayEvent("removed", id); mirrorDisplayRemoved(id); }
    };

    /**
     * nMirror(무선 미러링)는 별도 화면을 만들지 않고 휴대폰 기본 화면(0번)을 차량 화면
     * 크기로 바꾼다(2026-10-28·29 HUD 로그: 1440x3200@450 -> 800x480@160). 네비가 450dpi 에서
     * 지도를 다 그린 뒤 바뀌면(10-29: 실행 14초 뒤) HUD 지도가 크게 남는다. 실행 직후 바뀌면
     * (10-28: 0.8초 뒤) 정상이다. 늦게 바뀐 경우에만, 화면이 가라앉은 뒤 선택 네비를 한 번
     * 껐다 켜서 새 dpi 로 다시 그리게 한다(다른 네비 골랐다 돌아오는 것과 같은 동작).
     */
    private static volatile long lastNavLaunchElapsed;
    private static final long DPI_RESTART_MIN_AGE_MS = 3000L;
    private static final long DPI_RESTART_SETTLE_MS = 2000L;
    private static final long DPI_RESTART_MIN_GAP_MS = 60000L;
    private int phoneDensityDpi = -1;
    private long lastDpiRestartElapsed = -DPI_RESTART_MIN_GAP_MS;
    private android.os.Handler densityHandler;
    private final Runnable densityRestart = this::restartNavForDensity;

    private void checkPhoneDensity(int id) {
        if (id != android.view.Display.DEFAULT_DISPLAY || mirrorDisplays == null) return;
        android.view.Display display = mirrorDisplays.getDisplay(id);
        if (display == null) return;
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        display.getRealMetrics(metrics);
        int dpi = metrics.densityDpi;
        int previous = phoneDensityDpi;
        phoneDensityDpi = dpi;
        if (previous < 0 || previous == dpi || !running.get()) return;
        // 미러링이 붙거나(dpi 내려감) 끊긴(dpi 올라감) 순간의 온도.
        logTemperature(dpi > previous ? "mirror-end" : "mirror-start");
        if (dpi < previous) scheduleMirrorStartNavCheck();
        long launchAge = SystemClock.elapsedRealtime() - lastNavLaunchElapsed;
        // 미러링이 끊겨 dpi 가 다시 커질 때(시동 끔 등)는 네비를 건드리지 않는다.
        if (lastNavLaunchElapsed == 0L || launchAge < DPI_RESTART_MIN_AGE_MS || dpi > previous) {
            HudDiagnostics.log("nav-dpi " + previous + "->" + dpi + " launch-age=" + launchAge + " keep");
            if (densityHandler != null) densityHandler.removeCallbacks(densityRestart);
            return;
        }
        if (densityHandler == null) densityHandler = new android.os.Handler(getMainLooper());
        densityHandler.removeCallbacks(densityRestart);
        densityHandler.postDelayed(densityRestart, DPI_RESTART_SETTLE_MS);
        HudDiagnostics.log("nav-dpi " + previous + "->" + dpi + " launch-age=" + launchAge + " restart-pending");
    }

    /**
     * 부팅 뒤 미러링이 붙은 직후, 선택한 네비가 화면 앞에 있는지 다시 본다(2026-12-04).
     *
     * 12-04 06:35 부팅: 티맵을 부팅 때 띄웠고(30초) 앞에 있는 것까지 확인했는데, 15초 뒤 미러링이
     * 붙으며 기본 화면이 1440x3200@450 -> 800x480@160 으로 바뀌자 인트로 화면에 있던 티맵
     * 프로세스가 죽고 화면 없이 다시 떠서 바탕화면만 남았다. 다시 띄우던 경로 둘은 모두 돌지 않았다:
     * nMirror 캡처 화면 이름으로 찾는 재동기화는 새 nMirrorOS 에서 그 화면이 보이지 않아
     * ("display-added id=2 gone") 불리지 않고, dpi 재시작은 HudService 가 직접 띄운 기록이 없어
     * ("launch-age" = 부팅 뒤 경과 시간) keep 으로 끝났다. 네이버는 이 화면 변경을 스스로 넘긴다.
     *
     * 앞에 있으면 아무것도 하지 않는다. 주행 중 다시 연결될 때 사용자가 일부러 바탕화면에 둔 것을
     * 건드리지 않도록 부팅 뒤 5분 안에서만 한다.
     */
    private static final long MIRROR_NAV_CHECK_WINDOW_MS = 300_000L;
    private static final long[] MIRROR_NAV_CHECK_AT_MS = {3000L, 10000L};
    private final AtomicBoolean mirrorNavCheckRunning = new AtomicBoolean(false);

    private void scheduleMirrorStartNavCheck() {
        if (SystemClock.elapsedRealtime() > MIRROR_NAV_CHECK_WINDOW_MS) return;
        if (!mirrorNavCheckRunning.compareAndSet(false, true)) return;
        final Context context = this;
        new Thread(() -> {
            try {
                long waited = 0L;
                for (long at : MIRROR_NAV_CHECK_AT_MS) {
                    SystemClock.sleep(at - waited);
                    waited = at;
                    if (!running.get()) return;
                    int selected = AppPrefs.getNavApp(context);
                    if (selected == 0) return;
                    if (isNavAppForegroundOnMirror(context, selected)) continue;
                    HudDiagnostics.log("nav-relaunch app=" + selected
                            + " reason=not-foreground-after-mirror-start");
                    mapResumeElapsed = SystemClock.elapsedRealtime() + 3000L;
                    if (launchNavAppOnMirrorDisplay(context, selected)) {
                        synchronizeNMirrorSelection(context, selected);
                    }
                    mapResumeElapsed = SystemClock.elapsedRealtime() + 500L;
                }
            } finally {
                mirrorNavCheckRunning.set(false);
            }
        }, "hud-mirror-nav-check").start();
    }

    private void restartNavForDensity() {
        long now = SystemClock.elapsedRealtime();
        final int selected = AppPrefs.getNavApp(this);
        if (!running.get() || selected == 0 || now - lastDpiRestartElapsed < DPI_RESTART_MIN_GAP_MS) return;
        lastDpiRestartElapsed = now;
        final Context context = this;
        new Thread(() -> {
            HudDiagnostics.log("nav-restart app=" + selected + " reason=dpi " + phoneDensityDpi);
            mapResumeElapsed = SystemClock.elapsedRealtime() + 3000L;
            clearNavigationAssets(false);
            stopNavApp(selected);
            SystemClock.sleep(500L);
            launchNavAppOnMirrorDisplay(context, selected);
            synchronizeNMirrorSelection(context, selected);
            mapResumeElapsed = SystemClock.elapsedRealtime() + 500L;
        }, "hud-nav-dpi-restart").start();
    }

    /** Last logged description per display id; repeats of the same state are not logged. */
    private final java.util.Map<Integer, String> displayLogState = new java.util.HashMap<>();

    /**
     * Diagnostics only: every display add/change/remove with its name and geometry,
     * plus this app's own density, so a late wireless mirroring connection that
     * enlarges the HUD map can be matched to what actually changed.
     */
    private synchronized void logDisplayEvent(String kind, int id) {
        String desc = "gone";
        android.view.Display display = mirrorDisplays == null ? null : mirrorDisplays.getDisplay(id);
        if (display != null) {
            android.view.Display.Mode mode = display.getMode();
            android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            display.getRealMetrics(metrics);
            desc = "name=\"" + display.getName() + "\" phys=" + mode.getPhysicalWidth() + "x"
                    + mode.getPhysicalHeight() + " logical=" + metrics.widthPixels + "x"
                    + metrics.heightPixels + "@" + metrics.densityDpi + " r" + display.getRotation()
                    + " flags=0x" + Integer.toHexString(display.getFlags()) + " state=" + display.getState();
        }
        if (desc.equals(displayLogState.get(id)) && !"removed".equals(kind)) return;
        displayLogState.put(id, desc);
        HudDiagnostics.log("display-" + kind + " id=" + id + " " + desc
                + " app-dpi=" + getResources().getDisplayMetrics().densityDpi);
    }

    private synchronized void mirrorDisplayRemoved(int id) {
        if (id != mirrorCaptureDisplayId) return;
        mirrorCaptureDisplayId = -1;
        mirrorDisplaySignature = "";
        HudDiagnostics.log("mirror-display removed=" + id);
    }

    private synchronized void mirrorDisplayChanged(int id) {
        if (!running.get() || mirrorDisplays == null) return;
        // nMirror creates a capture display after its display-0 transition.
        // Retry then, even when the vehicle connects long after the boot window.
        // DisplayListener can report the same change repeatedly, so only rebind
        // when the capture display identity or physical geometry really changed.
        for (android.view.Display candidate : mirrorDisplays.getDisplays()) {
            if (candidate.getName().startsWith("nMirror")) {
                android.view.Display.Mode mode = candidate.getMode();
                android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
                candidate.getRealMetrics(metrics);
                String signature = candidate.getDisplayId() + ":"
                        + mode.getPhysicalWidth() + "x" + mode.getPhysicalHeight()
                        + ":logical=" + metrics.widthPixels + "x" + metrics.heightPixels
                        + "@" + metrics.densityDpi
                        + ":r" + candidate.getRotation();
                if (signature.equals(mirrorDisplaySignature)) return;
                mirrorDisplaySignature = signature;
                mirrorCaptureDisplayId = candidate.getDisplayId();
                HudDiagnostics.log("mirror-display event=" + id + " geometry=" + signature
                        + " nav-target=0");
                // The selected navigation may already be foreground because it
                // was launched before Android Auto connected.  Make the boot
                // worker run once more for the newly created capture geometry.
                bootNavigationReady.set(false);
                bootNavigationRebindRequested.set(true);
                bootNavigationResyncPending.set(true);
                mapResumeElapsed = SystemClock.elapsedRealtime() + 3000L;
                clearNavigationAssets(false);
                scheduleBootNavigationSync();
                return;
            }
        }
    }
    private PowerManager.WakeLock wakeLock;
    private volatile boolean workersStarted;
    private long frameIntervalMs = 125L;
    private volatile long mapFrameIntervalMs = 200L;
    private long lastMapAcceptedElapsed = 0L;
    // 네비 전환·안내 종료 때 지도가 뚝 끊기지 않게: 사라지는 지도는 MAP_FADE_MS 동안
    // 검게 어두워지고, 새 지도는 첫 프레임부터 MAP_FADE_MS 동안 밝아진다.
    // 아래 세 값은 assetLock 안에서만 읽고 쓴다.
    private static final long MAP_FADE_MS = 300L;
    private Bitmap fadingMap;
    private long fadingMapSince;
    private long mapShownSince;
    private final MapThemePolicy mapThemePolicy = new MapThemePolicy();
    // 야간 테마에서 지도 영역에 덮는 남청색 마스크 알파.
    // DAY: 밤인데 주간(흰) 지도가 들어올 때 / NIGHT: 지도 자체가 야간 지도일 때.
    private static final int DAY_MAP_MASK_ALPHA = 155;
    private static final int NIGHT_MAP_MASK_ALPHA = 40;
    // 주/야 전환(터널 등) 부드럽게: 마스크 알파 변화 속도, 화면 크로스페이드 시간,
    // 패널 백라이트: 원하는 밝기가 BRIGHTNESS_SETTLE_MS 동안 그대로일 때만 한 번에 바꾼다.
    // 예전에는 0.1초마다 단계적으로(65→35 에 8번 안팎) 밝기 명령을 프레임 사이에 끼워
    // 보냈다. 터널을 드나들 때마다 그게 반복되면 패널이 응답을 멈춰, HUD 가 멈췄다가
    // "연결중..."(USB 재초기화) 후 다시 나오는 증상이 반복됐다. 화면 자체의 주/야
    // 전환은 THEME_FADE_MS 크로스페이드가 부드럽게 해 준다.
    private static final float MAP_MASK_FADE_PER_SEC = 160f;
    private static final long THEME_FADE_MS = 800L;
    private static final long BRIGHTNESS_SETTLE_MS = 1500L;
    private static final long BRIGHTNESS_CMD_GAP_MS = 1000L;
    private float mapMaskAlphaNow = 0f;
    private long mapMaskElapsed = 0L;
    private Bitmap themeFadeFrame;
    private Canvas themeFadeCanvas;
    private final Paint themeFadePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private long themeFadeStartElapsed = 0L;
    private int lastRenderedDark = -1;
    private long lastBrightnessStepElapsed = 0L;
    private int pendingBrightness = -1;
    private long pendingBrightnessSince = 0L;
    private final int[] mapThemePixels = new int[16 * 12];
    private long lastThemeSampleElapsed = 0L;
    private long lastThemeMapElapsed = 0L;
    private int configuredFps = 8;
    private int jpegQuality = 55;
    // S20 도 90KB 로 되돌렸다: 70KB·최저 화질(q30)에서도 61~70KB 프레임에서 같은 간격(4~10분)으로
    // "일괄 쓰기 실패 0/…" 가 났다(2026-10-23 b474 로그). 크기는 원인이 아니었다.
    private static final int USB_JPEG_LIMIT = 90_000;
    private static final int S20_USB_JPEG_LIMIT = USB_JPEG_LIMIT;
    private static final int USB_JPEG_RAISE_BELOW = 75_000;
    private static final int S20_USB_JPEG_RAISE_BELOW = USB_JPEG_RAISE_BELOW;
    private static final int USB_JPEG_MIN_QUALITY = 30;
    private int usbQualityCap = 95;
    private long usbQualityRaiseElapsed;
    private long usbQualityLogElapsed;
    private final int[] recentJpegSizes = new int[6];
    private int recentJpegCount;
    // 최근 패널 프레임 기록(인코딩 시작 시각·인코딩/쓰기 시간·바이트). 쓰기 실패 때
    // 직전 USB_TRACE_WINDOW_MS 를 요약해 남긴다(2026-10-26: 네이버에서만 약 10분마다
    // "일괄 쓰기 실패 0/…", 배선 교체 후에도 같음 → 직전 부하·간격을 보려고).
    private static final int USB_TRACE_SIZE = 96;
    private static final long USB_TRACE_WINDOW_MS = 5000L;
    private final long[] usbTraceStart = new long[USB_TRACE_SIZE];
    private final int[] usbTraceEncMs = new int[USB_TRACE_SIZE];
    private final int[] usbTraceWriteMs = new int[USB_TRACE_SIZE];
    private final int[] usbTraceBytes = new int[USB_TRACE_SIZE];
    private final int[] usbTraceAckMs = new int[USB_TRACE_SIZE];
    private int usbTraceCount;
    private long usbFailEncStart, usbFailWriteStart;
    private int appliedBrightness = -1;
    private int configuredDayBrightness = 65;
    private int configuredNightBrightness = 35;
    private int configuredTheme = 0;
    private int configuredLanguage = 0;
    private int configuredRadarInfo = 4;
    private int configuredScreenMode = 1;
    /** EON 박스 자리: 1 HUD 정보, 2 주행요약(EonClusterHudInfoBox). */
    private int configuredInfoBox = 1;
    /** 도로변 건물 표시 여부 (장식이므로 끌 수 있다) */
    /** BSD 표시 방식 1: 막대만 / 2: 옅은 면 / 3: 진한 면 */
    /** 차량 표현 1: 사진 스프라이트 / 2: 3D 박스 */
    /** 이번 프레임의 테마 (매 프레임 render() 에서 갱신) */
    private boolean frameDark = false;
    /** 왼쪽 위 표시등을 검은 박스 위에 그리는 동안: 낮에도 밝은 글자. */
    private boolean lightsOnBadge = false;
    private WeatherService weather;
    /** 상단 밴드에 하늘을 깐 동안만 true. 이때 글자색을 하늘 밝기에 맞춘다. */
    private boolean skyBand = false;
    private boolean skyLightInk = false;
    /** 1: 주행·지도·시스템 / 2: 실시간 디버그 / 3: S9 리모트 */
    private int configuredOutputMode = 1;
    /** 패킷 hudTmapIcon. 티맵 회전 아이콘을 쓸지(1) 앱 내장 화살표를 쓸지(0). */
    private volatile boolean tmapIconEnabled = false;
    /** 패킷 hudJunction. 0: 끔 / 1: 분기 실사 / 2: 실사 + 도착정보 바. */
    private volatile int junctionMode = 2;
    /** 화면 구성 1: 주행·티맵·시스템, 2: 주행·티맵만 */
    private int configuredLayoutMode = 1;
    /** EON 이 정한 실제 배치: true 면 네비모드(지도 8 : 주행 2). */
    private volatile boolean naviLayout;
    private boolean configuredNaviLayout;
    /** EON 선택 내비: 1=티맵, 2=네이버지도. */
    private volatile int configuredNavApp = 0;
    /** 같은 내비 경로 스냅샷이 반복되어도 도착시각이 뒤로 밀리지 않게 유지한다. */
    private final NavigationEtaClock navigationEtaClock = new NavigationEtaClock();
    /** 출력 대상 1: 외부 USB HUD, 2: S9 화면, 3: 동시 출력 */

    // 회전 카운트다운 (carrot-wip leftSec 방식: 단조감소)
    /** 직전 프레임 남은초. 거리 튐으로 카운트가 역행하지 않게 상한으로 쓴다. */
    private int countdownLastSec = 100;
    /** 0 초를 처음 만난 시각. 잠깐 보여준 뒤 닫는다. */
    private long countdownZeroAtMs = 0L;

    // 와이퍼 상태표시. MIST 는 짧은 펄스라 레버를 놓은 뒤에도 잠시 유지한다.
    private int lastRawWiperMode = -1;
    private int heldWiperMode = 0;
    private long wiperModeChangedElapsed = 0L;

    // S9 자체 상태 (출력모드 3)
    private long lastReconnectElapsed = 0L;
    private long cpuLastTotal = 0L;
    private long cpuLastIdle = 0L;
    private long cpuLastSampleElapsed = 0L;
    private volatile float s9CpuPercent = -1f;
    private volatile float s9TempC = -1f;
    private volatile long s9CpuSampleElapsed = 0L;
    private volatile long s9TempSampleElapsed = 0L;

    private static float freshStat(float value, long sampledAt, long now) {
        return sampledAt > 0L && now >= sampledAt && now - sampledAt < 9000L ? value : -1f;
    }
    /** 부팅 직후 Magisk가 아직 준비되지 않았을 때의 다음 재시도 시각. */
    private volatile long nextSuStatsRetryElapsed = 0L;
    private Thread statsThread;
    private Thread logUploadThread;
    private int configuredOrientation = 0;
    private boolean configuredMirror = false;

    private long tripStartElapsed = 0L;
    private long tripLastElapsed = 0L;
    private double tripDistanceKm = 0.0d;
    /** 건물이 뒤로 흘러가도록 하기 위한 누적 주행거리(m) */

    // 렌더 재사용 자원 (렌더 스레드 전용)
    private final Matrix wheelMatrix = new Matrix();
    private ColorMatrixColorFilter wheelGray;
    private Bitmap outFrame;
    private Canvas outCanvas;
    private Bitmap outFrame123;
    private Canvas outCanvas123;
    private Bitmap phoneFrame;
    private final Rect usbLogicalFrameBounds = new Rect(0, 0, WIDTH, LEGACY_HEIGHT);
    private final Rect usb123LogicalFrameBounds = new Rect(0, 0, WIDTH, HEIGHT_123);
    private Canvas phoneCanvas;
    /** Written by USB recovery workers and consumed by the render thread. */
    private volatile boolean usbNeedsPrimeFrame = true;
    private final Object phoneFrameLock = new Object();
    private final Paint phonePreviewPaint = new Paint(
            Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    /** 부팅 재연결 스레드에서도 갱신하므로 volatile 이어야 한다. */
    private volatile long nextUsbAttemptElapsed;
    private long nextOpenStallRecoverElapsed;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.text.TextPaint musicTextPaint = new android.text.TextPaint();
    private final Matrix outMatrix = new Matrix();
    // 기어 팝업(EON NvgWindow::ctTextAnimStart/drawTextAnim 과 같은 동작).
    private final Matrix gearBoxMatrix = new Matrix();
    private final float[] gearBoxPoint = new float[2];
    private String gearLast = "";
    private String gearAnimText = "";
    private long gearAnimStart = 0L;
    private float gearAnimX, gearAnimY, gearAnimSize;
    private final RectF scratchRect = new RectF();
    private final Rect scratchIRect = new Rect();
    private final Path scratchPath = new Path();
    /** 문 열림 PNG: 흰 차체만 주간 배경용 진회색으로 바꾸고 빨간 문은 보존한다. */
    private final ColorMatrixColorFilter dayDoorFilter = new ColorMatrixColorFilter(
            new ColorMatrix(new float[] {
                    1f, -0.398f, -0.398f, 0f, 0f,
                    0f, 0.231f, 0f, 0f, 0f,
                    0f, 0f, 0.259f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
            }));
    /** Lazy-created on the render thread. */
    private ModelWorldGL modelWorldGl;
    private final ByteArrayOutputStream jpegOut = new ByteArrayOutputStream(180000);
    private final ByteArrayOutputStream jpegOut123 = new ByteArrayOutputStream(260000);

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean bootNavigationSyncRunning = new AtomicBoolean(false);
    /** True only when nMirror's actual capture geometry requires a source rebind. */
    private final AtomicBoolean bootNavigationRebindRequested = new AtomicBoolean(false);
    /** A display change that arrived while the boot handoff worker was busy. */
    private final AtomicBoolean bootNavigationResyncPending = new AtomicBoolean(false);
    /**
     * Latches after the boot-selected navigation has appeared once. From that
     * point a missing foreground Activity is a user action (Back/Home), not a
     * failed boot launch. Only a real nMirror capture-geometry change may clear
     * this latch and rebind the already-selected navigation.
     */
    private final AtomicBoolean bootNavigationReady = new AtomicBoolean(false);
    /** Serializes the transition from live USB output into session preparation. */
    private final Object usbSessionGate = new Object();
    private final AtomicBoolean bootUsbHostRecoveryRunning = new AtomicBoolean(false);
    private final AtomicBoolean usbPortResetRunning = new AtomicBoolean(false);
    /** Prevent BOOT_COMPLETED and QUICKBOOT_POWERON from resetting the panel twice. */
    private final AtomicBoolean bootUsbPreparationDone = new AtomicBoolean(false);
    private final AtomicReference<JSONObject> state = new AtomicReference<>(new JSONObject());
    private final AtomicReference<Bitmap> mapFrame = new AtomicReference<>();
    private final AtomicReference<Bitmap> tbtCurrentFrame = new AtomicReference<>();
    private final AtomicReference<Bitmap> tbtNextFrame = new AtomicReference<>();
    /** 티맵이 그린 현재 회전 아이콘(tbt_current_compact). 없으면 내장 그림/벡터. */
    private final AtomicReference<Bitmap> tbtCompactFrame = new AtomicReference<>();
    /** 티맵 분기 실사 이미지(crossroad_expanded). 안내가 끝나면 EON 이 파일을 지운다. */
    private final AtomicReference<Bitmap> crossroadFrame = new AtomicReference<>();
    private final AtomicReference<Bitmap> laneFrame = new AtomicReference<>();
    /** Native TMAP/NAVER live traffic-light and remaining-time overlay. */
    private final AtomicReference<Bitmap> trafficSignalFrame = new AtomicReference<>();
    /** Latest compressed road preview; inference takes only the newest frame. */
    private final AtomicReference<InetAddress> eonAddress = new AtomicReference<>();
    // EON 이 텔레메트리를 보내는 소켓 포트. 음성 비서 설정 요청(HUDPRM1)을 여기로 보낸다.
    private volatile int lastEonPort;
    private volatile VoiceAssistant voice;

    static boolean pressVoiceButton() {
        HudService service = activeInstance;
        VoiceAssistant assistant = service == null ? null : service.voice;
        if (!serviceRunning || assistant == null) return false;
        assistant.onButton();
        return true;
    }
    private final Object assetLock = new Object();

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            UsbDevice device = (UsbDevice) intent.getParcelableExtra("device");
            if (!TurzxDisplay.isTarget(device)) {
                return;
            }
            String action = intent.getAction();
            if ("android.hardware.usb.action.USB_DEVICE_DETACHED".equals(action)) {
                if (display != null) {
                    display.reset();
                }
                usbStatus = "분리됨 · 재연결 대기";
                usbConnected = false;
                usbError = false;
            } else if ("android.hardware.usb.action.USB_DEVICE_ATTACHED".equals(action)) {
                requestUsbRescan();
            }
        }
    };

    // ── 상태 스냅샷 (MainActivity 표시용) ──────────────────────────────────

    public static final class StatusSnapshot {
        final boolean running;
        final boolean eonConnected;
        final String eonAddress;
        final boolean udpReceiverBound;
        final boolean udpRawPacketRecent;
        final long udpRawPacketCount;
        final int udpLastRawBytes;
        final String udpReceiverError;
        final boolean mapConnected;
        final String usbStatus;
        final boolean usbConnected;
        final boolean usbError;
        final float fps;
        final int lastJpegBytes;

        StatusSnapshot(boolean running, boolean eonConnected, String eonAddress,
                       boolean udpReceiverBound, boolean udpRawPacketRecent,
                       long udpRawPacketCount, int udpLastRawBytes, String udpReceiverError,
                       boolean mapConnected, String usbStatus, boolean usbConnected,
                       boolean usbError, float fps, int lastJpegBytes) {
            this.running = running;
            this.eonConnected = eonConnected;
            this.eonAddress = eonAddress;
            this.udpReceiverBound = udpReceiverBound;
            this.udpRawPacketRecent = udpRawPacketRecent;
            this.udpRawPacketCount = udpRawPacketCount;
            this.udpLastRawBytes = udpLastRawBytes;
            this.udpReceiverError = udpReceiverError;
            this.mapConnected = mapConnected;
            this.usbStatus = usbStatus;
            this.usbConnected = usbConnected;
            this.usbError = usbError;
            this.fps = fps;
            this.lastJpegBytes = lastJpegBytes;
        }
    }

    public static StatusSnapshot getStatusSnapshot() {
        long now = SystemClock.elapsedRealtime();
        boolean eonOk = serviceRunning && lastEonRxElapsed > 0 && now - lastEonRxElapsed < 2000;
        boolean rawPacketRecent = serviceRunning && udpLastRawRxElapsed > 0
                && now - udpLastRawRxElapsed < 2000;
        boolean fpsOk = serviceRunning && lastRenderElapsed > 0 && now - lastRenderElapsed < 2000;
        boolean jpegOk = serviceRunning && lastJpegSentElapsed > 0 && now - lastJpegSentElapsed < 2000;
        return new StatusSnapshot(serviceRunning, eonOk, lastEonAddress,
                serviceRunning && udpReceiverBound, rawPacketRecent,
                udpRawPacketCount, udpLastRawBytes, udpReceiverError,
                serviceRunning && mapConnected, usbStatus,
                serviceRunning && usbConnected, usbError,
                fpsOk ? measuredFps : 0.0f, jpegOk ? lastJpegBytes : 0);
    }

    private GpsSourceMonitor gpsSourceMonitor;
    private GpsSourceIcons gpsSourceIcons;

    static String gpsSourceLabel() {
        HudService instance = activeInstance;
        return instance == null || instance.gpsSourceMonitor == null
                ? "GPS 서비스 대기" : instance.gpsSourceMonitor.label();
    }

    // ── 라이프사이클 ──────────────────────────────────────────────────────

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override
    public void onCreate() {
        super.onCreate();
        HudDiagnostics.init(this);
        GpsSourcePolicy.phoneName = PHONE_NAME;
        gpsSourceMonitor = new GpsSourceMonitor(this);
        gpsSourceMonitor.start();
        gpsSourceIcons = new GpsSourceIcons(getResources());
        mirrorDisplays = (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
        if (mirrorDisplays != null) {
            mirrorDisplays.registerDisplayListener(mirrorDisplayListener,
                    new android.os.Handler(getMainLooper()));
            for (android.view.Display display : mirrorDisplays.getDisplays()) {
                logDisplayEvent("present", display.getDisplayId());
            }
            checkPhoneDensity(android.view.Display.DEFAULT_DISPLAY);
        }
        activeInstance = this;
        AppPrefs.removeLegacyStaticMapSettings(this);
        // AI 비서의 내비 검색용 접근성 서비스.
        new Thread(() -> NavVoiceService.ensureEnabled(this), "hud-nav-voice-enable").start();
        final VoiceAssistant assistantInit = new VoiceAssistant(this, data -> {
            DatagramSocket socket = receiverSocket;
            InetAddress address = eonAddress.get();
            int port = lastEonPort;
            if (socket == null || address == null || port <= 0) return false;
            try {
                socket.send(new DatagramPacket(data, data.length, address, port));
                return true;
            } catch (Exception e) {
                return false;
            }
        });
        assistantInit.gapReader = () -> {
            JSONObject current = state.get();
            return current == null ? 0 : current.optInt("gap", 0);
        };
        assistantInit.packetReader = state::get;
        assistantInit.packetAgeMs = () -> {
            long last = lastEonRxElapsed;
            return last == 0L ? Long.MAX_VALUE : SystemClock.elapsedRealtime() - last;
        };
        voice = assistantInit;
        weather = new WeatherService(this);
        // EON 이 붙기 전 첫 프레임부터 올바른 방향으로 그리기 위해 마지막 값을 복원한다.
        configuredOrientation = AppPrefs.getOrientation(this);
        configuredMirror = AppPrefs.isMirror(this);
        configuredNaviLayout = AppPrefs.isNaviLayout(this);
        // 부팅 시 BootReceiver 가 이미 이 값으로 내비를 띄웠으므로, EON 이 같은 값을
        // 보내오면 다시 띄우지 않는다(0 이면 서비스 시작마다 재실행됐음).
        configuredNavApp = AppPrefs.getNavApp(this);
        egoCar = BitmapFactory.decodeResource(getResources(), R.drawable.hud_ego_car);
        // 핸들 이미지는 선택 사항이라 R.drawable 을 직접 참조하지 않는다.
        // 파일이 없어도 빌드가 깨지지 않고, 있으면 자동으로 벡터 대신 쓰인다.
        int wheelId = getResources().getIdentifier("hud_wheel", "drawable", getPackageName());
        wheelImage = wheelId == 0 ? null : BitmapFactory.decodeResource(getResources(), wheelId);
        statusIcons = decodeUnscaled("hud_status_icons");
        // 과속방지턱 표지판은 EON assets/images/speed_bump.png 와 같은 그림을
        // drawable-nodpi 에 넣어 쓴다. 없으면 아래 벡터 폴백으로 그린다.
        int bumpId = getResources().getIdentifier("hud_speed_bump", "drawable", getPackageName());
        if (bumpId != 0) {
            BitmapFactory.Options bumpOpts = new BitmapFactory.Options();
            bumpOpts.inScaled = false;
            speedBumpImage = BitmapFactory.decodeResource(getResources(), bumpId, bumpOpts);
        }
        // NOO 방향표시용 화살표 그림 10종. 좌·우회전은 EON assets 원본이고 나머지는
        // 같은 두께(획/상자 = 24%)로 맞춰 그린 것이다. 파일이 없으면 벡터로 폴백한다.
        turnImages[TURN_STRAIGHT] = decodeUnscaled("hud_turn_s");
        turnImages[TURN_LEFT] = decodeUnscaled("hud_turn_l");
        turnImages[TURN_RIGHT] = decodeUnscaled("hud_turn_r");
        turnImages[TURN_STRAIGHT_LEFT] = decodeUnscaled("hud_turn_sl");
        turnImages[TURN_STRAIGHT_RIGHT] = decodeUnscaled("hud_turn_sr");
        turnImages[TURN_LEFT_RIGHT] = decodeUnscaled("hud_turn_lr");
        turnImages[TURN_UTURN] = decodeUnscaled("hud_turn_u");
        turnImages[TURN_SLIGHT_LEFT] = decodeUnscaled("hud_turn_gl");
        turnImages[TURN_SLIGHT_RIGHT] = decodeUnscaled("hud_turn_gr");
        turnImages[TURN_ARRIVE] = decodeUnscaled("hud_turn_arrive");
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "EON Remote HUD",
                NotificationManager.IMPORTANCE_LOW));
        Notification.Builder builder = new Notification.Builder(this, CHANNEL);
        startForeground(72, builder
                .setContentTitle("EON Remote HUD")
                .setContentText("상태 화면을 열려면 누르세요")
                .setSmallIcon(android.R.drawable.ic_menu_directions)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build());

        IntentFilter filter = new IntentFilter();
        filter.addAction("android.hardware.usb.action.USB_DEVICE_ATTACHED");
        filter.addAction("android.hardware.usb.action.USB_DEVICE_DETACHED");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, filter);
        }
        usbReceiverRegistered = true;
        IntentFilter navFilter = new IntentFilter(ACTION_NAV_FOREGROUND);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(navForegroundReceiver, navFilter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(navForegroundReceiver, navFilter);
        }
        navForegroundReceiverRegistered = true;
        naverMusic = new HudNaverMusic(this);
        naverMusic.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        boolean fromBoot = intent != null && intent.getBooleanExtra(EXTRA_FROM_BOOT, false);
        if (intent != null && ACTION_SELECT_NAV.equals(intent.getAction())) {
            final boolean foregroundLaunched = intent.getBooleanExtra(
                    EXTRA_NAV_FOREGROUND_LAUNCHED, false);
            new Thread(() -> {
                synchronized (AppPrefs.class) {
                    applyNavigationSelection(AppPrefs.getNavApp(this), true,
                            foregroundLaunched);
                }
            }, "hud-select-nav").start();
        }
        if (intent != null && ACTION_RESCAN_USB.equals(intent.getAction()) && running.get()) {
            requestUsbRescan();
            return START_STICKY;
        }
        if (running.get()) {
            if (fromBoot) {
                scheduleBootNavigationSync();
                scheduleBootUsbHostRecovery();
            }
            return START_STICKY;
        }
        running.set(true);
        serviceRunning = true;
        mapConnected = false;
        usbConnected = false;
        usbError = false;
        measuredFps = 0.0f;
        lastJpegBytes = 0;
        lastRenderElapsed = 0L;
        udpReceiverBound = false;
        udpRawPacketCount = 0L;
        udpLastRawBytes = 0;
        udpLastRawRxElapsed = 0L;
        udpReceiverError = "";
        acquireWakeLock();

        // Start boot-only navigation work after running becomes true. Its retry
        // loop uses that flag as its service-lifetime guard.
        if (fromBoot) {
            scheduleBootNavigationSync();
        }

        // EON/TMAP 수신과 화면 렌더는 바로 시작하고, 부팅 경로의 루트 USB
        // 자동 등록만 5초 늦춘다.
        if (fromBoot) {
            nextUsbAttemptElapsed = SystemClock.elapsedRealtime() + BOOT_USB_SCAN_DELAY_MS;
            usbStatus = "부팅 완료 · 외부 HUD 자동 연결 대기";
        }
        // Prepare every fresh service process, not only starts which retained
        // EXTRA_FROM_BOOT. Android can recreate a START_STICKY service with a
        // null Intent, and some vendor ROMs deliver the boot broadcast late. In
        // both cases the powered TURZX panel can still hold the previous narrow
        // display session. The preparation guard is set synchronously before
        // startWorkers(), so no frame can escape through that startup gap.
        scheduleBootUsbHostRecovery();
        startWorkers();
        return START_STICKY;
    }

    private void startWorkers() {
        if (!running.get() || workersStarted) {
            return;
        }
        workersStarted = true;
        if (nextUsbAttemptElapsed <= SystemClock.elapsedRealtime()) {
            usbStatus = "휴대폰 HUD 실행 · 외부 USB 검색 중";
        }
        display = new TurzxDisplays(this);

        receiverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                receiveLoop();
            }
        }, "hud-telemetry");
        mapThread = new Thread(new Runnable() {
            @Override
            public void run() {
                mapLoop();
            }
        }, "hud-tmap");
        renderThread = new Thread(new Runnable() {
            @Override
            public void run() {
                renderLoop();
            }
        }, "hud-render");
        statsThread = new Thread(new Runnable() {
            @Override
            public void run() {
                statsLoop();
            }
        }, "hud-stats");
        localMapThread = new Thread(this::localMapLoop, "hud-local-map");
        logUploadThread = new Thread(this::logUploadLoop, "hud-log-upload");
        receiverThread.start();
        mapThread.start();
        localMapThread.start();
        renderThread.start();
        statsThread.start();
        logUploadThread.start();

    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteHUD::render");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) {
                wakeLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (AppPrefs.isAutoStart(this)) {
            try {
                startForegroundService(new Intent(getApplicationContext(), HudService.class));
            } catch (Exception ignored) {
            }
        }
        super.onTaskRemoved(rootIntent);
    }

    public void requestUsbRescan() {
        if (display != null) {
            display.reset();
        }
        usbStatus = "외부 HUD 재검색 중";
        usbConnected = false;
        usbError = false;
        measuredFps = 0.0f;
        lastJpegBytes = 0;
        usbErrorStreak = 0;
        lastUsbErrorElapsed = 0L;
        usbDiag = "";

        // 진단 전용: UsbManager 에 패널이 없으면 sysfs 상태를 읽어 상태줄에 붙인다.
        // 복구 동작은 하지 않는다.
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        boolean present = false;
        if (manager != null) {
            for (UsbDevice d : manager.getDeviceList().values()) {
                if (TurzxDisplay.isTarget(d)) {
                    present = true;
                    break;
                }
            }
        }
        if (present) {
            return;
        }
        usbDiag = "진단 중";
        new Thread(new Runnable() {
            @Override
            public void run() {
                String d = UsbPortReset.diagnose();
                usbDiag = d == null ? "진단 실패 (루트 없음)" : d;
            }
        }, "hud-usb-diag").start();
    }

    // ── 네트워크 ──────────────────────────────────────────────────────────

    private void receiveLoop() {
        while (running.get()) {
            DatagramSocket socket = null;
            try {
                // Keep the direct bind path proven on the installed S9. Only the
                // datagram buffer is enlarged for detailed modelV2 telemetry.
                socket = new DatagramSocket(7210);
                receiverSocket = socket;
                socket.setBroadcast(true);
                socket.setSoTimeout(1000);
                udpReceiverBound = true;
                udpReceiverError = "";
                byte[] buffer = new byte[UDP_PACKET_MAX_BYTES];
                while (running.get()) {
                    try {
                        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                        socket.receive(packet);
                        udpRawPacketCount++;
                        udpLastRawBytes = packet.getLength();
                        udpLastRawRxElapsed = SystemClock.elapsedRealtime();
                        if (isVoiceReply(packet)) {
                            VoiceAssistant assistant = voice;
                            if (assistant != null) {
                                assistant.onEonReply(packet.getData(), packet.getOffset(), packet.getLength());
                            }
                            continue;
                        }
                        JSONObject decoded;
                        try {
                            decoded = new JSONObject(new String(packet.getData(), packet.getOffset(),
                                    packet.getLength(), "UTF-8"));
                        } catch (JSONException malformed) {
                            udpReceiverError = "JSON 오류";
                            continue;
                        }
                        // Navigation replies are auxiliary: their failures must not
                        // discard a valid telemetry packet or close the UDP listener.
                        try {
                            synchronizeNavigation(decoded, socket, packet);
                        } catch (Exception auxiliaryError) {
                            android.util.Log.w("RemoteHudRx", "Navigation reply failed", auxiliaryError);
                        }
                        long receivedAt = SystemClock.elapsedRealtime();
                        JSONObject previous = !packet.getAddress().equals(eonAddress.get()) || eonStale()
                                ? null : state.get();
                        recordTurnSignalStarts(previous, decoded, receivedAt);
                        state.set(decoded);
                        udpReceiverError = "";
                        eonAddress.set(packet.getAddress());
                        lastEonPort = packet.getPort();
                        lastEonRxElapsed = receivedAt;
                        VoiceAssistant assistant = voice;
                        if (assistant != null) {
                            assistant.onTelemetry(decoded.optInt("voiceReq", -1),
                                    decoded.optBoolean("voiceCall", false) ? "call" : decoded.optString("voiceMode", "ai"));
                        }
                        lastEonAddress = packet.getAddress().getHostAddress();
                        byte[] ack = "HUD1".getBytes("US-ASCII");
                        try {
                            socket.send(new DatagramPacket(ack, ack.length, packet.getAddress(), packet.getPort()));
                        } catch (java.io.IOException auxiliaryError) {
                            android.util.Log.w("RemoteHudRx", "HUD acknowledgement failed", auxiliaryError);
                        }
                        // GPS 전달 지연을 1초마다 EON 에 보내 /trace/hud/gps_*.log 로 남긴다.
                        long gpsNow = SystemClock.elapsedRealtime();
                        GpsSourceMonitor gps = gpsSourceMonitor;
                        if (gps != null && gpsNow - lastGpsReportAt >= 1000L) {
                            lastGpsReportAt = gpsNow;
                            try {
                                String line = gps.reportLine();
                                if (!line.isEmpty()) {
                                    byte[] report = ("GPSL" + line).getBytes("US-ASCII");
                                    socket.send(new DatagramPacket(report, report.length,
                                            packet.getAddress(), packet.getPort()));
                                }
                            } catch (Exception auxiliaryError) {
                                android.util.Log.w("RemoteHudRx", "GPS report failed", auxiliaryError);
                            }
                        }
                    } catch (SocketTimeoutException ignored) {
                    }
                }
            } catch (Exception e) {
                String message = e.getMessage();
                udpReceiverError = e.getClass().getSimpleName()
                        + (message == null || message.length() == 0 ? "" : ": " + message);
                SystemClock.sleep(1000L);
            } finally {
                udpReceiverBound = false;
                if (receiverSocket == socket) receiverSocket = null;
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    private static final byte[] VOICE_REPLY_PREFIX = {'H', 'U', 'D', 'P', 'R', 'M', '1', 'R', ' '};

    private static boolean isVoiceReply(DatagramPacket packet) {
        if (packet.getLength() < VOICE_REPLY_PREFIX.length) return false;
        byte[] data = packet.getData();
        int offset = packet.getOffset();
        for (int i = 0; i < VOICE_REPLY_PREFIX.length; i++) {
            if (data[offset + i] != VOICE_REPLY_PREFIX[i]) return false;
        }
        return true;
    }

    private void synchronizeNavigation(JSONObject decoded, DatagramSocket socket, DatagramPacket packet) throws Exception {
        synchronized (AppPrefs.class) {
            String session = decoded.optString("hudNavSession", "");
            navSelectionSupported = NavSelectionProtocol.validId(session);
            if (navSelectionSupported) {
                AppPrefs.acknowledgeNavRequest(this, decoded.optString("hudNavRequestAck", ""));
            }
            String request = AppPrefs.pendingNavRequest(this);
            if (!request.isEmpty()) {
                int desired = AppPrefs.getNavApp(this);
                long now = SystemClock.elapsedRealtime();
                byte[] command = NavSelectionProtocol.request(session, request, desired);
                if (command != null && (!request.equals(lastNavRequestId) || now - lastNavRequestAt >= 500L)) {
                    socket.send(new DatagramPacket(command, command.length, packet.getAddress(), packet.getPort()));
                    lastNavRequestId = request;
                    lastNavRequestAt = now;
                }
                // Do not label the old app's route as the newly requested one.
                if (decoded.optInt("hudNavApp", 1) != desired) decoded.remove("navi");
                decoded.put("hudNavApp", desired);
                // The local button press that created this pending request
                // already triggered its own explicit switch (MainActivity ->
                // ACTION_SELECT_NAV, foregroundLaunched=true, launches the app
                // directly). Calling applyNavigationSelection() again here on
                // every telemetry packet while the request is still
                // unacknowledged would spawn a second, competing switchNavApps
                // thread (su -c am start) racing that first real launch -- a
                // cold-starting app hit by two near-simultaneous launches is a
                // plausible crash trigger, and this race only exists when
                // telemetry is actually flowing (vehicle connected), matching
                // "안 붙었을 땐 항상 잘 됨". Just keep resending the request and
                // patching the packet; the pending button press already owns
                // the actual switch.
            } else {
                applyNavigationSelection(decoded.optInt("hudNavApp", 1));
            }
        }
    }

    /**
     * EON 또는 앱에서 선택값이 바뀐 순간에만 선택한 내비를 앞으로 가져온다.
     * Android 13의 백그라운드 Activity 실행 제한을 피하기 위해, 사용자가 이미
     * Magisk에서 허용한 Remote HUD 루트 권한으로 launcher Activity를 실행한다.
     */
    private boolean navForegroundReceiverRegistered;

    /** 선택 안 된 내비가 앞으로 나오면 HUD 앱 내비 버튼을 누른 것처럼 바꾼다(앱은 이미 떠 있어 다시 띄우지 않음). */
    private final BroadcastReceiver navForegroundReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            final int app = intent.getIntExtra("app", 0);
            if (app < 1 || app > 3) return;
            new Thread(() -> {
                synchronized (AppPrefs.class) {
                    if (AppPrefs.getNavApp(HudService.this) == app) return;
                    HudDiagnostics.log("nav-foreground app=" + app + " event="
                            + intent.getStringExtra("event"));
                    AppPrefs.requestNavApp(HudService.this, app);
                    applyNavigationSelection(app, true, true);
                }
            }, "hud-nav-foreground").start();
        }
    };

    private void applyNavigationSelection(int requested) {
        applyNavigationSelection(requested, false, false);
    }

    private void applyNavigationSelection(int requested, boolean explicitSelection) {
        applyNavigationSelection(requested, explicitSelection, false);
    }

    private void applyNavigationSelection(int requested, boolean explicitSelection,
                                          boolean foregroundLaunched) {
        final int selected = NavSelectionProtocol.normalizeApp(requested);
        final int appToStop = NavSelectionProtocol.appToStop(
                configuredNavApp, selected, explicitSelection);
        if (!explicitSelection && configuredNavApp == selected) {
            return;
        }
        configuredNavApp = selected;
        AppPrefs.setNavApp(this, selected);
        // A button tap is explicit: stop the opposite app even when this service
        // has just loaded the newly saved preference and sees no value change.
        // Telemetry synchronization remains edge-triggered to avoid force-stop at 10 Hz.
        // 네이버는 새 MapSurface 준비가 늦으므로 첫 정상 프레임이 올 때까지
        // 현재 지도만 유지한다. 새 프레임은 기존 swap 경로에서 즉시 교체된다.
        clearNavigationAssets(selected == 2);
        // Process work goes to its own thread, outside the AppPrefs lock the
        // telemetry loop also takes: two blocking `su` round trips used to stall
        // the HUD for seconds on every switch. One su invocation starts the new
        // app first and only then force-stops the old one.
        final Context context = this;
        new Thread(() -> switchNavApps(context, selected, appToStop,
                foregroundLaunched), "hud-nav-switch").start();
    }

    static void switchNavApps(Context context, int launch, int stop) {
        switchNavApps(context, launch, stop, false);
    }

    static void switchNavApps(Context context, int launch, int stop,
                              boolean foregroundLaunched) {
        int generation = navSwitchGeneration.incrementAndGet();
        try {
            if (launch == 0) {
                // "선택 안 함"은 단순히 다음 자동 실행을 막는 것에 그치지 않고,
                // 지금 실행 중인 두 내비도 종료해 선택 상태와 화면을 일치시킨다.
                forceStopNavApp(1);
                forceStopNavApp(2);
                forceStopNavApp(3);
                return;
            }
            Intent intent = foregroundLaunched ? null :
                    context.getPackageManager().getLaunchIntentForPackage(navPackage(launch));
            String component = intent != null && intent.getComponent() != null
                    ? intent.getComponent().flattenToShortString() : null;
            if (component != null) {
                Process launchProcess = Runtime.getRuntime().exec(new String[] {
                        "su", "-c", displayAwareLaunchCommand(component, true,
                                AppPrefs.getMirrorDisplayId(context))
                });
                captureMirrorDisplayId(context, launchProcess);
                launchProcess.waitFor();
                SystemClock.sleep(300L);
            }

            // 기존 앱을 먼저 죽이면 nMirror가 전환 방송을 한 번 놓쳤을 때 정지된
            // 화면만 남는다. 새 앱을 살린 상태에서 nMirror를 충분히 동기화한 뒤
            // 마지막에 반대쪽 앱을 종료한다.
            synchronizeNMirrorSelection(context, launch);
            if (generation != navSwitchGeneration.get()) {
                return;
            }

            if (launch == 2) {
                // 네이버지도는 경로안내 확인 화면을 그리다 죽는 경우가 있어
                // 살아있는지 확인한 뒤에만 이전 앱을 종료한다. 재실행도 실패하면
                // 이전 앱(티맵)을 다시 띄워 검정화면으로 영구히 남는 걸 막는다.
                monitorNaverAndRecover(context, stop, generation);
            } else {
                // 티맵/카카오는 즉시 안정적으로 뜨므로 선택 외 앱을 모두 종료한다.
                stopOtherNavApps(launch);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 네이버지도 6.9.1.3/Android 16 조합은 경로안내 확인 화면(Compose
     * fontMetrics 계산) 렌더 중 5~20초 뒤 죽는 경우가 있다. 한 번 얻은 su 셸
     * 안에서만 PID를 반복 확인해 Magisk 허용 알림이 매초 반복되는 걸 피하고,
     * 죽거나 PID가 바뀌면(=시스템이 새 PID로 재생성) 같은 화면에 자동으로
     * 다시 띄운다. 재실행조차 반복 실패하면 appToStop(이전 앱)을 복구해
     * 화면이 검게 굳은 채로 남지 않게 한다.
     */
    private static void monitorNaverAndRecover(Context context, int appToStop, int generation) {
        Process observer = null;
        String observedPid = "";
        int relaunches = 0;
        int stableChecks = 0;
        int missingChecks = 0;
        boolean oldAppStopped = false;
        try {
            StringBuilder watchBuilder = new StringBuilder("for ignored in");
            for (int i = 0; i < NAVER_CRASH_WATCH_ATTEMPTS; i++) {
                watchBuilder.append(' ').append(i);
            }
            String watch = watchBuilder.append("; do pidof ")
                    .append(navPackage(2))
                    .append(" || echo -; sleep 1; done")
                    .toString();
            observer = Runtime.getRuntime().exec(new String[] {"su", "-c", watch});
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(observer.getInputStream()))) {
                String currentPid;
                while ((currentPid = reader.readLine()) != null) {
                    currentPid = currentPid.trim();
                    if (generation != navSwitchGeneration.get()) {
                        return;
                    }
                    if (currentPid.isEmpty() || "-".equals(currentPid)) {
                        missingChecks++;
                        stableChecks = 0;
                        // 시작 직후 두 번은 프로세스 생성 시간을 준다.
                        if (missingChecks < 3) continue;
                    } else if (!observedPid.isEmpty()
                            && !currentPid.equals(observedPid)) {
                        // PID 교체는 uncaught exception 뒤 시스템 재생성을 뜻한다.
                        missingChecks = 3;
                        stableChecks = 0;
                    } else {
                        observedPid = currentPid;
                        missingChecks = 0;
                        stableChecks++;
                        // 네이버 프로세스가 최소 2초간 유지된 뒤에만 이전 앱을 종료한다.
                        if (!oldAppStopped && stableChecks >= 2) {
                            // 네이버가 안정되면 네이버 외 나머지(티맵/카카오)를 모두 종료.
                            stopOtherNavApps(2);
                            oldAppStopped = true;
                        }
                        continue;
                    }

                    if (relaunches >= NAVER_MAX_RELAUNCHES) {
                        observedPid = "";
                        break;
                    }
                    forceStopNavApp(2);
                    SystemClock.sleep(NAVER_RELAUNCH_DELAY_MS);
                    launchNavAppOnMirrorDisplay(context, 2);
                    relaunches++;
                    observedPid = "";
                    missingChecks = 0;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (observer != null) observer.destroyForcibly();
        }

        if (generation != navSwitchGeneration.get()) {
            return;
        }
        if (observedPid.isEmpty()) {
            // 재실행까지 실패하면 이전 앱을 복구해 영구 검정화면을 막는다.
            if (appToStop != 0) {
                launchNavAppOnMirrorDisplay(context, appToStop);
            }
        } else if (!oldAppStopped) {
            stopOtherNavApps(2);
        }
    }

    private static void forceStopNavApp(int navApp) {
        try {
            Runtime.getRuntime().exec(new String[] {
                    "su", "-c", "am force-stop " + navPackage(navApp)
            }).waitFor();
        } catch (Exception ignored) {
        }
    }

    /** 선택한 내비(keep)를 제외한 나머지 내비 앱을 모두 종료한다(1티맵/2네이버/3카카오). */
    private static void stopOtherNavApps(int keep) {
        for (int app = 1; app <= 3; app++) {
            if (app != keep) {
                forceStopNavApp(app);
            }
        }
    }

    /** displayAwareLaunchCommand 가 echo 로 찍는 실제 사용 디스플레이 번호를
     * 읽어 캐시(AppPrefs)에 갱신한다. dumpsys 탐지가 이번엔 성공했어도, 창이
     * 없는 다음 번 호출(갭버튼)에서 재사용할 수 있게 한다. */
    private static void captureMirrorDisplayId(Context context, Process process) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(DISPLAY_ID_ECHO_PREFIX)) {
                    try {
                        int found = Integer.parseInt(
                                line.substring(DISPLAY_ID_ECHO_PREFIX.length()).trim());
                        AppPrefs.setMirrorDisplayId(context, found);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Stock nMirrorOS captures display 0. A virtual capture display must never
     * be treated as a destination for navigation activities.
     */
    private static String displayAwareLaunchCommand(String component) {
        return displayAwareLaunchCommand(component, true, -1);
    }

    private static String displayAwareLaunchCommand(String component, boolean fallbackDefault) {
        return displayAwareLaunchCommand(component, fallbackDefault, -1);
    }

    /** nMirror 0.1.18 mirrors display 0; its capture display is NOT an app target.
     * Never reuse the persisted capture-display ID from older HUD versions.
     * Display 0 also provides the intended standalone-phone behavior.
     */
    private static String displayAwareLaunchCommand(String component, boolean fallbackDefault,
                                                     int cachedDisplayId) {
        return "am start --display 0 -n " + component + "; rc=$?; "
                + "if [ \"$rc\" = 0 ]; then echo \"" + DISPLAY_ID_ECHO_PREFIX + "0\"; fi; exit \"$rc\"";
    }

    private void scheduleBootNavigationSync() {
        if (bootNavigationReady.get()) {
            return;
        }
        if (!bootNavigationSyncRunning.compareAndSet(false, true)) {
            return;
        }
        final Context context = this;
        Thread worker = new Thread(() -> {
            try {
                // This worker owns the event that scheduled it. A new display
                // event during the work sets the flag again for one follow-up.
                bootNavigationResyncPending.set(false);
                // nMirrorOS creates its capture display after BOOT_COMPLETED,
                // and separately launches its own "app to start on boot" once
                // during that same window (its timing relative to ours is
                // unknown). Retry until our selected app is seen once. That
                // first confirmed foreground state completes boot handoff;
                // after it, Back/Home must remain a user-owned action instead
                // of being mistaken for another startup failure.
                //
                // Only re-launch an app which is already showing for a real
                // capture-geometry rebind. Re-asserting it every 2 s made the
                // nMirror screen flicker for the whole startup window.
                for (int attempt = 0; attempt < 8 && running.get(); attempt++) {
                    if (!running.get() || bootNavigationReady.get()) return;
                    int selected = AppPrefs.getNavApp(context);
                    if (selected == 0) {
                        bootNavigationRebindRequested.set(false);
                        mapResumeElapsed = 0L;
                        synchronizeNMirrorSelection(context, 0);
                        stopNavApp(1);
                        stopNavApp(2);
                        stopNavApp(3);
                        bootNavigationReady.set(true);
                        return;
                    }
                    if (isNavAppForegroundOnMirror(context, selected)) {
                        if (bootNavigationRebindRequested.getAndSet(false)) {
                            bootNavigationResyncPending.set(false);
                            // Foreground alone is not enough after a late Android
                            // Auto connection: nMirror must rebuild the selected
                            // map source against the new capture-display geometry.
                            mapResumeElapsed = SystemClock.elapsedRealtime() + 3000L;
                            launchNavAppOnMirrorDisplay(context, selected);
                            synchronizeNMirrorSelection(context, selected);
                            mapResumeElapsed = SystemClock.elapsedRealtime() + 500L;
                            // A second geometry event during the blocking rebind
                            // needs one more pass. Ordinary boot never enters it.
                            if (bootNavigationRebindRequested.get()) {
                                bootNavigationReady.set(false);
                                continue;
                            }
                        }
                        bootNavigationReady.set(true);
                        HudDiagnostics.log("boot navigation handoff complete app=" + selected);
                        return;
                    }
                    if (launchNavAppOnMirrorDisplay(context, selected)) {
                        boolean captureRebind = bootNavigationRebindRequested.getAndSet(false);
                        if (captureRebind) {
                            bootNavigationResyncPending.set(false);
                        }
                        synchronizeNMirrorSelection(context, selected);
                        // A user may tap another navigation while the root
                        // launch/broadcast calls block. Never stop that newly
                        // selected app using this worker's stale selection.
                        if (AppPrefs.getNavApp(context) != selected) {
                            mapResumeElapsed = 0L;
                            bootNavigationReady.set(true);
                            return;
                        }
                        stopOtherNavApps(selected);
                        if (captureRebind) {
                            mapResumeElapsed = SystemClock.elapsedRealtime() + 500L;
                        }
                        if (bootNavigationRebindRequested.get()) {
                            continue;
                        }
                    }
                    if (attempt < 7) {
                        SystemClock.sleep(2000L);
                    }
                }
            } finally {
                bootNavigationSyncRunning.set(false);
                // Close the narrow race where DisplayListener queued a rebind
                // after the loop's last pending check but before this worker
                // released its single-flight flag.
                if (running.get() && bootNavigationResyncPending.get()) {
                    bootNavigationReady.set(false);
                    scheduleBootNavigationSync();
                }
            }
        }, "hud-boot-nav-sync");
        bootNavigationThread = worker;
        worker.start();
    }

    /**
     * Prepare TURZX for a fresh service process, especially after an S9-only
     * reboot. Starts during the first two uptime minutes retain the longer
     * Android/Magisk settling delay; later manual restarts use a short delay.
     *
     * The powered hub keeps the panel alive while Android and this process die.
     * VID/PID therefore appears immediately after boot, but the panel can still
     * retain the previous JPEG decoder/session state. A normal open then succeeds
     * even though the 1920x462 HUD is shown at half scale in the top-left corner.
     * Rebind an already-present panel once before the first frame, which is the
     * software equivalent of unplugging only its USB data connection.
     *
     * If the panel is absent, the existing optional Type-C host-role recovery is
     * used. A panel which appears after that is already freshly enumerated and
     * must not be rebound a second time.
     */
    private void scheduleBootUsbHostRecovery() {
        synchronized (usbSessionGate) {
            if (bootUsbPreparationDone.get()) {
                return;
            }
            if (!bootUsbHostRecoveryRunning.compareAndSet(false, true)) {
                return;
            }
            // Set the gate while holding the same lock as the final send path.
            // When this block returns there cannot be an older frame still
            // crossing into a session which is about to be rebound.
            usbStatus = "부팅 완료 · 외부 HUD 세션 초기화 대기";
            usbConnected = false;
        }
        // compareAndSet() is synchronous, so ensureUsbReady() starts rejecting
        // output before this worker's initial wait. This closes the race where
        // the render thread could open a still-powered panel and send one JPEG
        // using its stale half-scale decoder session.
        Thread worker = new Thread(() -> {
            boolean panelWasMissing = false;
            try {
                HudDiagnostics.log("usb-preparation begin");
                long firstDelayMs = SystemClock.elapsedRealtime() <= RECENT_BOOT_UPTIME_MS
                        ? 4000L : USB_RESTART_PREP_DELAY_MS;
                for (int attempt = 0; attempt < 6 && running.get(); attempt++) {
                    SystemClock.sleep(attempt == 0 ? firstDelayMs : 5000L);
                    if (!running.get()) return;
                    if (hasTurzxUsbDevice()) {
                        if (!panelWasMissing && !bootUsbPreparationDone.get()) {
                            // Keep the render thread from opening the device while
                            // sysfs unbind/bind is in progress.
                            nextUsbAttemptElapsed = SystemClock.elapsedRealtime() + 14_000L;
                            usbStatus = "부팅 완료 · 외부 HUD 세션 초기화 중";
                            if (display != null) {
                                display.reset();
                            }
                            boolean rebound = false;
                            if (usbPortResetRunning.compareAndSet(false, true)) {
                                try {
                                    rebound = UsbPortReset.resetPort(null);
                                } finally {
                                    usbPortResetRunning.set(false);
                                }
                            }
                            usbNeedsPrimeFrame = true;
                            appliedBrightness = -1;
                            HudDiagnostics.log("usb-preparation attempt=" + attempt + " rebound=" + rebound);
                            if (!rebound && attempt < 2) {
                                // Magisk can become ready a few seconds after
                                // BOOT_COMPLETED. Keep USB closed and retry the
                                // rebind instead of opening the stale session.
                                nextUsbAttemptElapsed = SystemClock.elapsedRealtime() + 6000L;
                                usbStatus = "부팅 완료 · 외부 HUD 초기화 재시도";
                                continue;
                            }
                            bootUsbPreparationDone.set(true);
                            nextUsbAttemptElapsed = SystemClock.elapsedRealtime()
                                    + (rebound ? 2500L : 1000L);
                            usbStatus = rebound
                                    ? "부팅 완료 · 외부 HUD 재연결 대기"
                                    : "부팅 완료 · 외부 HUD 초기화 대기";
                        } else {
                            HudDiagnostics.log("usb-preparation fresh enumeration after absent panel");
                            bootUsbPreparationDone.set(true);
                        }
                        return;
                    }
                    panelWasMissing = true;
                    if (!AppPrefs.isUsbHostRecoveryEnabled(this)) {
                        // No powered-OTG role manipulation was requested. The
                        // normal one-second USB scan remains active.
                        bootUsbPreparationDone.set(true);
                        return;
                    }
                    usbStatus = "전원형 OTG · USB 호스트 전환 중";
                    boolean changed = UsbPortReset.ensureHostRole();
                    if (display != null) {
                        display.reset();
                    }
                    usbNeedsPrimeFrame = true;
                    appliedBrightness = -1;
                    nextUsbAttemptElapsed = SystemClock.elapsedRealtime()
                            + (changed ? 2500L : 1000L);
                }
                bootUsbPreparationDone.set(true);
            } finally {
                bootUsbHostRecoveryRunning.set(false);
            }
        }, "hud-boot-usb-host");
        bootUsbThread = worker;
        worker.start();
    }

    private boolean hasTurzxUsbDevice() {
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (manager == null) return false;
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (TurzxDisplay.isTarget(device)) {
                return true;
            }
        }
        return false;
    }

    static boolean launchNavAppOnMirrorDisplay(Context context, int navApp) {
        if (navApp != 1 && navApp != 2 && navApp != 3) return false;
        try {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(
                    navPackage(navApp));
            if (launch == null || launch.getComponent() == null) {
                return false;
            }
            String component = launch.getComponent().flattenToShortString();
            Process process = Runtime.getRuntime().exec(new String[] {
                    "su", "-c", displayAwareLaunchCommand(component, false,
                            AppPrefs.getMirrorDisplayId(context))
            });
            captureMirrorDisplayId(context, process);
            int exit = process.waitFor();
            if (exit == 0) lastNavLaunchElapsed = SystemClock.elapsedRealtime();
            HudDiagnostics.log("nav-launch target=0 app=" + navApp + " exit=" + exit);
            return exit == 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * 새 nMirror에 현재 선택 내비를 알려 차량 화면의 표시 앱도 함께 전환한다.
     * 지도 TCP 소켓이나 HUD 렌더 스레드는 건드리지 않으므로, 이전 동기화
     * 커밋에서 발생했던 지도 대기/축소 화면 문제와 분리된 단방향 알림이다.
     */
    private static void synchronizeNMirrorSelection(Context context, int navApp) {
        // The optional old receiver is not installed on stock nMirrorOS.
        // Avoid repeated root broadcasts which can stall startup needlessly.
        try {
            context.getPackageManager().getPackageInfo("com.aa.nmirror", 0);
        } catch (android.content.pm.PackageManager.NameNotFoundException absent) {
            return;
        }
        final int selected = NavSelectionProtocol.normalizeApp(navApp);
        final String rootBroadcast = "am broadcast --user 0"
                + " -a com.aa.nmirror.SET_NAV_SOURCE"
                + " -p com.aa.nmirror --ei nav_app " + selected;
        for (int attempt = 0; attempt < NMIRROR_SYNC_ATTEMPTS; attempt++) {
            if (attempt > 0) {
                SystemClock.sleep(NMIRROR_SYNC_RETRY_MS);
            }
            try {
                Intent sync = new Intent("com.aa.nmirror.SET_NAV_SOURCE");
                sync.setPackage("com.aa.nmirror");
                sync.putExtra("nav_app", selected);
                sync.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                context.sendBroadcast(sync);
            } catch (Exception ignored) {
            }
            try {
                // Android 13이 백그라운드 앱의 외부 방송을 제한하는 경우에도
                // root ActivityManager 경로로 같은 선택값을 확실히 전달한다.
                Runtime.getRuntime().exec(new String[] {"su", "-c", rootBroadcast}).waitFor();
            } catch (Exception ignored) {
            }
        }
    }

    private static String navPackage(int navApp) {
        if (navApp == 2) return "com.nhn.android.nmap";
        if (navApp == 3) return "com.locnall.KimGiSa";
        return "com.skt.tmap.ku";
    }

    /**
     * navApp 이 지금 nMirror 화면(또는 캐시된 디스플레이)에서 이미 보이는
     * 중인지 확인한다. su 셸 하나로 dumpsys 를 한 번만 훑는 가벼운 체크라,
     * 이미 맞는 상태일 때 재주장으로 인한 깜빡임을 피하는 용도로만 쓴다 —
     * 실패(권한/시간초과 등)하면 "모른다"로 보고 false(재주장) 쪽으로
     * 안전하게 넘어간다.
     */
    private static boolean isNavAppForegroundOnMirror(Context context, int navApp) {
        try {
            String pkg = navPackage(navApp).replace(".", "\\.");
            String script = "dumpsys activity activities | awk -v want=0 '"
                    + "/^[[:space:]]*Display #[0-9]+/ {d=$2; sub(/^#/, \"\", d); visible=0} "
                    + "d == want && /mResumedActivity:|topResumedActivity=/ && /" + pkg + "/ {print 1; exit}'";
            Process process = Runtime.getRuntime().exec(new String[] {"su", "-c", script});
            String result;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                result = reader.readLine();
            }
            process.waitFor();
            return "1".equals(result == null ? null : result.trim());
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 다른 쪽 내비를 완전 종료(루트 am force-stop). 안내·음성·GPS 전부 멈춘다. */
    static void stopNavApp(int navApp) {
        if (navApp != 1 && navApp != 2 && navApp != 3) return;
        try {
            Runtime.getRuntime().exec(new String[] {
                    "su", "-c", "am force-stop " + navPackage(navApp)
            }).waitFor();
        } catch (Exception ignored) {
        }
    }

    /**
     * 선택한 내비(1=티맵, 2=네이버지도)를 앞으로 가져온다. BootReceiver(부팅 직후)와
     * EON 선택 변경 두 곳에서 같은 경로를 쓴다. Android 13 백그라운드 Activity
     * 제한을 피하려고 Magisk 에서 허용된 루트로 am start 를 실행한다.
     */
    static void launchNavApp(Context context, int navApp) {
        if (navApp != 1 && navApp != 2 && navApp != 3) return;
        final String packageName = navPackage(navApp);
        try {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch == null || launch.getComponent() == null) {
                return;
            }
            String component = launch.getComponent().flattenToShortString();
            Runtime.getRuntime().exec(new String[] {
                    "su", "-c", "am start -n " + component
            });
        } catch (Exception ignored) {
        }
    }

    private static boolean tagEquals(byte[] h, String tag) {
        return h.length == 4 && h[0] == tag.charAt(0) && h[1] == tag.charAt(1)
                && h[2] == tag.charAt(2) && h[3] == tag.charAt(3);
    }

    /**
     * Decode a transport image without holding assetLock. Returns null for an
     * empty payload (clear the asset) and for a rejected/undecodable image;
     * the caller tells the two apart by the payload length.
     */
    private static Bitmap decodeAsset(byte[] data) {
        if (data.length == 0) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        long pixels = (long) bounds.outWidth * (long) bounds.outHeight;
        // Transport frames are normally at most 1920x576. Keep generous
        // headroom while rejecting malformed compressed-image bombs.
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                || bounds.outWidth > 4096 || bounds.outHeight > 4096
                || pixels > 8_000_000L) {
            return null;
        }
        return BitmapFactory.decodeByteArray(data, 0, data.length);
    }

    /** Swap in a decoded asset. Call under assetLock so rendering never sees a recycled bitmap. */
    private static void swapAsset(AtomicReference<Bitmap> target, Bitmap decoded) {
        Bitmap old = target.getAndSet(decoded);
        if (old != null && old != decoded) {
            old.recycle();
        }
    }

    private AtomicReference<Bitmap> assetFor(byte[] header) {
        if (tagEquals(header, "MAP1")) return mapFrame;
        if (tagEquals(header, "TBT1")) return tbtCurrentFrame;
        if (tagEquals(header, "TBT2")) return tbtNextFrame;
        if (tagEquals(header, "TBT3")) return tbtCompactFrame;
        if (tagEquals(header, "XRD1")) return crossroadFrame;
        if (tagEquals(header, "LANE")) return laneFrame;
        if (tagEquals(header, "SIG1")) return trafficSignalFrame;
        return null;
    }

    private static void recycleAndClear(AtomicReference<Bitmap> target) {
        Bitmap old = target.getAndSet(null);
        if (old != null && !old.isRecycled()) {
            old.recycle();
        }
    }

    /** assetLock 안. 사라지는 지도를 페이드아웃용으로 넘겨받는다. */
    private void retireMap(Bitmap old) {
        if (old == null || old.isRecycled()) return;
        if (fadingMap != null && fadingMap != old && !fadingMap.isRecycled()) fadingMap.recycle();
        fadingMap = old;
        fadingMapSince = SystemClock.elapsedRealtime();
        mapShownSince = 0L;
    }

    /** Remove the old app's overlays while the new source connects. */
    private void clearNavigationAssets(boolean preserveMap) {
        synchronized (assetLock) {
            if (!preserveMap) {
                // 네이버 이외의 전환은 기존 동작을 그대로 유지한다.
                retireMap(mapFrame.getAndSet(null));
            }
            recycleAndClear(tbtCurrentFrame);
            recycleAndClear(tbtNextFrame);
            recycleAndClear(tbtCompactFrame);
            recycleAndClear(crossroadFrame);
            recycleAndClear(laneFrame);
            recycleAndClear(trafficSignalFrame);
            lastMapAcceptedElapsed = 0L;
            lastLocalMapElapsed = 0L;   // 새 네비의 로컬 지도가 올 때까지 EON 지도도 받는다
            mapThemePolicy.reset();
            lastThemeMapElapsed = lastThemeSampleElapsed = 0L;
        }
    }

    private void mapLoop() {
        while (running.get()) {
            InetAddress address = eonAddress.get();
            if (address == null) {
                SystemClock.sleep(MAP_ADDRESS_WAIT_MS);
                continue;
            }
            Socket socket = null;
            try {
                socket = new Socket();
                assetSocket = socket;
                socket.connect(new InetSocketAddress(address, 7211), 2000);
                mapConnected = true;
                socket.setSoTimeout(4000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                byte[] header = new byte[4];
                while (running.get() && address.equals(eonAddress.get())) {
                    in.readFully(header);
                    int length = in.readInt();
                    if (length < 0 || length > 2097152) {
                        throw new Exception("bad asset size");
                    }
                    byte[] data = new byte[length];
                    if (length > 0) {
                        in.readFully(data);
                    }
                    AtomicReference<Bitmap> target = assetFor(header);
                    if (target == null) {
                        throw new Exception("bad asset tag");
                    }
                    // The EON copy can contain the same pre-rebind map as the
                    // local socket. Keep both transports on the waiting screen
                    // until nMirror has adopted the new capture geometry.
                    if (target == mapFrame
                            && SystemClock.elapsedRealtime() < mapResumeElapsed) {
                        continue;
                    }
                    // 로컬(같은 S9) 지도가 들어오는 중이면 EON 이 되돌려 준 지도는 쓰지 않는다.
                    // EON 의 1초 keepalive 재전송이 더 새 로컬 지도를 덮어쓰지 않게 하기 위함.
                    if (target == mapFrame && localMapFresh()) {
                        continue;
                    }
                    // Decode outside assetLock: the render loop holds that lock
                    // for a whole frame, and decoding under it used to stall
                    // both the renderer and this socket, making the map uneven.
                    Bitmap decoded = decodeAsset(data);
                    if (length > 0 && decoded == null) {
                        continue;
                    }
                    synchronized (assetLock) {
                        // EON already rate-limits MAP1 to hudMapFps. Accept every
                        // delivered map frame here so network/scheduler jitter
                        // cannot discard a fresh frame.
                        if (target == mapFrame && decoded == null) {
                            retireMap(mapFrame.getAndSet(null));
                        } else {
                            swapAsset(target, decoded);
                        }
                        if (target == mapFrame) {
                            lastMapAcceptedElapsed = SystemClock.elapsedRealtime();
                        }
                    }
                }
            } catch (Exception e) {
                mapConnected = false;
                SystemClock.sleep(MAP_RETRY_WAIT_MS);
            } finally {
                if (assetSocket == socket) assetSocket = null;
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        mapConnected = false;
    }

    private boolean localMapFresh() {
        long at = lastLocalMapElapsed;
        return at != 0L && SystemClock.elapsedRealtime() - at < LOCAL_MAP_FRESH_MS;
    }

    /** 같은 S9 의 네비 모듈(LocalHudMap)에서 오는 지도를 받는다. 와이파이를 거치지 않는다. */
    private void localMapLoop() {
        while (running.get()) {
            java.net.ServerSocket server = null;
            try {
                server = new java.net.ServerSocket();
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), LOCAL_MAP_PORT));
                server.setSoTimeout(1000);
                localMapServer = server;
                while (running.get()) {
                    final Socket client;
                    try {
                        client = server.accept();
                    } catch (SocketTimeoutException timeout) {
                        continue;
                    }
                    Thread reader = new Thread(() -> readLocalMap(client), "hud-local-map-client");
                    reader.setDaemon(true);
                    reader.start();
                }
            } catch (Exception e) {
                SystemClock.sleep(1000);
            } finally {
                if (localMapServer == server) localMapServer = null;
                if (server != null) {
                    try {
                        server.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    private void readLocalMap(Socket client) {
        try {
            client.setSoTimeout(0);
            DataInputStream in = new DataInputStream(client.getInputStream());
            byte[] tag = new byte[4];
            long lastDecodeElapsed = 0L;
            while (running.get()) {
                in.readFully(tag);
                if (tagEquals(tag, "CAR1")) {
                    serveNaverCarIcon(client, in);
                    return;
                }
                if (tagEquals(tag, "CAR2")) {
                    serveNaverCarPlacement(client, in, false);
                    return;
                }
                if (tagEquals(tag, "CAR3")) {
                    serveNaverCarPlacement(client, in, true);
                    return;
                }
                if (!tagEquals(tag, "MAPL")) throw new Exception("bad local map tag");
                int app = in.readUnsignedByte();
                int length = in.readInt();
                if (length < 0 || length > 2097152) throw new Exception("bad local map size");
                byte[] data = new byte[length];
                if (length > 0) in.readFully(data);
                // 지금 HUD 가 고른 네비의 지도만 쓴다(다른 네비가 뒤에서 돌고 있어도 섞이지 않게).
                int selected = state.get().optInt("hudNavApp", app);
                if (app != selected) continue;
                long receivedAt = SystemClock.elapsedRealtime();
                // A late wireless Android Auto connection changes nMirror's
                // capture geometry. Drain stale frames from the existing socket
                // until the selection rebind above has had time to take effect.
                if (receivedAt < mapResumeElapsed) continue;
                // Local navigation modules may publish much faster than the HUD
                // can display.  Always drain the socket so the producer never
                // blocks, but avoid decoding JPEGs that cannot become visible.
                // A zero-length frame is a clear command and must remain immediate.
                lastLocalMapElapsed = receivedAt;
                if (length > 0 && lastDecodeElapsed > 0L
                        && receivedAt - lastDecodeElapsed < mapFrameIntervalMs) {
                    continue;
                }
                if (length > 0) lastDecodeElapsed = receivedAt;
                Bitmap decoded = length > 0 ? decodeAsset(data) : null;
                if (length > 0 && decoded == null) continue;
                synchronized (assetLock) {
                    if (decoded == null) {
                        retireMap(mapFrame.getAndSet(null));
                    } else {
                        swapAsset(mapFrame, decoded);
                    }
                    long now = SystemClock.elapsedRealtime();
                    lastMapAcceptedElapsed = now;
                    lastLocalMapElapsed = now;
                }
            }
        } catch (Exception ignored) {
            // 모듈이 끊기면 LOCAL_MAP_FRESH_MS 뒤 EON 지도로 돌아간다.
        } finally {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Low-rate CPU inference on S9. Results are render-only JSON boxes. */
    /** Read-only loopback feed for the car marker in Naver's HUD map. */
    private void serveNaverCarIcon(Socket client, DataInputStream in) throws java.io.IOException {
        client.setSoTimeout(2000);
        DataOutputStream out = new DataOutputStream(client.getOutputStream());
        byte[] tag = new byte[4];
        byte[][] variants = new byte[64][];
        boolean sentDark = false;
        do {
            int previous = in.readInt();
            JSONObject current = state.get();
            int flags = -1;
            if (naviLayout && current.optInt("hudNavApp", 2) == 2) {
                flags = 0;
            }
            if (flags == 0 && !eonStale() && current.optBoolean("drivingValid", true)) {
                long now = SystemClock.elapsedRealtime();
                flags = (current.optBoolean("brakeLights") ? 1 : 0)
                        | (turnLampOn(current, LEFT_BLINK_START, now) ? 2 : 0)
                        | (turnLampOn(current, RIGHT_BLINK_START, now) ? 4 : 0)
                        | (current.optBoolean("leftBsd") ? 8 : 0)
                        | (current.optBoolean("rightBsd") ? 16 : 0);
            }
            byte[] image = null;
            boolean dark = darkTheme();
            boolean themeChanged = (flags & 24) != 0 && dark != sentDark;
            if (flags >= 0 && (flags != previous || themeChanged)) {
                int key = flags | (dark ? 32 : 0);
                image = variants[key];
                if (image == null) image = variants[key] = makeNaverCarIcon(flags, current, dark);
                if (image == null) flags = -1;
                else sentDark = dark;
            }
            out.writeInt(flags);
            out.writeInt(image == null ? 0 : image.length);
            if (image != null) out.write(image);
            out.flush();
            in.readFully(tag);
        } while (running.get() && tagEquals(tag, "CAR1"));
    }

    /**
     * The Naver module reports where its camera keeps the car; the HUD then
     * draws the driving-screen car there and the module hides Naver's icon.
     */
    private void serveNaverCarPlacement(Socket client, DataInputStream in, boolean withApp) throws java.io.IOException {
        client.setSoTimeout(2000);
        DataOutputStream out = new DataOutputStream(client.getOutputStream());
        byte[] tag = new byte[4];
        int app = 2;
        try {
            do {
                // CAR2 = 네이버(앱 번호 없음), CAR3 = 앱 번호 + 같은 내용(티맵, 2026-11-24).
                if (withApp) app = in.readInt();
                if (app < 1 || app > 2) throw new java.io.IOException("bad car marker app " + app);
                int placement = in.readInt();
                int bearing = in.readInt();
                boolean draws = placement > 0 && placement < 1000
                        && naviLayout && state.get().optInt("hudNavApp", 2) == app;
                naverCarPlacementByApp[app] = draws ? placement : -1;
                naverCarBearingByApp[app] = Math.max(-1800, Math.min(1800, bearing));
                naverCarElapsedByApp[app] = SystemClock.elapsedRealtime();
                out.writeInt(draws ? 0 : -1);
                out.flush();
                in.readFully(tag);
            } while (running.get() && tagEquals(tag, withApp ? "CAR3" : "CAR2"));
        } finally {
            naverCarPlacementByApp[app] = -1;
        }
    }

    private static final ColorMatrixColorFilter NAVER_CAR_WHITE = new ColorMatrixColorFilter(
            new float[] {
                    1.34f, 0f, 0f, 0f, -12f,
                    0f, 1.34f, 0f, 0f, -12f,
                    0f, 0f, 1.34f, 0f, -12f,
                    0f, 0f, 0f, 1f, 0f,
            });

    private byte[] makeNaverCarIcon(int flags, JSONObject current, boolean dark) {
        Bitmap icon;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        synchronized (assetLock) {
            if (egoCar == null || egoCar.isRecycled()) return null;
            final int width = 88;
            final int bsdPadding = 72;
            int height = Math.max(1, Math.round(width * egoCar.getHeight() / (float) egoCar.getWidth()));
            icon = Bitmap.createBitmap(width + 2 * bsdPadding, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(icon);
            RectF bounds = new RectF(bsdPadding, 0f, bsdPadding + width, height);
            paint.setColorFilter(NAVER_CAR_WHITE);
            canvas.drawBitmap(egoCar, null, bounds, paint);
            paint.setColorFilter(null);
            if ((flags & 1) != 0) drawEgoBrakeLamps(canvas, paint, bounds, current);
            if ((flags & 2) != 0) drawEgoTurnLamp(canvas, paint, bounds, true);
            if ((flags & 4) != 0) drawEgoTurnLamp(canvas, paint, bounds, false);
            if ((flags & 8) != 0) ModelWorldGL.drawMapBsd(canvas, paint, bounds, true, dark);
            if ((flags & 16) != 0) ModelWorldGL.drawMapBsd(canvas, paint, bounds, false, dark);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            return icon.compress(Bitmap.CompressFormat.PNG, 100, bytes) ? bytes.toByteArray() : null;
        } finally {
            icon.recycle();
        }
    }

    private void renderLoop() {
        long fpsStart = SystemClock.elapsedRealtime();
        long nextFrame = 0L;
        int frames = 0;

        while (running.get()) {
            long now = SystemClock.elapsedRealtime();
            if (now < nextFrame) {
                SystemClock.sleep(Math.min(20L, nextFrame - now));
                continue;
            }
            long due = now + frameIntervalMs;

            JSONObject currentState = state.get();
            // 출력 대상은 FPS 0(패널 끄기) 상태에서도 즉시 바뀌어야 한다.
            applyFrameConfiguration(currentState);
            int requestedFps = Math.max(0,
                    Math.min(15, currentState.optInt("hudFps", 8)));
            if (requestedFps == 0) {
                if (configuredFps != 0) {
                    configuredFps = 0;
                    clearPhoneFrame();
                    if (display.isOpen()) {
                        try {
                            sendBlankFrame();
                            display.setBrightness(1);
                            appliedBrightness = 1;
                            lastJpegSentElapsed = SystemClock.elapsedRealtime();
                        } catch (Exception e) {
                            handleUsbError(e);
                        }
                    }
                }
                SystemClock.sleep(250L);
                nextFrame = SystemClock.elapsedRealtime();
                continue;
            }

            if (configuredFps == 0) {
                appliedBrightness = -1;
            }
            if (requestedFps != configuredFps) {
                configuredFps = requestedFps;
                frameIntervalMs = Math.max(67L, 1000L / configuredFps);
            }

            updateTrip(currentState, now);

            boolean usbReady = ensureUsbReady(now);
            Bitmap usbFrame = null;
            Bitmap usbFrame123 = null;
            synchronized (assetLock) {
                Bitmap map = mapFrame.get();
                updateMapTheme(map, now);
                Bitmap tbtCurrent = tbtCurrentFrame.get();
                Bitmap tbtNext = tbtNextFrame.get();
                Bitmap lane = laneFrame.get();
                Bitmap trafficSignal = trafficSignalFrame.get();
                synchronized (phoneFrameLock) {
                    // phoneFrame 은 화면 출력용이 아니라 USB 회전 전의 논리
                    // 프레임이다. 외부 HUD 전용이 된 뒤에도 이 단계는 남는다.
                    renderPhone(currentState, map, tbtCurrent, tbtNext, lane,
                            trafficSignal);
                    if (usbReady) {
                        if (display.isLegacyOpen()) {
                            usbFrame = renderUsbFromPhone();
                        }
                        if (display.isWideOpen()) {
                            usbFrame123 = renderUsb123FromPhone();
                        }
                    }
                }
            }
            lastRenderElapsed = SystemClock.elapsedRealtime();
            frames++;
            long span = lastRenderElapsed - fpsStart;
            if (span >= 1000L) {
                measuredFps = frames * 1000.0f / span;
                fpsStart = lastRenderElapsed;
                frames = 0;
            }

            if (usbFrame != null || usbFrame123 != null) {
                sendUsbFrame(usbFrame, usbFrame123, currentState);
            }
            nextFrame = due;
        }
        // The EGL context was created and used on this render thread, so it
        // must also be released here when the service loop stops.
        if (modelWorldGl != null) {
            modelWorldGl.release();
            modelWorldGl = null;
        }
    }

    private void applyFrameConfiguration(JSONObject currentState) {
        int requestedMapFps = Math.max(2, Math.min(5, currentState.optInt("hudMapFps", 5)));
        mapFrameIntervalMs = Math.max(200L, 1000L / requestedMapFps);
        jpegQuality = Math.max(20, Math.min(95, currentState.optInt("hudJpegQuality", 55)));
        configuredDayBrightness = Math.max(1,
                Math.min(100, currentState.optInt("hudDayBrightness", 65)));
        configuredNightBrightness = Math.max(1,
                Math.min(100, currentState.optInt("hudNightBrightness", 35)));
        configuredTheme = Math.max(0, Math.min(2, currentState.optInt("hudTheme", 0)));
        configuredLanguage = Math.max(0, Math.min(1, currentState.optInt("hudLanguage", 0)));
        configuredRadarInfo = Math.max(0, Math.min(4, currentState.optInt("hudRadarInfo", 4)));
        configuredScreenMode = Math.max(1, Math.min(3, currentState.optInt("hudScreenMode", 1)));
        configuredInfoBox = Math.max(1, Math.min(3, currentState.optInt("hudInfoBox", 1)));
        int requestedOrientation = currentState.optInt("hudOrientation", configuredOrientation) == 2 ? 2 : 0;
        boolean requestedMirror = currentState.optInt("hudMirror", configuredMirror ? 1 : 0) != 0;
        if (requestedOrientation != configuredOrientation) {
            configuredOrientation = requestedOrientation;
            AppPrefs.setOrientation(this, requestedOrientation);
        }
        if (requestedMirror != configuredMirror) {
            configuredMirror = requestedMirror;
            AppPrefs.setMirror(this, requestedMirror);
        }
        configuredOutputMode = Math.max(1, Math.min(3, currentState.optInt("hudOutputMode", 1)));
        tmapIconEnabled = currentState.optInt("hudTmapIcon", 0) != 0;
        junctionMode = Math.max(0, Math.min(2, currentState.optInt("hudJunction", 2)));
        configuredLayoutMode = Math.max(1, Math.min(2, currentState.optInt("hudLayoutMode", 1)));
        // EON 패킷 전(키 없음)에는 마지막 값을 유지한다(부팅 직후 주행모드가 잠깐 보이던 문제).
        boolean requestedNavi = currentState.optInt("hudNaviLayout", configuredNaviLayout ? 1 : 0) == 1;
        if (requestedNavi != configuredNaviLayout) {
            configuredNaviLayout = requestedNavi;
            AppPrefs.setNaviLayout(this, requestedNavi);
        }
    }

    private boolean ensureUsbReady(long now) {
        // A powered hub leaves TURZX enumerated while the S9 reboots. Never open
        // that stale session until the boot worker has unbound/rebound it.  The
        // time-based delay alone had a narrow race at its deadline and allowed
        // a half-scale frame to flash in the top-left corner.
        if (bootUsbHostRecoveryRunning.get() && !bootUsbPreparationDone.get()) {
            return false;
        }
        if (now < nextUsbAttemptElapsed) {
            return display.isOpen();
        }
        nextUsbAttemptElapsed = now + 1000L;
        try {
            int openBefore = display.openCount();
            if (!display.openOrRequestPermission()) {
                usbStatus = "휴대폰 HUD 실행 · " + display.describeStatus()
                        + (usbDiag.isEmpty() ? "" : " · " + usbDiag);
                usbConnected = false;
                usbError = false;
                recoverStalledOpen(now);
                return false;
            }
            int openAfter = display.openCount();
            lastReconnectElapsed = SystemClock.elapsedRealtime();
            usbStatus = "휴대폰 HUD + 외부 USB " + openAfter + "대 연결됨 · "
                    + display.describeStatus();
            usbDiag = "";
            usbConnected = true;
            usbError = false;
            // Clear any incomplete/stale decoder surface before the first HUD
            // frame of every newly opened USB session.
            if (openAfter > openBefore) {
                usbNeedsPrimeFrame = true;
                appliedBrightness = -1;
            }
            if (openAfter > openBefore) {
                HudDiagnostics.log("usb-open device=" + display.deviceNameOrNull());
                disableUsbPowerSaving();
            }
            return true;
        } catch (Exception e) {
            handleUsbError(e);
            return false;
        }
    }

    /**
     * openDevice/claimInterface 실패는 예외가 아니라 false 로 돌아오므로
     * handleUsbError() 를 타지 않는다. 그래서 clearHalt·포트 재바인딩 같은
     * 복구가 하나도 돌지 않은 채 1초마다 같은 실패만 반복하게 된다.
     * 여기서 그 구멍을 메운다. usbErrorStreak 는 건드리지 않으므로 프레임이
     * 250ms 로 떨어지는 부작용은 생기지 않는다.
     */
    private void recoverStalledOpen(long now) {
        if (display.openFailureStreak() < USB_OPEN_STALL_ATTEMPTS) {
            return;
        }
        if (now < nextOpenStallRecoverElapsed) {
            return;
        }
        nextOpenStallRecoverElapsed = now + USB_OPEN_STALL_COOLDOWN_MS;
        HudDiagnostics.log("usb-open-stall streak=" + display.openFailureStreak() + " port-reset");
        usbStatus = "휴대폰 HUD 실행 · USB 포트 재바인딩 시도";
        scheduleUsbPortReset(display.deviceNameOrNull(),
                "USB 재바인딩 실패 · 자동 재시도");
    }

    /**
     * 앞차를 자차와 같은 그림으로 그린다. info = {중심 x, 접지 y, 폭}.
     * 원근 축소는 GL 이 계산한 폭을 그대로 쓰고, 높이는 그림 비율로 맞춘다.
     */
    private void drawLeadSprite(Canvas c, Paint p, float[] info,
                                float alpha, boolean braking, boolean vision) {
        float width = info[2];
        if (width < 6f || egoCar == null || egoCar.isRecycled()) {
            return;
        }
        float height = egoCar.getHeight() * width / egoCar.getWidth();
        float left = info[0] - width * 0.5f;
        float bottom = info[1];
        int sourceColor = vision
                ? (frameDark ? Color.rgb(65, 157, 255) : Color.rgb(0, 82, 255))
                : Color.rgb(255, 175, 3);
        p.setShader(null);
        p.setColorFilter(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(sourceColor);
        p.setAlpha(Math.max(0, Math.min(255, Math.round(alpha * 88f))));
        scratchRect.set(left - width * 0.10f, bottom - height * 0.08f,
                left + width * 1.10f, bottom + height * 0.15f);
        c.drawOval(scratchRect, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.4f, width * 0.034f));
        p.setAlpha(Math.max(0, Math.min(255, Math.round(alpha * 240f))));
        scratchRect.set(left - 1.5f, bottom - height - 1f, left + width + 1.5f, bottom + 1.5f);
        c.drawRoundRect(scratchRect, 2f, 2f, p);
        p.setStyle(Paint.Style.FILL);
        scratchRect.set(left, bottom - height, left + width, bottom);
        p.setShader(null);
        // 앞차는 자차와 같은 그림을 쓰므로 채도를 빼고 살짝 어둡게 해서 구분한다.
        p.setColorFilter(vision ? visionLeadTint : leadTint);
        p.setFilterBitmap(true);
        p.setAlpha(Math.max(0, Math.min(255, Math.round(alpha * 255f))));
        c.drawBitmap(egoCar, null, scratchRect, p);
        p.setColorFilter(null);
        if (braking) {
            // 제동 중이면 뒷면 좌우에 붉은 표시. 그림 자체에는 등이 없다.
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.rgb(255, 55, 62));
            p.setAlpha(Math.max(0, Math.min(255, Math.round(alpha * 245f))));
            float lampW = width * 0.20f;
            float lampH = Math.max(1.5f, height * 0.16f);
            float lampY = bottom - height * 0.34f;
            c.drawRect(left + width * 0.10f, lampY,
                    left + width * 0.10f + lampW, lampY + lampH, p);
            c.drawRect(left + width * 0.90f - lampW, lampY,
                    left + width * 0.90f, lampY + lampH, p);
        }
        p.setAlpha(255);
    }


    /** Primary lead distance, placed beside the vehicle without source text. */
    private void drawLeadSourceLabel(Canvas c, Paint p, float[] info,
                                     float distance, float alpha, boolean vision) {
        float width = info[2];
        if (width < 8f || alpha <= 0f || !Float.isFinite(distance) || distance < 2f
                || egoCar == null || egoCar.isRecycled()) {
            return;
        }
        String distanceLabel = Integer.toString(Math.round(distance));
        String distanceUnit = "m";
        float textSize = Math.max(21f, Math.min(29f, width * 0.66f));
        float unitSize = textSize * 0.55f;
        float carHeight = egoCar.getHeight() * width / egoCar.getWidth();
        float carTop = info[1] - carHeight;
        p.setShader(null);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(textSize);
        float numberWidth = p.measureText(distanceLabel);
        p.setTextSize(unitSize);
        float unitWidth = p.measureText(distanceUnit);
        float unitGap = Math.max(2f, textSize * 0.10f);
        float labelWidth = numberWidth + unitGap + unitWidth;
        float carLeft = info[0] - width * 0.5f;
        float carRight = info[0] + width * 0.5f;
        float sideGap = Math.max(26f, width * 0.50f);
        boolean placeRight = carRight + sideGap + labelWidth <= DRIVE_W - 7f;
        float textX = placeRight ? carRight + sideGap : carLeft - sideGap - labelWidth;
        p.setTextAlign(Paint.Align.LEFT);
        float distanceBaseline = Math.max(textSize + 3f, carTop + textSize);
        int sourceColor = vision
                ? (frameDark ? Color.rgb(65, 157, 255) : Color.rgb(0, 82, 255))
                : Color.rgb(255, 175, 3);
        int drawAlpha = Math.max(0, Math.min(255, Math.round(alpha * 245f)));
        int textColor = frameDark ? Color.WHITE : Color.rgb(15, 20, 26);
        int outlineColor = frameDark ? Color.rgb(8, 12, 18) : Color.WHITE;

        // The connector follows the same EON source flag as the vehicle outline.
        p.setStyle(Paint.Style.STROKE);
        p.setColor(sourceColor);
        p.setAlpha(drawAlpha);
        p.setStrokeWidth(1.4f);
        float direction = placeRight ? 1f : -1f;
        float lineStartX = placeRight ? carRight : carLeft;
        float lineEndX = placeRight ? textX - 4f : textX + labelWidth + 4f;
        float lineY = distanceBaseline - textSize * 0.35f;
        float elbowX = lineEndX - direction * 9f;
        c.drawLine(lineStartX, info[1] - carHeight * 0.25f, elbowX, lineY, p);
        c.drawLine(elbowX, lineY, lineEndX, lineY, p);

        p.setTextSize(textSize);
        p.setAlpha(drawAlpha);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.8f, textSize * 0.16f));
        p.setColor(outlineColor);
        c.drawText(distanceLabel, textX, distanceBaseline, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(textColor);
        c.drawText(distanceLabel, textX, distanceBaseline, p);
        p.setTextSize(unitSize);
        float unitX = textX + numberWidth + unitGap;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.2f, unitSize * 0.14f));
        p.setColor(outlineColor);
        c.drawText(distanceUnit, unitX, distanceBaseline, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(textColor);
        c.drawText(distanceUnit, unitX, distanceBaseline, p);
        p.setStrokeWidth(1f);
        p.setAlpha(255);
    }

    private void sendUsbFrame(Bitmap frame, Bitmap frame123, JSONObject currentState) {
        synchronized (usbSessionGate) {
            // Recheck at the final output boundary. A late boot broadcast can
            // start preparation after the render loop passed ensureUsbReady().
            if (bootUsbHostRecoveryRunning.get() && !bootUsbPreparationDone.get()) {
                return;
            }
            sendUsbFrameUnderGate(frame, frame123, currentState);
        }
    }

    private void sendUsbFrameUnderGate(Bitmap frame, Bitmap frame123, JSONObject currentState) {
        try {
            // 밝기보다 primer 를 먼저 보낸다. 새로 연결된 패널은 primer 두 장 전에는 밝기
            // 명령을 놓치고 기본(밝은) 값으로 남는데, 앱은 보냈다고 여겨 다시 보내지 않았다
            // (2026-10-24: 주행 중 설정을 바꾸면 먹히고, 다음 주행·재연결 때는 다시 밝아짐).
            if (usbNeedsPrimeFrame) {
                Bitmap primerLogFrame = frame != null ? frame : frame123;
                HudDiagnostics.log("usb-primer bitmap=" + primerLogFrame.getWidth() + "x"
                        + primerLogFrame.getHeight() + " density=" + primerLogFrame.getDensity());
                int primerBrightness = Math.max(0, Math.min(100, currentState.optInt("hudBrightness", 0)));
                if (primerBrightness == 0) {
                    primerBrightness = darkTheme() ? configuredNightBrightness : configuredDayBrightness;
                }
                sendUsbPrimerFrame(frame, frame123, primerBrightness);
                usbNeedsPrimeFrame = false;
                HudDiagnostics.log("usb-primer complete");
            }

            int requestedBrightness = Math.max(0,
                    Math.min(100, currentState.optInt("hudBrightness", 0)));
            if (requestedBrightness == 0) {
                requestedBrightness = darkTheme()
                        ? configuredNightBrightness : configuredDayBrightness;
            }
            long now = SystemClock.elapsedRealtime();
            if (requestedBrightness != pendingBrightness) {
                pendingBrightness = requestedBrightness;
                pendingBrightnessSince = now;
            }
            if (requestedBrightness != appliedBrightness) {
                // 연결 직후(appliedBrightness < 1)는 바로, 그 뒤에는 터널 출입처럼 짧게
                // 오가는 변화는 무시하고 자리 잡은 값만 한 번의 명령으로 보낸다.
                boolean settled = now - pendingBrightnessSince >= BRIGHTNESS_SETTLE_MS;
                boolean gapOk = now - lastBrightnessStepElapsed >= BRIGHTNESS_CMD_GAP_MS;
                if (appliedBrightness < 1 || (settled && gapOk)) {
                    display.setBrightness(requestedBrightness);
                    appliedBrightness = requestedBrightness;
                    lastBrightnessStepElapsed = now;
                    HudDiagnostics.log("usb-brightness " + requestedBrightness);
                }
            }

            long encStart = SystemClock.elapsedRealtime();
            usbFailEncStart = encStart;
            usbFailWriteStart = 0L;
            byte[] jpeg = encodeUsbJpeg(frame, jpegOut);
            byte[] jpeg123 = encodeUsbJpeg(frame123, jpegOut123);
            long writeStart = SystemClock.elapsedRealtime();
            usbFailWriteStart = writeStart;
            display.sendJpegs(jpeg, jpeg123);
            lastJpegBytes = (jpeg == null ? 0 : jpeg.length)
                    + (jpeg123 == null ? 0 : jpeg123.length);
            lastJpegSentElapsed = SystemClock.elapsedRealtime();
            int slot = usbTraceCount++ % USB_TRACE_SIZE;
            usbTraceStart[slot] = encStart;
            usbTraceEncMs[slot] = (int) (writeStart - encStart);
            usbTraceWriteMs[slot] = (int) (lastJpegSentElapsed - writeStart);
            usbTraceBytes[slot] = lastJpegBytes;
            usbTraceAckMs[slot] = display.lastAckMs();
            usbFailEncStart = 0L;
            usbConnected = true;
            usbError = false;
            // A single good frame after reopening does not prove the link is
            // stable. The old immediate reset kept the counter at one forever,
            // so its slowdown/reset protection could never activate.
            if (usbErrorStreak > 0 && lastUsbErrorElapsed > 0L
                    && lastJpegSentElapsed - lastUsbErrorElapsed >= USB_ERROR_STABLE_RESET_MS) {
                usbErrorStreak = 0;
                lastUsbErrorElapsed = 0L;
            }

            if (display.closeUnresponsive(15000L)) {
                HudDiagnostics.log("usb-unresponsive silence>15s close");
                usbStatus = "패널 무응답 · 재초기화 (휴대폰 HUD 정상)";
                appliedBrightness = -1;
                usbErrorStreak++;
                lastUsbErrorElapsed = SystemClock.elapsedRealtime();
                nextUsbAttemptElapsed = SystemClock.elapsedRealtime() + 600L;
            }
        } catch (Exception e) {
            handleUsbError(e);
        }
    }

    /** 패널용 JPEG: USB_JPEG_LIMIT 를 넘으면 화질을 낮춰 다시 인코딩한다. */
    private byte[] encodeUsbJpeg(Bitmap frame, ByteArrayOutputStream output) {
        if (frame == null) return null;
        int jpegLimit = PhoneName.isS20(Build.MODEL) ? S20_USB_JPEG_LIMIT : USB_JPEG_LIMIT;
        int raiseBelow = PhoneName.isS20(Build.MODEL)
                ? S20_USB_JPEG_RAISE_BELOW : USB_JPEG_RAISE_BELOW;
        int start = Math.min(jpegQuality, usbQualityCap);
        int q = start;
        byte[] jpeg = encodeJpeg(frame, output, q);
        while (jpeg.length > jpegLimit && q > USB_JPEG_MIN_QUALITY) {
            q = Math.max(USB_JPEG_MIN_QUALITY, q - 8);
            jpeg = encodeJpeg(frame, output, q);
        }
        long now = SystemClock.elapsedRealtime();
        if (q < start) {
            usbQualityCap = q;
            usbQualityRaiseElapsed = now + 5000L;
            if (now - usbQualityLogElapsed >= 30000L) {
                usbQualityLogElapsed = now;
                HudDiagnostics.log("usb-jpeg-cap q=" + q + " size=" + jpeg.length);
            }
        } else if (jpeg.length < raiseBelow && usbQualityCap < jpegQuality
                && now >= usbQualityRaiseElapsed) {
            usbQualityCap = Math.min(jpegQuality, usbQualityCap + 2);
            usbQualityRaiseElapsed = now + 5000L;
        }
        recentJpegSizes[recentJpegCount++ % recentJpegSizes.length] = jpeg.length;
        return jpeg;
    }

    /** 최근 패널 JPEG 크기(오래된 것부터). 쓰기 실패 로그에 붙인다. */
    private String recentJpegSizesText() {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(recentJpegCount, recentJpegSizes.length);
        for (int i = recentJpegCount - n; i < recentJpegCount; i++) {
            if (sb.length() > 0) sb.append(',');
            sb.append(recentJpegSizes[i % recentJpegSizes.length]);
        }
        return sb.toString();
    }

    private static byte[] encodeJpeg(Bitmap frame, ByteArrayOutputStream output, int quality) {
        if (frame == null) return null;
        output.reset();
        frame.compress(Bitmap.CompressFormat.JPEG, quality, output);
        return output.toByteArray();
    }

    /** Prime the decoder at native size without flashing a synthetic black frame. */
    private void sendUsbPrimerFrame(Bitmap frame, Bitmap frame123, int brightness) throws Exception {
        // A newly enumerated TURZX needs two correctly sized JPEGs before its
        // decoder is reliable. Use the already rendered HUD for both: a black
        // wake frame made every automatic recovery visible to the driver even
        // though the content itself had remained available throughout.
        byte[] legacyPrimer = display.isLegacyOpen() && frame != null
                ? encodeJpeg(frame, jpegOut, 40) : null;
        byte[] widePrimer = display.isWideOpen() && frame123 != null
                ? encodeJpeg(frame123, jpegOut123, 40) : null;
        display.sendJpegs(legacyPrimer, widePrimer);
        SystemClock.sleep(USB_PRIMER_WARMUP_MS);
        display.sendJpegs(legacyPrimer, widePrimer);
        // 재연결 직후 패널은 기본(밝은) 밝기다. 두 번째 준비 화면 바로 뒤에 밝기를 먼저 보내
        // 아래 대기(USB_PRIMER_SETTLE_MS) 동안 밝게 보이지 않게 한다(2026-10-27). 패널이 이 명령을
        // 놓쳐도 대기 뒤 평소 경로가 한 번 더 보낸다.
        if (brightness > 0) {
            try {
                display.setBrightness(brightness);
            } catch (Exception ignored) {
                // 평소 경로에서 다시 보낸다.
            }
        }
        // "첫 연결만 길게" 로 했다가, 부팅 초반(네비 동기화·GL 재시도 등이
        // 몰리는 구간)에 두 번째 재연결이 한 번 더 일어나면서 그 재연결엔
        // 0.2초로는 부족해 다시 화면이 구석에 박히는 게 재현됐다. 재연결
        // 빈도가 낮은 한(정상 주행 중엔 USB가 계속 붙어있음), 매번 2초 주는
        // 쪽이 화면이 깨지는 것보다 낫다 — 모든 연결에 동일하게 적용한다.
        SystemClock.sleep(USB_PRIMER_SETTLE_MS);
    }

    /**
     * 실패 직전 USB_TRACE_WINDOW_MS 동안 성공한 프레임 요약. gap = 인코딩 시작 간격,
     * enc = JPEG 인코딩, write = USB 쓰기(ms). fail = 실패한 프레임의 인코딩·쓰기 시간.
     */
    private String usbTraceSummary(long now) {
        int n = 0;
        long gapSum = 0L, gapMax = 0L, encSum = 0L, encMax = 0L, writeSum = 0L, writeMax = 0L;
        long previous = -1L;
        StringBuilder lastWrites = new StringBuilder();
        StringBuilder lastAcks = new StringBuilder();
        int ackSeen = 0;
        long ackSum = 0L, ackMax = 0L;
        int first = Math.max(0, usbTraceCount - USB_TRACE_SIZE);
        for (int i = first; i < usbTraceCount; i++) {
            int slot = i % USB_TRACE_SIZE;
            long start = usbTraceStart[slot];
            if (now - start > USB_TRACE_WINDOW_MS) {
                continue;
            }
            if (previous >= 0L) {
                long gap = start - previous;
                gapSum += gap;
                gapMax = Math.max(gapMax, gap);
            }
            previous = start;
            encSum += usbTraceEncMs[slot];
            encMax = Math.max(encMax, usbTraceEncMs[slot]);
            writeSum += usbTraceWriteMs[slot];
            writeMax = Math.max(writeMax, usbTraceWriteMs[slot]);
            if (usbTraceAckMs[slot] >= 0) {
                ackSeen++;
                ackSum += usbTraceAckMs[slot];
                ackMax = Math.max(ackMax, usbTraceAckMs[slot]);
            }
            if (i >= usbTraceCount - 8) {
                if (lastWrites.length() > 0) lastWrites.append(',');
                lastWrites.append(usbTraceWriteMs[slot]);
                if (lastAcks.length() > 0) lastAcks.append(',');
                lastAcks.append(usbTraceAckMs[slot]);
            }
            n++;
        }
        String fail = usbFailEncStart <= 0L ? "-"
                : (usbFailWriteStart > 0L
                        ? (usbFailWriteStart - usbFailEncStart) + "/" + (now - usbFailWriteStart)
                        : (now - usbFailEncStart) + "/-");
        long sinceLast = previous >= 0L ? now - previous : -1L;
        return "n=" + n
                + " gap=" + (n > 1 ? gapSum / (n - 1) : -1) + "/" + gapMax
                + " enc=" + (n > 0 ? encSum / n : -1) + "/" + encMax
                + " write=" + (n > 0 ? writeSum / n : -1) + "/" + writeMax
                + " last_write=" + lastWrites
                + " ack=" + (ackSeen > 0 ? ackSum / ackSeen : -1) + "/" + ackMax
                + " ack_seen=" + ackSeen + "/" + n
                + " last_ack=" + lastAcks
                + " ack_miss_total=" + display.ackMisses()
                + " since_last=" + sinceLast
                + " fail_enc/write=" + fail
                + " fps_ms=" + frameIntervalMs
                + String.format(Locale.US, " cpu=%.0f temp=%.1f",
                        freshStat(s9CpuPercent, s9CpuSampleElapsed, now),
                        freshStat(s9TempC, s9TempSampleElapsed, now));
    }

    /** 패널을 열 때마다(재연결 포함) USB 절전을 끄고 결과를 남긴다. 렌더 스레드 밖에서. */
    private void disableUsbPowerSaving() {
        Thread worker = new Thread(() -> {
            String out = UsbPortReset.disablePowerSaving();
            if (out == null) {
                HudDiagnostics.log("usb-power no root");
                return;
            }
            int lines = 0;
            for (String line : out.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                HudDiagnostics.log("usb-power " + trimmed);
                if (++lines >= 6) break;
            }
            if (lines == 0) HudDiagnostics.log("usb-power device not found");
        }, "hud-usb-power");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 실패 순간 패널이 USB 장치 목록에 남아 있는지와 커널 USB 메시지 끝부분을 남긴다.
     * "USB disconnect" 가 찍히면 연결이 잠깐 끊긴 것(전원·배선), 장치가 그대로면 패널/USB
     * 컨트롤러 응답 문제로 나눠 볼 수 있다(2026-10-26: 부하 없이 쓰기만 1ms/1.4s 만에 실패).
     * su 왕복은 렌더 스레드 밖에서 하고, 오류 한 번에 한 번만 읽는다.
     */
    private void logUsbFailureContext() {
        boolean present;
        try {
            present = hasTurzxUsbDevice();
        } catch (Throwable t) {
            present = false;
        }
        HudDiagnostics.log("usb-fail-device present=" + present);
        Thread worker = new Thread(() -> {
            Process process = null;
            try {
                process = Runtime.getRuntime().exec(new String[] {"su", "-c",
                        "dmesg | grep -iE 'usb|dwc3|xhci|hub' | tail -n 12"});
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream()));
                String line;
                int count = 0;
                while ((line = reader.readLine()) != null && count < 12) {
                    HudDiagnostics.log("usb-kmsg " + line.trim());
                    count++;
                }
                if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
                if (count == 0) HudDiagnostics.log("usb-kmsg (none)");
            } catch (Throwable t) {
                HudDiagnostics.log("usb-kmsg read failed " + t.getClass().getSimpleName());
                if (process != null) process.destroyForcibly();
            }
        }, "hud-usb-kmsg");
        worker.setDaemon(true);
        worker.start();
    }

    private void handleUsbError(Exception e) {
        HudDiagnostics.log("usb-error " + safeMessage(e) + " recent=" + recentJpegSizesText()
                + " q=" + Math.min(jpegQuality, usbQualityCap));
        HudDiagnostics.log("usb-pre-error " + usbTraceSummary(SystemClock.elapsedRealtime()));
        usbFailEncStart = 0L;
        logUsbFailureContext();
        usbConnected = false;
        usbError = true;
        usbNeedsPrimeFrame = true;
        usbErrorStreak++;
        lastUsbErrorElapsed = SystemClock.elapsedRealtime();
        appliedBrightness = -1;
        // On the S20 the observed failure is a DWC3 OUT timeout after the first
        // 16 KiB of a frame. A software close/open reconnects briefly but the
        // panel then goes silent and forces the same port reset 15 seconds
        // later. Reset immediately so one fault produces one short recovery.
        boolean resetImmediately = PhoneName.isS20(Build.MODEL);
        if (resetImmediately) {
            usbStatus = "USB 복구 중 · 휴대폰 HUD는 계속 실행";
            scheduleUsbPortReset(display.deviceNameOrNull(),
                    "USB 오류 · " + safeMessage(e) + " (휴대폰 HUD 정상)");
        } else {
            display.recoverAfterError();
            display.close();
            nextUsbAttemptElapsed = SystemClock.elapsedRealtime() + 500L;
            if (usbErrorStreak >= USB_RESET_AFTER_ERRORS) {
                usbStatus = "USB 복구 중 · 휴대폰 HUD는 계속 실행";
                scheduleUsbPortReset(display.deviceNameOrNull(),
                        "USB 오류 · " + safeMessage(e) + " (휴대폰 HUD 정상)");
            } else {
                usbStatus = "USB 오류 · " + safeMessage(e) + " (휴대폰 HUD 정상)";
            }
        }
        if (usbErrorStreak >= USB_SLOWDOWN_AFTER_ERRORS && frameIntervalMs < 250L) {
            frameIntervalMs = 250L;
        }
    }

    /**
     * sysfs unbind/bind includes sleeps and a root round trip. Keep it entirely
     * off the render thread so the S9 preview and telemetry continue updating.
     */
    private void scheduleUsbPortReset(String deviceName, String failureStatus) {
        if (!running.get() || !usbPortResetRunning.compareAndSet(false, true)) {
            return;
        }
        if (display != null) display.reset();
        nextUsbAttemptElapsed = SystemClock.elapsedRealtime() + 14_000L;
        Thread worker = new Thread(() -> {
            boolean reset = false;
            try {
                if (running.get()) reset = UsbPortReset.resetPort(deviceName);
            } finally {
                if (display != null) display.reset();
                usbNeedsPrimeFrame = true;
                appliedBrightness = -1;
                if (running.get()) {
                    // 재바인딩 직후 패널이 아직 안 잡혔으면 open 이 실패하고 1초 뒤 다시
                    // 시도하므로 길게 기다릴 필요가 없다(2026-10-26: 2.5초 → 1초).
                    nextUsbAttemptElapsed = SystemClock.elapsedRealtime()
                            + 1000L;
                    usbStatus = reset
                            ? "USB 재바인딩 완료 · 패널 재연결 대기"
                            : failureStatus;
                }
                usbPortResetRunning.set(false);
            }
        }, "hud-usb-recovery");
        usbRecoveryThread = worker;
        worker.start();
    }

    private static String safeMessage(Exception error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.trim().isEmpty()
                ? (error == null ? "알 수 없음" : error.getClass().getSimpleName())
                : message;
    }

    // ── 렌더 ──────────────────────────────────────────────────────────────

    /**
     * 세로 방향 출력 버퍼를 한 번만 잡고 계속 재사용한다. 회전/미러는
     * 캔버스 행렬로 처리하므로 v0.18 처럼 회전 복사본을 새로 만들 필요가 없다.
     */
    private Canvas beginUsbFrame() {
        if (outFrame == null || outFrame.isRecycled()) {
            outFrame = HudPixelBuffer.create(LEGACY_HEIGHT, WIDTH);
            outCanvas = new Canvas(outFrame);
            HudDiagnostics.log("usb-buffer=" + LEGACY_HEIGHT + "x" + WIDTH + " density=" + outFrame.getDensity());
        }
        outMatrix.reset();
        outMatrix.setScale(configuredMirror ? -1f : 1f, 1f);
        outMatrix.postRotate(configuredOrientation == 2 ? 90f : -90f);
        scratchRect.set(0f, 0f, WIDTH, LEGACY_HEIGHT);
        outMatrix.mapRect(scratchRect);
        outMatrix.postTranslate(-scratchRect.left, -scratchRect.top);
        outCanvas.setMatrix(outMatrix);
        return outCanvas;
    }

    /** 12.3인치 패널의 네이티브 720x1920 세로 전송 버퍼. */
    private Canvas beginUsbFrame123() {
        if (outFrame123 == null || outFrame123.isRecycled()) {
            outFrame123 = HudPixelBuffer.create(HEIGHT_123, WIDTH);
            outCanvas123 = new Canvas(outFrame123);
            HudDiagnostics.log("usb-12.3-buffer=" + HEIGHT_123 + "x" + WIDTH
                    + " density=" + outFrame123.getDensity());
        }
        outMatrix.reset();
        outMatrix.setScale(configuredMirror ? -1f : 1f, 1f);
        outMatrix.postRotate(configuredOrientation == 2 ? 90f : -90f);
        scratchRect.set(0f, 0f, WIDTH, HEIGHT_123);
        outMatrix.mapRect(scratchRect);
        outMatrix.postTranslate(-scratchRect.left, -scratchRect.top);
        outCanvas123.setMatrix(outMatrix);
        return outCanvas123;
    }

    /** USB 회전 전의 논리 가로 프레임. 화면 출력용이 아니다. */
    private Canvas beginPhoneFrame() {
        if (phoneFrame == null || phoneFrame.isRecycled()) {
            phoneFrame = HudPixelBuffer.create(WIDTH, HEIGHT);
            phoneCanvas = new Canvas(phoneFrame);
            HudDiagnostics.log("logical-buffer=" + WIDTH + "x" + HEIGHT + " density=" + phoneFrame.getDensity());
        }
        phoneCanvas.setMatrix(null);
        return phoneCanvas;
    }

    private void clearPhoneFrame() {
        synchronized (phoneFrameLock) {
            Canvas c = beginPhoneFrame();
            c.drawColor(Color.BLACK);
            lastRenderedDark = -1;
            themeFadeStartElapsed = 0L;
        }
    }

    /** 패널을 끌 때 보내는 검은 프레임 한 장. */
    private void sendBlankFrame() throws Exception {
        Canvas c = beginUsbFrame();
        c.setMatrix(null);
        c.drawColor(Color.BLACK);
        Canvas c123 = beginUsbFrame123();
        c123.setMatrix(null);
        c123.drawColor(Color.BLACK);
        byte[] jpeg = display.isLegacyOpen() ? encodeJpeg(outFrame, jpegOut, 40) : null;
        byte[] jpeg123 = display.isWideOpen() ? encodeJpeg(outFrame123, jpegOut123, 40) : null;
        display.sendJpegs(jpeg, jpeg123);
        lastJpegBytes = (jpeg == null ? 0 : jpeg.length)
                + (jpeg123 == null ? 0 : jpeg123.length);
    }

    private Bitmap renderUsbFromPhone() {
        Canvas c = beginUsbFrame();
        HudPixelBuffer.copy(c, phoneFrame, usbLogicalFrameBounds, phonePreviewPaint);
        return outFrame;
    }

    /** 1920x720 논리 화면을 그대로 보낸다. */
    private Bitmap renderUsb123FromPhone() {
        Canvas c = beginUsbFrame123();
        c.setMatrix(null);
        c.drawColor(Color.BLACK);
        c = beginUsbFrame123();
        HudPixelBuffer.copy(c, phoneFrame, usb123LogicalFrameBounds, phonePreviewPaint);
        return outFrame123;
    }

    private void renderPhone(JSONObject s, Bitmap map, Bitmap tbtCurrent,
                             Bitmap tbtNext, Bitmap lane, Bitmap trafficSignal) {
        Canvas c = beginPhoneFrame();
        // 주/야 테마가 바뀌는 순간 직전 프레임(아직 phoneFrame 에 남아 있음)을
        // 보관해 두고, 새 프레임 위에 THEME_FADE_MS 동안 점점 투명하게 겹친다.
        int dark = darkTheme() ? 1 : 0;
        long now = SystemClock.elapsedRealtime();
        if (lastRenderedDark >= 0 && dark != lastRenderedDark) {
            if (themeFadeFrame == null || themeFadeFrame.isRecycled()) {
                themeFadeFrame = HudPixelBuffer.create(WIDTH, HEIGHT);
                themeFadeCanvas = new Canvas(themeFadeFrame);
            }
            themeFadeCanvas.drawBitmap(phoneFrame, 0f, 0f, null);
            themeFadeStartElapsed = now;
        }
        drawFrame(c, s, map, tbtCurrent, tbtNext, lane, trafficSignal);
        lastRenderedDark = frameDark ? 1 : 0;
        if (themeFadeStartElapsed != 0L) {
            long age = now - themeFadeStartElapsed;
            if (age >= THEME_FADE_MS || themeFadeFrame == null || themeFadeFrame.isRecycled()) {
                themeFadeStartElapsed = 0L;
            } else {
                c.setMatrix(null);
                themeFadePaint.setAlpha(Math.round(255f * (1f - (float) age / THEME_FADE_MS)));
                c.drawBitmap(themeFadeFrame, 0f, 0f, themeFadePaint);
            }
        }
    }

    private void drawFrame(Canvas c, JSONObject s, Bitmap map,
                           Bitmap tbtCurrent, Bitmap tbtNext, Bitmap lane,
                           Bitmap trafficSignal) {
        Paint p = paint;
        p.reset();
        p.setAntiAlias(true);
        frameDark = darkTheme();
        c.drawColor(Color.rgb(5, 8, 12));

        // 네비모드는 지도 화면(SCREEN MODE 1)일 때만. 디버그·주행리포트는 기존 배치.
        naviLayout = configuredNaviLayout && configuredScreenMode != 2 && configuredScreenMode != 3;
        if (naviLayout) {
            // 지도가 맨 아래, 그 위에 게이지·EON 박스, 그 위에 회전 안내·도착정보.
            drawMapImage(c, p, s, map);
            drawNaverMapCar(c, p, s, mapForLayout(map));
            int drivingSave = c.save();
            drawDriving(c, p, s);
            c.restoreToCount(drivingSave);
            drawNaviRain(c, p);
            drawMapOverlays(c, p, s, lane, trafficSignal);
            drawNaviCongestion(c, p, s);
            drawNaviNoo(c, p, s);
            drawNaviWeatherPanel(c, p, s);
            drawNaviJunctionPopup(c, p, s);
            applyThemeOverlay(c, p);
            drawGearPopup(c, p, NAVI_MAP_RIGHT / 2f);
            drawOemWarningPopup(c, p, s);
            return;
        }

        drawDriving(c, p, s);

        if (configuredLayoutMode == 1) {
            JSONObject l = layout(s);
            int save = beginElement(c, l, "system", 1824f, 231f);
            if (configuredOutputMode == 3) {
                drawS9Remote(c, p);
            } else if (configuredOutputMode == 2) {
                drawSystemDebug(c, p, s);
            } else {
                drawSystem(c, p, s);
            }
            c.restoreToCount(save);
        }

        if (configuredScreenMode == 2) {
            drawDebugRight(c, p, s);
        } else if (configuredScreenMode == 3) {
            drawTripRight(c, p, s);
        } else {
            drawMap(c, p, s, map, tbtCurrent, tbtNext, lane, trafficSignal);
        }
        applyThemeOverlay(c, p);
        drawGearPopup(c, p, WIDTH / 2f);
        // 순정 계기판 경고는 주행패널 오른쪽 EON HUD 박스 자리에 흰색 팝업으로 덮는다.
        // 야간 지도 마스크 뒤에 그려 항상 선명한 흰색을 유지한다.
        drawOemWarningPopup(c, p, s);
    }

    /**
     * EON drawTextAnim: 기어가 바뀌면 새 기어가 화면 가운데 아래쪽에 크게(EON 350px, 1080 높이
     * 기준) 0.3초 떠 있다가 1초 동안 기어칸으로 날아가며 작아진다. 처음 0.3초는 검은 그림자로 강조.
     */
    private void drawGearPopup(Canvas c, Paint p, float centerX) {
        if (gearAnimStart == 0L || gearAnimText.isEmpty()) return;
        long elapsed = SystemClock.elapsedRealtime() - gearAnimStart;
        if (elapsed >= 1300L) {
            gearAnimStart = 0L;
            return;
        }
        float t = Math.min(1f, (1300L - elapsed) / 1000f);   // 1 = 시작, 0 = 도착
        float startY = HEIGHT * (1080f - 400f) / 1080f;
        float startSize = 350f * HEIGHT / 1080f;
        float x = centerX * t + gearAnimX * (1f - t);
        float y = startY * t + gearAnimY * (1f - t);
        float size = startSize * t + gearAnimSize * (1f - t);
        if (size < 1f) return;
        p.setShader(null);
        p.setColorFilter(null);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(size);
        p.setTextAlign(Paint.Align.CENTER);
        if (elapsed < 300L) {
            p.setColor(Color.argb(200, 0, 0, 0));
            c.drawText(gearAnimText, x + 3f, y + 4f, p);
        }
        p.setColor(Color.WHITE);
        c.drawText(gearAnimText, x, y, p);
    }

    private boolean eonStale() {
        long last = lastEonRxElapsed;
        return last == 0L || SystemClock.elapsedRealtime() - last > EON_STALE_MS;
    }

    /**
     * 네이버 교통정보 바. navi.congestion = "0123..." (현재 위치 → 목적지 순 혼잡도).
     * 네이버 앱처럼 같은 높이로 나눠, 첫 칸을 아래(현재 위치)에 그린다.
     */
    private void drawNaviCongestion(Canvas c, Paint p, JSONObject s) {
        JSONObject navi = s.optJSONObject("navi");
        String bar = navi == null ? "" : navi.optString("congestion", "");
        if (bar.isEmpty() || eonStale()) return;
        float left = NAVI_CONGESTION_CX - NAVI_CONGESTION_W / 2f;
        float right = NAVI_CONGESTION_CX + NAVI_CONGESTION_W / 2f;
        float cell = (NAVI_CONGESTION_BOTTOM - NAVI_CONGESTION_TOP) / bar.length();
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        int save = c.save();
        scratchRect.set(left, NAVI_CONGESTION_TOP, right, NAVI_CONGESTION_BOTTOM);
        Path clip = new Path();
        clip.addRoundRect(scratchRect, NAVI_CONGESTION_W / 2f, NAVI_CONGESTION_W / 2f, Path.Direction.CW);
        c.clipPath(clip);
        for (int i = 0; i < bar.length(); i++) {
            char level = bar.charAt(i);
            p.setColor(level == '1' ? Color.rgb(52, 199, 89) : level == '2' ? Color.rgb(255, 170, 30)
                    : level == '3' ? Color.rgb(255, 59, 48) : Color.argb(200, 150, 156, 162));
            float bottom = NAVI_CONGESTION_BOTTOM - cell * i;
            c.drawRect(left, bottom - cell - 0.5f, right, bottom, p);   // 0.5px 겹쳐 칸 사이 틈 방지
        }
        // 지나온 구간(아래끝 ~ 차 위치)은 네이버처럼 회색으로 덮는다.
        float progress = (float) Math.max(0d, Math.min(100d, navi.optDouble("congestionProgress", 0d)));
        float carY = NAVI_CONGESTION_BOTTOM - (NAVI_CONGESTION_BOTTOM - NAVI_CONGESTION_TOP) * progress / 100f;
        p.setColor(Color.rgb(196, 200, 204));
        c.drawRect(left, carY, right, NAVI_CONGESTION_BOTTOM, p);
        c.restoreToCount(save);
        // 현재 위치: 흰 테두리 파란 점.
        p.setColor(Color.WHITE);
        c.drawCircle(NAVI_CONGESTION_CX, carY, 10f, p);
        p.setColor(Color.rgb(36, 110, 235));
        c.drawCircle(NAVI_CONGESTION_CX, carY, 7f, p);
    }

    /**
     * 네비모드 분기 실사 팝업: 폰 네비가 분기점·교차로 실사를 띄운 동안 EON 박스 자리(오른쪽 칸
     * 225~507)에 흰 테두리 팝업으로 원본 그림을 비율 그대로 얹고, 왼쪽 아래에 남은 거리를 붙인다.
     * 차량 경고 팝업(drawOemWarningPopup)은 이 뒤에 그려 그쪽이 우선이다(2026-10-15 요청).
     */
    private void drawNaviJunctionPopup(Canvas c, Paint p, JSONObject s) {
        if (junctionMode == 0 || eonStale()) return;
        Bitmap image = crossroadFrame.get();
        if (image == null || image.isRecycled() || image.getWidth() <= 0 || image.getHeight() <= 0) return;
        float boxW = NAVI_COL_W - 12f, boxH = (507f - 225f) - 12f;
        float scale = Math.min(boxW / image.getWidth(), boxH / image.getHeight());
        float w = image.getWidth() * scale, h = image.getHeight() * scale;
        float left = NAVI_BOX_CX - w / 2f, top = NAVI_BOX_CY - h / 2f;
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(92, 0, 0, 0));   // 그림자
        scratchRect.set(left - 4f, top + 2f, left + w + 8f, top + h + 12f);
        c.drawRoundRect(scratchRect, 16f, 16f, p);
        p.setColor(Color.rgb(250, 251, 252));   // 흰 테두리
        scratchRect.set(left - 6f, top - 6f, left + w + 6f, top + h + 6f);
        c.drawRoundRect(scratchRect, 16f, 16f, p);
        int save = c.save();
        scratchRect.set(left, top, left + w, top + h);
        Path clip = new Path();
        clip.addRoundRect(scratchRect, 12f, 12f, Path.Direction.CW);
        c.clipPath(clip);
        p.setFilterBitmap(true);
        c.drawBitmap(image, null, scratchRect, p);
        c.restoreToCount(save);
        JSONObject navi = s.optJSONObject("navi");
        int dist = navi == null || !navi.optBoolean("active", false) ? -1 : navi.optInt("turnDist", -1);
        if (dist >= 0) {
            String label = distanceText(dist);
            p.setTypeface(Typeface.create("sans", Typeface.BOLD));
            p.setTextSize(26f);
            float tw = p.measureText(label);
            p.setColor(Color.argb(220, 0, 0, 0));
            scratchRect.set(left + 8f, top + h - 44f, left + 8f + tw + 24f, top + h - 8f);
            c.drawRoundRect(scratchRect, 8f, 8f, p);
            text(c, p, label, left + 20f, top + h - 17f, 26f, Color.WHITE, Paint.Align.LEFT);
        }
    }

    private void drawNaviNoo(Canvas c, Paint p, JSONObject s) {
        if (eonStale() || !s.optBoolean("drivingValid", true)) return;
        int save = c.save();
        // 오른쪽 칸 EON 박스 아래 가운데(도착정보와 자리 바꿈). 화살표·거리는 상태줄 위.
        c.translate(NAVI_NOO_CX, NAVI_NOO_Y);
        c.scale(0.8f, 0.8f);
        c.translate(-NOO_CX, -(NOO_CY + NOO_LANE_DY));
        drawNooTurn(c, p, s, true);
        c.restoreToCount(save);

        double accel = s.optDouble("accel", Double.NaN);
        double steer = s.optDouble("steerOut", Double.NaN);
        if (Double.isFinite(accel)) {
            float v = (float) Math.max(-1d, Math.min(1d, accel / NAVI_ACCEL_FULL));
            int color = accel > 0.005 ? Color.rgb(40, 220, 90)
                    : accel < -0.005 ? Color.rgb(235, 70, 70) : Color.rgb(150, 160, 170);
            drawNaviGauge(c, p, NAVI_ACCEL_CX, v, color,
                    String.format(Locale.US, "%+.2f", accel), "accel");
        }
        if (Double.isFinite(steer)) {
            float v = (float) Math.max(-1d, Math.min(1d, steer));
            int color = v > 0.005f ? Color.rgb(70, 150, 255)
                    : v < -0.005f ? Color.rgb(255, 176, 40) : Color.rgb(150, 160, 170);
            drawNaviGauge(c, p, NAVI_STEER_CX, v, color,
                    String.format(Locale.US, "%+.0f%%", v * 100f), "steer");
        }
    }

    /** 가운데 선 기준 위(+)·아래(-)로 채우는 세로 게이지. 값은 위, 이름은 아래. */
    private void drawNaviGauge(Canvas c, Paint p, float cx, float value, int color,
                               String valueText, String label) {
        float left = cx - NAVI_GAUGE_W / 2f;
        float right = cx + NAVI_GAUGE_W / 2f;
        float mid = (NAVI_GAUGE_TOP + NAVI_GAUGE_BOTTOM) / 2f;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(170, 10, 14, 24));
        scratchRect.set(left, NAVI_GAUGE_TOP, right, NAVI_GAUGE_BOTTOM);
        c.drawRoundRect(scratchRect, 10f, 10f, p);
        float h = Math.abs(value) * ((NAVI_GAUGE_BOTTOM - NAVI_GAUGE_TOP) / 2f - 5f);
        if (h > 0.5f) {
            p.setColor(color);
            scratchRect.set(left + 5f, value > 0f ? mid - h : mid, right - 5f, value > 0f ? mid : mid + h);
            c.drawRoundRect(scratchRect, 6f, 6f, p);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(Color.argb(210, 240, 244, 248));
        scratchRect.set(left, NAVI_GAUGE_TOP, right, NAVI_GAUGE_BOTTOM);
        c.drawRoundRect(scratchRect, 10f, 10f, p);
        p.setColor(Color.rgb(160, 190, 220));
        c.drawLine(left, mid, right, mid, p);
        p.setStyle(Paint.Style.FILL);
        text(c, p, valueText, cx, NAVI_GAUGE_TOP - 7f, 15f, color, Paint.Align.CENTER);
        text(c, p, label, cx, NAVI_GAUGE_BOTTOM + 17f, 15f, Color.WHITE, Paint.Align.CENTER);
    }

    private boolean naverMapOwnsEgo(JSONObject s) {
        int app = s.optInt("hudNavApp", 0);
        return naviLayout && (app == 1 || app == 2);
    }

    /**
     * 네이버 HUD 지도 위 내 차. 모듈의 지도 카메라는 내 차를 가로 가운데·세로
     * naverCarPlacement 천분율에 둔다. 그 자리에 주행화면 내 차를 같은 그림·같은 크기
     * (EGO_CAR_WIDTH)로 지도 마스크 위에 그린다. 바퀴 줄이 그 점에 닿게 하고 접지 그림자를
     * 깔아 지도 위에 붙어 보이게 한다.
     */
    /** Naver map car: 0.96x the driving-screen car (1.2x until 2026-11-23, then 20 % smaller), bright white body. */
    private static final float NAVER_MAP_CAR_SCALE = 0.96f;
    private static final ColorMatrixColorFilter NAVER_MAP_CAR_WHITE = new ColorMatrixColorFilter(
            new float[] {
                    1.6f, 0f, 0f, 0f, 25f,
                    0f, 1.6f, 0f, 0f, 25f,
                    0f, 0f, 1.6f, 0f, 25f,
                    0f, 0f, 0f, 1f, 0f,
            });
    private Bitmap mapHeadlightBitmap;   // render thread only
    private float mapHeadlightWidth = Float.NaN;
    private float mapHeadlightLeft, mapHeadlightNear;

    /**
     * Night headlight beams in front of the Naver map car, the driving-screen shape scaled
     * to the map car. Drawn inside the car's rotation so they turn with it. The blurred
     * beams are built once into a bitmap relative to (car centre, car front).
     */
    private void drawMapHeadlights(Canvas c, Paint p, float cx, float carTop, float width) {
        if (mapHeadlightBitmap == null || mapHeadlightBitmap.isRecycled() || mapHeadlightWidth != width) {
            if (mapHeadlightBitmap != null && !mapHeadlightBitmap.isRecycled()) mapHeadlightBitmap.recycle();
            mapHeadlightBitmap = null;
            float reach = HEADLIGHT_REACH * width / EGO_CAR_WIDTH;
            float pad = 28f;
            float halfSpan = width * (0.30f + HEADLIGHT_SPREAD + HEADLIGHT_FAR_HALF * 0.5f) + pad;
            int bw = (int) Math.ceil(2f * halfSpan) + 2;
            int bh = (int) Math.ceil(reach + 2f * pad) + 2;
            Bitmap bitmap;
            try {
                bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            } catch (Throwable t) {
                return;
            }
            float mid = bw / 2f;
            float nearY = pad + reach;
            float farY = pad;
            Canvas bc = new Canvas(bitmap);
            Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
            bp.setStyle(Paint.Style.FILL);
            bp.setMaskFilter(HEADLIGHT_BLUR);
            bp.setShader(new LinearGradient(0f, nearY, 0f, farY,
                    new int[]{Color.argb(135, 255, 243, 213), Color.argb(60, 255, 243, 213),
                            Color.argb(25, 255, 243, 213), Color.argb(0, 255, 243, 213)},
                    new float[]{0f, 0.35f, 0.70f, 1f}, Shader.TileMode.CLAMP));
            Path path = new Path();
            for (int side = -1; side <= 1; side += 2) {
                float lamp = mid + side * width * 0.30f;
                float drift = side * width * HEADLIGHT_SPREAD;
                path.rewind();
                path.moveTo(lamp - width * HEADLIGHT_NEAR_HALF * 0.5f, nearY);
                path.lineTo(lamp + width * HEADLIGHT_NEAR_HALF * 0.5f, nearY);
                path.lineTo(lamp + drift + width * HEADLIGHT_FAR_HALF * 0.5f, farY);
                path.lineTo(lamp + drift - width * HEADLIGHT_FAR_HALF * 0.5f, farY);
                path.close();
                bc.drawPath(path, bp);
            }
            mapHeadlightBitmap = bitmap;
            mapHeadlightWidth = width;
            mapHeadlightLeft = mid;
            mapHeadlightNear = nearY;
        }
        // nearY sits 6 px behind the car's front so the beams start under the bumper.
        p.setShader(null);
        p.setColorFilter(null);
        p.setXfermode(HEADLIGHT_BLEND);
        p.setAlpha(255);
        p.setFilterBitmap(false);
        c.drawBitmap(mapHeadlightBitmap, cx - mapHeadlightLeft, carTop + 6f - mapHeadlightNear, p);
        p.setXfermode(null);
    }

    private void drawNaverMapCar(Canvas c, Paint p, JSONObject s, Bitmap map) {
        int app = s.optInt("hudNavApp", 0);
        if (app != 1 && app != 2) return;
        int placement = naverCarPlacementByApp[app];
        if (placement <= 0 || !naverMapOwnsEgo(s) || map == null || map.isRecycled()
                || !localMapFresh() || SystemClock.elapsedRealtime() - naverCarElapsedByApp[app] > 800L
                || egoCar == null || egoCar.isRecycled()) {
            return;
        }
        Rect source = mapSource(map);
        if (source == null || source.width() <= 0 || source.height() <= 0) return;
        float x = (map.getWidth() * 0.5f - source.left) / source.width() * NAVI_MAP_RIGHT;
        float y = (map.getHeight() * placement / 1000f - source.top) / source.height() * HEIGHT;
        if (x < 0f || x > NAVI_MAP_RIGHT || y < 0f || y > HEIGHT) return;

        float width = EGO_CAR_WIDTH * NAVER_MAP_CAR_SCALE;
        float height = egoCar.getHeight() * width / egoCar.getWidth();
        // 그림 맨 아래 12% 는 바퀴·그림자 여백: 바퀴 줄이 내 차 위치에 오게 한다.
        float bottom = y + height * 0.12f;
        int save = c.save();
        c.clipRect(0f, 0f, NAVI_MAP_RIGHT, HEIGHT);
        // 2026-11-24 요청: 차를 지도에 대해 따로 돌리지 않는다. 지도 카메라가 경로 방향을 따라
        // 돌아가므로 차는 늘 경로 진행방향(위)을 본다.
        if (frameDark && s.optInt("hudHeadlights", 1) != 0) {
            drawMapHeadlights(c, p, x, bottom - height, width);
        }
        p.setShader(null);
        p.setColorFilter(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.BLACK);
        p.setAlpha(frameDark ? 120 : 80);
        scratchRect.set(x - width * 0.56f, bottom - height * 0.11f, x + width * 0.56f, bottom + height * 0.06f);
        c.drawOval(scratchRect, p);
        p.setAlpha(255);
        p.setFilterBitmap(true);
        scratchRect.set(x - width * 0.5f, bottom - height, x + width * 0.5f, bottom);
        p.setColorFilter(NAVER_MAP_CAR_WHITE);
        c.drawBitmap(egoCar, null, scratchRect, p);
        p.setColorFilter(null);
        if (!eonStale() && s.optBoolean("drivingValid", true)) {
            drawEgoBrakeLamps(c, p, scratchRect, s);
            drawEgoTurnLamps(c, p, scratchRect, s);
            if (s.optBoolean("leftBsd")) ModelWorldGL.drawMapBsd(c, p, scratchRect, true, 1f, frameDark);
            if (s.optBoolean("rightBsd")) ModelWorldGL.drawMapBsd(c, p, scratchRect, false, 1f, frameDark);
        }
        p.setAlpha(255);
        c.restoreToCount(save);
    }

    private void drawDrivingWorld(Canvas c, Paint p, JSONObject s, JSONObject l,
                                  boolean stale, boolean worldValid, boolean enabled) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        int driveBg = lc(l, "driveBg", frameDark ? Color.rgb(22, 28, 36) : Color.rgb(226, 229, 231));
        // 네비모드: 주행 장면(배경·도로·차·하늘)을 오른쪽 좁은 칸 가운데로 옮겨 자른다.
        int columnSave = -1;
        if (naviLayout) {
            columnSave = c.save();
            c.clipRect(NAVI_DRIVE_LEFT, 0f, WIDTH, HEIGHT);
            c.translate(NAVI_DRIVE_CX - DRIVE_MID, 0f);
        }
        p.setColor(driveBg);
        c.drawRect(0f, 0f, DRIVE_W, HEIGHT, p);

        if (!stale && worldValid && modelWorldGl == null) {
            modelWorldGl = new ModelWorldGL(this);
        }
        int roadTop = lc(l, "roadTop",
                frameDark ? Color.rgb(50, 58, 68) : Color.rgb(210, 215, 219));
        int roadBottom = lc(l, "roadBottom",
                frameDark ? Color.rgb(62, 72, 84) : Color.rgb(198, 204, 209));
        int pathColor = lc(l, "pathColor",
                frameDark ? Color.rgb(40, 150, 255) : Color.rgb(24, 126, 224));

        int worldSave = c.save();
        if (naviLayout) {
            c.translate(0f, -NAVI_WORLD_LIFT);
        }
        // Canvas 렌더러가 없어졌으므로 GL 을 끄는 스위치도 없앴다. 끌 수 있게
        // 두면 주행 패널이 배경색만 남는다.
        boolean glDrawn = false;
        if (!stale && worldValid) {
            if (naviLayout) {
                // 네비모드는 주행 장면 중 오른쪽 칸(NAVI_DRIVE_LEFT..WIDTH)에 옮겨진 부분만 보인다.
                int shift = Math.round(NAVI_DRIVE_CX - DRIVE_MID);
                modelWorldGl.setVisibleColumns(NAVI_DRIVE_LEFT - shift - 8, WIDTH - NAVI_DRIVE_LEFT + 16);
                modelWorldGl.setSoftHorizon(true);
            } else {
                modelWorldGl.setVisibleColumns(0, DRIVE_W);
                modelWorldGl.setSoftHorizon(false);
            }
            glDrawn = modelWorldGl.draw(c, p, s, enabled, driveBg, roadTop,
                    roadBottom, pathColor, frameDark,
                    (float) s.optDouble("hudRoadZ", 100d),
                    (float) s.optDouble("pitch", 0d),
                    (float) s.optDouble("hudPitchDyn", 60d),
                    (float) s.optDouble("calibPitch", 0d),
                    egoCar != null && !egoCar.isRecycled(),
                    s.optInt("hudGuardrail", 1) != 0,
                    Math.max(0, Math.min(100, s.optInt("hudHaze", 55))));
            // 내 차는 네비모드에서도(네이버 지도에 차가 따로 있어도) 주행 칸에 그린다(2026-11-15).
            if (glDrawn && egoCar != null && !egoCar.isRecycled() && frameDark
                    && s.optInt("hudHeadlights", 1) != 0) {
                // 야간에는 자차 전조등 불빛을 도로 위에 깐다. 앞차·자차 그림이 위에 덮인다.
                float carHeight = egoCar.getHeight() * EGO_CAR_WIDTH / egoCar.getWidth();
                drawEgoHeadlights(c, p, EGO_Y - carHeight);
            }
            if (glDrawn && egoCar != null && !egoCar.isRecycled()) {
                // 앞차도 자차와 같은 그림으로. 먼 차부터 그려 근경이 덮게 한다.
                for (int leadIndex = 1; leadIndex >= 0; leadIndex--) {
                    if (!modelWorldGl.leadSprite(leadIndex, leadSpriteInfo)) {
                        continue;
                    }
                    // Leave a visible gap above the ego car, including the lead's
                    // ground marker. Keep the real EON distance for the label.
                    leadSpriteInfo[1] = LeadDisplayPolicy.separatedBottom(
                            leadSpriteInfo[0], leadSpriteInfo[1], leadSpriteInfo[2],
                            (float) egoCar.getHeight() / egoCar.getWidth(),
                            DRIVE_MID, EGO_Y, EGO_CAR_WIDTH, 8f);
                    float leadAlpha = modelWorldGl.leadSpriteAlpha(leadIndex);
                    boolean visionLead = modelWorldGl.leadSpriteVision(leadIndex);
                    drawLeadSprite(c, p, leadSpriteInfo,
                            leadAlpha,
                            modelWorldGl.leadSpriteBraking(leadIndex), visionLead);
                    if (leadIndex == 0) {
                        drawLeadSourceLabel(c, p, leadSpriteInfo,
                                modelWorldGl.leadSpriteDistance(leadIndex), leadAlpha, visionLead);
                    }
                }
            }
            if (glDrawn && egoCar != null && !egoCar.isRecycled()) {
                // Preserve the approved ego-car artwork in the GL preview.
                float carWidth = EGO_CAR_WIDTH;
                float carHeight = egoCar.getHeight() * carWidth / egoCar.getWidth();
                scratchRect.set(DRIVE_MID - carWidth * 0.5f, EGO_Y - carHeight,
                        DRIVE_MID + carWidth * 0.5f, EGO_Y);
                p.setAlpha(255);
                p.setFilterBitmap(true);
                c.drawBitmap(egoCar, null, scratchRect, p);
                drawEgoBrakeLamps(c, p, scratchRect, s);
                drawEgoTurnLamps(c, p, scratchRect, s);
            }
        }

        if (!glDrawn) {
            // Canvas 폴백 렌더러는 제거됐다. GL 이 못 그린 프레임(EON 정지, EGL 실패,
            // 경로 점 부족)에서는 주행 패널을 배경색으로 지운다. 지우지 않으면
            // 재사용 비트맵에 직전 장면이 남아 화면이 굳은 것처럼 보인다.
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setAlpha(255);
            p.setColor(ModelWorldGL.blend(driveBg, Color.BLACK,
                    frameDark ? 0.15f : 0.10f));
            c.drawRect(0f, ModelWorldGL.TOP, DRIVE_W, ModelWorldGL.BOTTOM, p);
        }
        c.restoreToCount(worldSave);

        if (columnSave >= 0) {
            c.restoreToCount(columnSave);
        }
    }

    private void drawDriving(Canvas c, Paint p, JSONObject s) {
        JSONObject l = layout(s);
        // Keep transport health separate from vehicle-data health. The EON can
        // remain reachable and continue serving the map while it is outside the
        // vehicle and carState/controlsState are unavailable. In that case the
        // driving panel must stay suppressed, but reporting a lost EON link is
        // misleading because UDP and the map connection are still healthy.
        boolean linkStale = eonStale();
        boolean drivingValid = s.optBoolean("drivingValid", true);
        boolean stale = linkStale || !drivingValid;
        boolean worldValid = s.optBoolean("worldValid", true);
        boolean enabled = !stale && s.optBoolean("enabled", false);

        drawDrivingWorld(c, p, s, l, stale, worldValid, enabled);
        // 네비모드에서는 복원된 전체 화면 좌표에 하늘을 한 번 얹어 지도와
        // 오른쪽 주행 장면의 상단이 끊기지 않고 같은 하늘로 이어지게 한다.
        drawSkyBand(c, p);

        // Existing lamp art stays unchanged; move the complete row inside
        // the panel, centred on the outside-temperature/range row.
        int save = beginElement(c, l, "lights", 70f, 36f);
        // 왼쪽 위 등화 줄과 오른쪽 위 날씨·온도는 원래 그림보다 10% 크게(각각 왼쪽·오른쪽 끝 기준).
        c.scale(TOP_ROW_SCALE, TOP_ROW_SCALE, 21f, 36f);
        // 2026-10-16: 켜진 표시등만큼 오른쪽 위 배지와 같은 검은 박스를 깐다. 줄 끝을 알아야
        // 하므로 먼저 Picture 에 그려 끝 x 를 얻고, 박스 위에서는 낮에도 밝은 글자를 쓴다.
        lightsOnBadge = true;
        Picture lights = new Picture();
        float lightsEnd = drawLights(lights.beginRecording(WIDTH, HEIGHT), p, s);
        lights.endRecording();
        lightsOnBadge = false;
        if (lightsEnd > 21f) {
            scratchRect.set(11f, 12f, lightsEnd + 10f, 60f);
            GpsSourceIcons.badge(c, p, scratchRect, frameDark);
            c.drawPicture(lights);
        }
        c.restoreToCount(save);

        // 12.3인치 순정 계기판 배치: 왼쪽 큰 원형 속도·RPM 게이지, 오른쪽 EON HUD 박스.
        // 상단 속도·SET·기어·온도·주행가능거리·시계, 하단 상태카드·TPMS·NOO 는
        // EON HUD 박스와 원형 게이지로 옮겼다(2026-10-09).
        // 오른쪽 위: 날씨 그림 + 외기온도. 원래 주행가능거리가 있던 자리(932)에 오른쪽을 맞춘다.
        if (!naviLayout) {
            int tempSave = beginElement(c, l, "range", 932f, 44f);
            c.translate(932f - 790f, 0f);
            c.scale(TOP_ROW_SCALE, TOP_ROW_SCALE, 790f, 36f);
            drawOutsideTemp(c, p, s);
            c.restoreToCount(tempSave);
        }
        int clockSave = c.save();
        if (naviLayout) {
            // 네비모드: 지도 위 가운데(차로 안내와 같은 가운데).
            c.translate(NAVI_LANE_CX - DRIVE_MID, 0f);
        }
        drawTopClock(c, p, s, !stale);
        c.restoreToCount(clockSave);

        // 하늘 띠 글자색 반전은 위쪽 등화 줄·날씨까지만 쓴다.
        skyBand = false;
        boolean speedLive = !linkStale && s.optBoolean("speedValid", !stale);
        int speed = speedLive ? s.optInt("speed", 0) : -1;
        boolean cameraWarningOn = cameraWarningOn(s, speedLive, SystemClock.uptimeMillis());
        drawSpeedRing(c, p, speed, stale ? -1 : s.optInt("rpm", -1),
                lv(l, "rpmRedline", 6500f), cameraWarningOn);

        drawLimitSign(c, p, s, stale, enabled);
        drawInfoRow(c, p, s);
        if (!linkStale) {
            drawRemoteStatus(c, p, s.optJSONObject("remote"));
            JSONObject blinker = s.optJSONObject("blinker");
            drawBlinkerStatus(c, p, blinker,
                    s.optJSONObject("remote") != null ? REMOTE_BOTTOM + BLINKER_GAP : REMOTE_TOP);
        }
        drawMusicStatus(c, p);

        // Driving layout keeps NOO above the EON box. The navi layout
        // renders NOO separately at the map's bottom edge, after map overlays.
        if (!stale && !naviLayout) {
            int nooSave = c.save();
            c.translate(EON_BOX_LEFT + EON_BOX_W, 110f);
            c.scale(0.8f, 0.8f);
            c.translate(-NOO_CX, -(NOO_CY - 31f));
            drawNooTurn(c, p, s);
            c.restoreToCount(nooSave);
        }
        int boxSave = beginNaviBox(c);
        drawEonHudBox(c, p, s, stale, enabled);
        c.restoreToCount(boxSave);

        JSONObject alertBox = stale ? null : s.optJSONObject("alert");
        if (stale) {
            resetCountdown();
        } else if (alertBox == null) {
            // openpilot 이벤트 알림이 우선. 없을 때만 회전 카운트다운을 같은 자리에 띄운다.
            alertBox = turnCountdownAlert(s);
        }
        int alertSave;
        if (naviLayout) {
            // 네비모드: 이벤트 문구는 속도 원 아래(화면 좌표, 2026-10-27). 연결 끊김 상자는
            // 예전처럼 오른쪽 주행 칸 맨 아래.
            drawNaviAlert(c, p, alertBox);
            alertSave = c.save();
            c.translate(NAVI_DRIVE_CX - DRIVE_CX, NAVI_ALERT_CY - 326f);
        } else {
            alertSave = beginElement(c, l, "alert", DRIVE_CX, 336f);
            drawAlert(c, p, alertBox);
        }

        if (stale) {
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(210, 26, 30, 34));
            scratchRect.set(307f, 296f, 645f, 356f);
            c.drawRoundRect(scratchRect, 10f, 10f, p);
            String statusText = linkStale
                    ? lang("EON 연결 끊김", "EON LINK LOST")
                    : lang("차량 데이터 대기", "WAITING FOR VEHICLE");
            text(c, p, statusText, DRIVE_CX, 322f, 24f,
                    Color.rgb(255, 148, 118), Paint.Align.CENTER);
            text(c, p, lastEonAddress, DRIVE_CX, 345f, 15f, Color.rgb(186, 194, 200), Paint.Align.CENTER);
        }
        c.restoreToCount(alertSave);

        // 네비모드는 하늘·지도가 주행 칸과 이어지므로 칸 테두리를 그리지 않는다.
        if (!naviLayout) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            p.setColor(cardEdge());
            scratchRect.set(2f, 2f, DRIVE_W - 2f, HEIGHT - 4f);
            c.drawRoundRect(scratchRect, 18f, 18f, p);
        }

    }

    /**
     * 네비모드: EON 박스(와 그 자리에 덮이는 경고 팝업)를 오른쪽 칸(NAVI_COL_W 폭)으로
     * 옮긴다. 세로는 원래 225~507 그대로라 왼쪽 게이지 위·아래 선과 맞는다.
     * 주행모드에서는 아무것도 하지 않는다.
     */
    private int beginNaviBox(Canvas c) {
        int save = c.save();
        if (naviLayout) {
            float scale = NAVI_COL_W / EON_BOX_W;
            c.translate(NAVI_BOX_CX, NAVI_BOX_CY);
            c.scale(scale, scale);
            c.translate(-(EON_BOX_LEFT + EON_BOX_W / 2f), -(EON_BOX_TOP + EON_BOX_BOTTOM) / 2f);
        }
        return save;
    }

    // 네비모드 이벤트 문구 자리: 속도 원(x1000rpm 밑선 535) 아래 ~ 연료 막대(윗끝 약 655) 위,
    // 왼쪽 게이지 칸 가운데. 어두운 반투명 상자, 테두리 없음(2026-10-27 요청 A안, 글자 약 37px).
    // 가로: 속도 원 가운데(RING_CX)에 맞추고, 왼쪽 화면 끝 ~ LIMIT/SET 원 왼쪽(약 x=396)을
    // 넘지 않게 폭 360 으로 제한한다(2026-10-27 사진 요청).
    private static final float NAVI_ALERT_BOX_CX = 215f;   // = RING_CX
    private static final float NAVI_ALERT_BOX_CY = 602f;
    private static final float NAVI_ALERT_MAX_W = 360f;
    // 37 → 28(2026-10-27, 25% 작게). 칸을 넘는 문구는 아래에서 NAVI_ALERT_MIN 까지 줄인다.
    private static final float NAVI_ALERT_TITLE = 28f;
    private static final float NAVI_ALERT_MIN = 14f;

    private void drawNaviAlert(Canvas c, Paint p, JSONObject alert) {
        if (alert == null) {
            return;
        }
        String text1 = collapse(alert.optString("text1", ""));
        String text2 = collapse(alert.optString("text2", ""));
        if (text1.length() == 0) {
            text1 = text2;
            text2 = "";
        }
        if (text1.length() == 0) {
            return;
        }
        String status = alert.optString("status", "").toLowerCase(Locale.US);
        // 상황은 글자색이 아니라 상자색으로 나타낸다(2026-10-27): 위험 빨강, 주의 주황(글자 흰색).
        // 일반은 게이지처럼 주야간을 따른다: 낮 밝은 상자 + 검은 글자, 밤 어두운 상자 + 흰 글자.
        boolean critical = status.contains("critical");
        boolean caution = !critical && (status.contains("prompt") || status.contains("warning"));
        if (caution && ("Reverse Gear".equalsIgnoreCase(text1) || "Reverse Gear".equalsIgnoreCase(text2))) {
            return;
        }
        int boxColor = critical ? Color.argb(230, 210, 40, 50)
                : caution ? Color.argb(225, 230, 120, 20)
                : frameDark ? Color.argb(200, 20, 24, 28) : Color.argb(210, 240, 242, 245);
        int titleColor = (critical || caution || frameDark) ? Color.WHITE : Color.rgb(15, 20, 26);
        int detailColor = (critical || caution || frameDark) ? Color.rgb(236, 239, 242) : Color.rgb(45, 52, 60);
        float maxText = NAVI_ALERT_MAX_W - 48f;
        float titleSize = text2.length() > 0 ? NAVI_ALERT_TITLE - 5f : NAVI_ALERT_TITLE;
        p.setTypeface(Typeface.create("sans", Typeface.BOLD));
        p.setTextSize(titleSize);
        while (titleSize > NAVI_ALERT_MIN && p.measureText(text1) > maxText) {
            titleSize -= 1f;
            p.setTextSize(titleSize);
        }
        float width = p.measureText(text1);
        float detailSize = 15f;
        if (text2.length() > 0) {
            p.setTypeface(Typeface.create("sans", Typeface.NORMAL));
            p.setTextSize(detailSize);
            while (detailSize > 11f && p.measureText(text2) > maxText) {
                detailSize -= 1f;
                p.setTextSize(detailSize);
            }
            width = Math.max(width, p.measureText(text2));
        }
        float boxW = Math.min(NAVI_ALERT_MAX_W, width + 48f);
        float boxH = text2.length() > 0 ? titleSize + detailSize + 30f : titleSize + 28f;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(boxColor);
        scratchRect.set(NAVI_ALERT_BOX_CX - boxW / 2f, NAVI_ALERT_BOX_CY - boxH / 2f,
                NAVI_ALERT_BOX_CX + boxW / 2f, NAVI_ALERT_BOX_CY + boxH / 2f);
        c.drawRoundRect(scratchRect, 16f, 16f, p);
        if (text2.length() > 0) {
            float top = scratchRect.top + 12f;
            text(c, p, text1, NAVI_ALERT_BOX_CX, top + titleSize * 0.82f, titleSize, titleColor,
                    Paint.Align.CENTER);
            textNormal(c, p, text2, NAVI_ALERT_BOX_CX, top + titleSize + 6f + detailSize * 0.82f,
                    detailSize, detailColor, Paint.Align.CENTER);
        } else {
            text(c, p, text1, NAVI_ALERT_BOX_CX, NAVI_ALERT_BOX_CY + titleSize * 0.36f, titleSize,
                    titleColor, Paint.Align.CENTER);
        }
    }

    /**
     * openpilot 이벤트 알림. EON 직접모드 renderer.py `_draw_alert` 와 같은
     * 소스(controlsState alertText1/2 · alertStatus · alertSize)를 쓴다.
     * 주행모드는 밝은 배경에서도 읽히도록 반투명 박스를 사용하고,
     * 네비모드의 우측 하단은 지도 위에 글자만 표시한다.
     */
    private void drawAlert(Canvas c, Paint p, JSONObject alert) {
        if (alert == null) {
            return;
        }
        String text1 = collapse(alert.optString("text1", ""));
        String text2 = collapse(alert.optString("text2", ""));
        if (text1.length() == 0) {
            text1 = text2;
            text2 = "";
        }
        if (text1.length() == 0) {
            return;
        }

        String status = alert.optString("status", "").toLowerCase(Locale.US);
        boolean critical = status.contains("critical");
        boolean prompt = status.contains("prompt") || status.contains("warning");
        // 네비모드는 배경 상자 없이 주행 칸 위에 바로 쓰므로 주간 검정·야간 흰색(ink).
        int plain = naviLayout ? ink() : Color.WHITE;
        int titleColor = critical ? Color.rgb(255, 82, 96)
                : prompt ? Color.rgb(255, 174, 82) : plain;

        boolean full = alert.optString("size", "").toLowerCase(Locale.US).contains("full");
        // 네비모드의 주행 칸은 376 폭이다.
        float maxWidth = naviLayout ? 316f : 860f;
        float titleSize = full ? 38f : 30f;
        p.setTypeface(Typeface.create("sans", Typeface.BOLD));
        p.setTextSize(titleSize);
        while (titleSize > 20f && p.measureText(text1) > maxWidth) {
            titleSize -= 2f;
            p.setTextSize(titleSize);
        }
        float titleWidth = p.measureText(text1);
        float detailSize = 20f;
        float detailWidth = 0f;
        if (text2.length() > 0) {
            p.setTextSize(detailSize);
            while (detailSize > 14f && p.measureText(text2) > maxWidth) {
                detailSize -= 2f;
                p.setTextSize(detailSize);
            }
            detailWidth = p.measureText(text2);
        }

        float boxWidth = Math.min(naviLayout ? 352f : 920f, Math.max(titleWidth, detailWidth) + 56f);
        float boxHeight = text2.length() > 0 ? titleSize + detailSize + 44f : titleSize + 34f;
        float cx = DRIVE_CX;
        float cy = 336f;
        if (!naviLayout) {
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(226, 20, 24, 28));
            scratchRect.set(cx - boxWidth / 2f, cy - boxHeight / 2f,
                    cx + boxWidth / 2f, cy + boxHeight / 2f);
            c.drawRoundRect(scratchRect, 12f, 12f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            p.setColor(titleColor);
            c.drawRoundRect(scratchRect, 12f, 12f, p);
        }

        if (text2.length() > 0) {
            text(c, p, text1, cx, cy - 4f, titleSize, titleColor, Paint.Align.CENTER);
            text(c, p, text2, cx, cy + detailSize + 12f, detailSize,
                    naviLayout ? plain : Color.rgb(228, 233, 237), Paint.Align.CENTER);
        } else {
            text(c, p, text1, cx, cy + titleSize * 0.36f, titleSize, titleColor, Paint.Align.CENTER);
        }
    }

    /** 제네시스 순정 경고를 우측 TMAP 중앙의 흰색 팝업으로 표시한다. */
    private void drawOemWarningPopup(Canvas c, Paint p, JSONObject s) {
        if (eonStale()) {
            return;
        }
        // The voice card sits in the same place: while the assistant is up it wins (2026-11-23:
        // a "window open" popup hid the listening card).
        VoiceAssistant assistant = voice;
        if (assistant != null && assistant.isActive()) {
            return;
        }
        int naviSave = beginNaviBox(c);
        int popupSave = beginWarningBox(c);
        drawOemWarningPopupBody(c, p, s);
        c.restoreToCount(popupSave);
        c.restoreToCount(naviSave);
    }

    private void drawOemWarningPopupBody(Canvas c, Paint p, JSONObject s) {
        if (s.optBoolean("aebSystemFault", false)) {
            drawAebSystemPopup(c, p);
            return;
        }
        if (s.optBoolean("blindSpotSystemFault", false)) {
            drawBlindSpotSystemPopup(c, p);
            return;
        }
        JSONObject doors = s.optJSONObject("doors");
        JSONObject windows = s.optJSONObject("windows");
        // The factory cluster only reminds the driver about open glass while
        // parked.  Never let a deliberately lowered window cover TMAP while
        // driving; doors, hood and trunk remain unconditional safety alerts.
        JSONObject visibleWindows = "P".equals(s.optString("gear", "")) ? windows : null;
        if (hasVehicleOpening(doors, visibleWindows)) {
            drawVehicleOpenPopup(c, p, doors, visibleWindows);
            return;
        }
        if (s.optBoolean("lowFuelWarning", false)) {
            drawLowFuelPopup(c, p, s.optDouble("distanceToEmpty", -1d));
            return;
        }
        drawParkingSensorPopup(c, p, s);
    }

    /** 경고 팝업 좌표(cx=WARNING_CX, 가운데 y=257)를 EON HUD 박스 자리·크기로 옮긴다. */
    private int beginWarningBox(Canvas c) {
        int save = c.save();
        c.translate(EON_BOX_LEFT, EON_BOX_TOP);
        c.scale(WARNING_SCALE, WARNING_SCALE);
        c.translate(-(WARNING_CX - 180f), -WARNING_TOP);
        return save;
    }

    private void drawWhiteWarningPanel(Canvas c, Paint p, float cx) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(92, 0, 0, 0));
        scratchRect.set(cx - 176f, WARNING_TOP + 6f, cx + 184f, 520f - WARNING_TOP);
        c.drawRoundRect(scratchRect, 13f, 13f, p);
        p.setColor(Color.rgb(250, 251, 252));
        scratchRect.set(cx - 180f, WARNING_TOP, cx + 180f, 514f - WARNING_TOP);
        c.drawRoundRect(scratchRect, 13f, 13f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4f);
        p.setColor(Color.rgb(154, 163, 171));
        c.drawRoundRect(scratchRect, 13f, 13f, p);
    }

    /**
     * 긴급제동 시스템 점검 팝업(AEB/FCA 고장, 실제 제동 상황 아님). 순정 계기판처럼
     * 어두운 판에 흰 문구, 그 아래 주황 그림(충돌 별 + 앞쪽 차 옆모습 + 다가가는 선 + 왼쪽 화살표).
     */
    private void drawAebSystemPopup(Canvas c, Paint p) {
        final float cx = WARNING_CX;
        drawDarkWarningPanel(c, p, cx);
        text(c, p, lang("긴급제동 시스템을", "CHECK EMERGENCY"),
                cx, 165f, 30f, Color.rgb(240, 243, 246), Paint.Align.CENTER);
        text(c, p, lang("점검하십시오", "BRAKING SYSTEM"),
                cx, 205f, 30f, Color.rgb(240, 243, 246), Paint.Align.CENTER);

        final int amber = Color.rgb(226, 159, 22);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(amber);
        // 다가가는 차의 앞부분(⊃ 모양 두 줄)
        scratchPath.rewind();
        scratchPath.moveTo(cx - 80f, 318f);
        scratchPath.lineTo(cx - 40f, 318f);
        scratchPath.quadTo(cx - 24f, 318f, cx - 24f, 331f);
        scratchPath.moveTo(cx - 80f, 344f);
        scratchPath.lineTo(cx - 40f, 344f);
        scratchPath.quadTo(cx - 24f, 344f, cx - 24f, 331f);
        c.drawPath(scratchPath, p);
        // 앞쪽 차(옆모습, 앞이 왼쪽)
        scratchPath.rewind();
        scratchPath.moveTo(cx - 6f, 346f);
        scratchPath.lineTo(cx - 6f, 336f);
        scratchPath.quadTo(cx - 4f, 329f, cx + 8f, 328f);
        scratchPath.quadTo(cx + 22f, 311f, cx + 44f, 312f);
        scratchPath.quadTo(cx + 62f, 313f, cx + 72f, 327f);
        scratchPath.quadTo(cx + 82f, 329f, cx + 82f, 337f);
        scratchPath.lineTo(cx + 82f, 346f);
        scratchPath.close();
        c.drawPath(scratchPath, p);
        // 아래 왼쪽 화살표
        c.drawLine(cx + 46f, 378f, cx + 4f, 378f, p);
        p.setStyle(Paint.Style.FILL);
        scratchPath.rewind();
        scratchPath.moveTo(cx - 16f, 378f);
        scratchPath.lineTo(cx + 6f, 365f);
        scratchPath.lineTo(cx + 6f, 391f);
        scratchPath.close();
        c.drawPath(scratchPath, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        // 충돌 별(두 차 사이 위쪽)
        drawCollisionStar(c, p, cx - 12f, 296f, 30f);
    }

    /**
     * 후측방 경보 시스템 점검 팝업. 순정 계기판처럼 어두운 판에 흰 문구, 그 아래
     * 노란 그림(위에서 본 내 차 + 뒤에서 본 후측방 차 + 그 사이 레이더 파형).
     */
    private void drawBlindSpotSystemPopup(Canvas c, Paint p) {
        final float cx = WARNING_CX;
        drawDarkWarningPanel(c, p, cx);
        text(c, p, lang("후측방 경보 시스템을", "CHECK BLIND-SPOT"),
                cx, 165f, 30f, Color.rgb(240, 243, 246), Paint.Align.CENTER);
        text(c, p, lang("점검하십시오", "WARNING SYSTEM"),
                cx, 205f, 30f, Color.rgb(240, 243, 246), Paint.Align.CENTER);

        final int amber = Color.rgb(246, 186, 46);
        final int hole = Color.rgb(30, 34, 41);   // 판 색으로 유리를 뚫어 보이게
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);

        // 위에서 본 내 차(오른쪽 위, 앞이 위)
        float ax = cx + 34f, ay = 300f;
        p.setColor(amber);
        scratchRect.set(ax - 21f, ay - 46f, ax + 21f, ay + 46f);
        c.drawRoundRect(scratchRect, 18f, 18f, p);
        scratchRect.set(ax - 27f, ay - 20f, ax - 19f, ay - 14f);
        c.drawRoundRect(scratchRect, 3f, 3f, p);
        scratchRect.set(ax + 19f, ay - 20f, ax + 27f, ay - 14f);
        c.drawRoundRect(scratchRect, 3f, 3f, p);
        p.setColor(hole);
        scratchPath.rewind();
        scratchPath.moveTo(ax - 15f, ay - 22f);
        scratchPath.quadTo(ax, ay - 30f, ax + 15f, ay - 22f);
        scratchPath.lineTo(ax + 12f, ay - 9f);
        scratchPath.quadTo(ax, ay - 13f, ax - 12f, ay - 9f);
        scratchPath.close();
        c.drawPath(scratchPath, p);
        scratchPath.rewind();
        scratchPath.moveTo(ax - 12f, ay + 22f);
        scratchPath.quadTo(ax, ay + 19f, ax + 12f, ay + 22f);
        scratchPath.lineTo(ax + 14f, ay + 32f);
        scratchPath.quadTo(ax, ay + 36f, ax - 14f, ay + 32f);
        scratchPath.close();
        c.drawPath(scratchPath, p);

        // 뒤에서 본 후측방 차(왼쪽 아래)
        float bx = cx - 52f, by = 352f;
        p.setColor(amber);
        scratchPath.rewind();
        scratchPath.moveTo(bx - 17f, by - 12f);
        scratchPath.lineTo(bx - 12f, by - 30f);
        scratchPath.quadTo(bx, by - 34f, bx + 12f, by - 30f);
        scratchPath.lineTo(bx + 17f, by - 12f);
        scratchPath.close();
        c.drawPath(scratchPath, p);
        scratchRect.set(bx - 26f, by - 14f, bx + 26f, by + 14f);
        c.drawRoundRect(scratchRect, 7f, 7f, p);
        scratchRect.set(bx - 32f, by - 13f, bx - 25f, by - 8f);
        c.drawRoundRect(scratchRect, 2f, 2f, p);
        scratchRect.set(bx + 25f, by - 13f, bx + 32f, by - 8f);
        c.drawRoundRect(scratchRect, 2f, 2f, p);
        scratchRect.set(bx - 22f, by + 12f, bx - 12f, by + 24f);
        c.drawRoundRect(scratchRect, 3f, 3f, p);
        scratchRect.set(bx + 12f, by + 12f, bx + 22f, by + 24f);
        c.drawRoundRect(scratchRect, 3f, 3f, p);
        p.setColor(hole);
        scratchPath.rewind();
        scratchPath.moveTo(bx - 11f, by - 15f);
        scratchPath.lineTo(bx - 8f, by - 26f);
        scratchPath.lineTo(bx + 8f, by - 26f);
        scratchPath.lineTo(bx + 11f, by - 15f);
        scratchPath.close();
        c.drawPath(scratchPath, p);

        // 레이더 파형: 내 차 왼쪽 뒤에서 후측방 차 쪽으로
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(5f);
        p.setColor(amber);
        float wx = ax - 26f, wy = ay + 34f;
        scratchRect.set(wx - 12f, wy - 12f, wx + 12f, wy + 12f);
        c.drawArc(scratchRect, 100f, 60f, false, p);
        scratchRect.set(wx - 22f, wy - 22f, wx + 22f, wy + 22f);
        c.drawArc(scratchRect, 100f, 60f, false, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStyle(Paint.Style.FILL);
    }

    /** Show every open door, window, hood and trunk in the large TMAP warning area. */
    private void drawVehicleOpenPopup(Canvas c, Paint p, JSONObject doors,
                                      JSONObject windows) {
        final float cx = WARNING_CX;
        boolean hoodOpen = doors != null && doors.optBoolean("hood", false);
        boolean trunkOpen = doors != null && doors.optBoolean("trunk", false);
        boolean sideDoorOpen = hasOpenDoor(doors);
        boolean windowOpen = hasOpenWindow(windows);
        int typeCount = (sideDoorOpen ? 1 : 0) + (windowOpen ? 1 : 0)
                + (hoodOpen ? 1 : 0) + (trunkOpen ? 1 : 0);
        String titleKo;
        String titleEn;
        if (typeCount > 1) {
            titleKo = "열림 상태를 확인하십시오";
            titleEn = "CHECK OPENINGS";
        } else if (sideDoorOpen) {
            titleKo = "문이 열려 있습니다";
            titleEn = "DOOR OPEN";
        } else if (windowOpen) {
            titleKo = "창문이 열려 있습니다";
            titleEn = "WINDOW OPEN";
        } else if (hoodOpen) {
            titleKo = "보닛이 열려 있습니다";
            titleEn = "HOOD OPEN";
        } else {
            titleKo = "트렁크가 열려 있습니다";
            titleEn = "TRUNK OPEN";
        }

        // 순정 계기판처럼 어두운 판 위에 위에서 본 흰 차량. 열린 곳은 파랗게 깜빡이고,
        // 열린 문은 문짝이 바깥으로 벌어진다.
        drawDarkWarningPanel(c, p, cx);
        text(c, p, lang(titleKo, titleEn), cx, WARNING_TOP + 52f, 27f,
                Color.rgb(240, 243, 246), Paint.Align.CENTER);

        boolean blinkOn = SystemClock.uptimeMillis() % 1000L < 600L;
        // 주차 거리 경고와 같은 차 크기(0.62)
        drawTopViewCar(c, p, cx, (WARNING_TOP + 70f + 514f - WARNING_TOP) / 2f + 4f, 0.62f,
                doors, windows, hoodOpen, trunkOpen, blinkOn);
    }

    /** 순정 계기판 같은 어두운 경고 판(흰 차량 그림용). 크기·위치는 흰 판과 같다. */
    private void drawDarkWarningPanel(Canvas c, Paint p, float cx) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(110, 0, 0, 0));
        scratchRect.set(cx - 176f, WARNING_TOP + 6f, cx + 184f, 520f - WARNING_TOP);
        c.drawRoundRect(scratchRect, 13f, 13f, p);
        p.setColor(Color.rgb(30, 34, 41));
        scratchRect.set(cx - 180f, WARNING_TOP, cx + 180f, 514f - WARNING_TOP);
        c.drawRoundRect(scratchRect, 13f, 13f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4f);
        p.setColor(Color.rgb(96, 106, 118));
        c.drawRoundRect(scratchRect, 13f, 13f, p);
        p.setStyle(Paint.Style.FILL);
    }

    /**
     * 위에서 본 흰 세단(앞이 위쪽). 기준 크기 폭 118 x 길이 250 을 scale 배로 그린다.
     * 열린 보닛·트렁크·창문은 blinkOn 일 때 파랗게 칠하고, 열린 문은 문짝이 바깥으로
     * 벌어진 모양(깜빡임에 따라 파랑/흰색)으로 그린다. doors/windows/hood/trunk 가 없으면
     * 흰 차량만 그린다(주차 경고용).
     */
    private void drawTopViewCar(Canvas c, Paint p, float cx, float cy, float scale,
                                JSONObject doors, JSONObject windows,
                                boolean hood, boolean trunk, boolean blinkOn) {
        int save = c.save();
        c.translate(cx, cy);
        c.scale(scale, scale);
        Path body = new Path();
        body.moveTo(0f, -125f);
        body.cubicTo(26f, -125f, 42f, -122f, 50f, -110f);
        body.cubicTo(56f, -100f, 58f, -84f, 58f, -66f);
        body.lineTo(57f, 70f);
        body.cubicTo(57f, 92f, 56f, 108f, 50f, 116f);
        body.cubicTo(44f, 124f, 26f, 125f, 0f, 125f);
        body.cubicTo(-26f, 125f, -44f, 124f, -50f, 116f);
        body.cubicTo(-56f, 108f, -57f, 92f, -57f, 70f);
        body.lineTo(-58f, -66f);
        body.cubicTo(-58f, -84f, -56f, -100f, -50f, -110f);
        body.cubicTo(-42f, -122f, -26f, -125f, 0f, -125f);
        body.close();

        // 그림자 → 사이드미러 → 흰 차체
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(90, 0, 0, 0));
        c.save();
        c.translate(3f, 5f);
        c.drawPath(body, p);
        c.restore();
        int white = Color.rgb(246, 247, 249);
        int outline = Color.rgb(150, 158, 167);
        p.setColor(white);
        scratchRect.set(-69f, -54f, -54f, -44f);
        c.drawRoundRect(scratchRect, 5f, 5f, p);
        scratchRect.set(54f, -54f, 69f, -44f);
        c.drawRoundRect(scratchRect, 5f, 5f, p);
        c.drawPath(body, p);

        // 열린 곳(파랑): 차체 윤곽 안으로만 칠한다.
        int blue = Color.argb(225, 36, 150, 236);
        c.save();
        c.clipPath(body);
        p.setColor(blue);
        if (blinkOn && hood) c.drawRect(-60f, -130f, 60f, -54f, p);
        if (blinkOn && trunk) c.drawRect(-60f, 66f, 60f, 130f, p);
        c.restore();

        // 유리(앞유리·뒷유리·옆유리)
        int glass = Color.rgb(46, 52, 60);
        p.setColor(glass);
        Path windshield = new Path();
        windshield.moveTo(-44f, -50f);
        windshield.quadTo(0f, -60f, 44f, -50f);
        windshield.lineTo(38f, -22f);
        windshield.quadTo(0f, -27f, -38f, -22f);
        windshield.close();
        c.drawPath(windshield, p);
        Path rear = new Path();
        rear.moveTo(-38f, 40f);
        rear.quadTo(0f, 36f, 38f, 40f);
        rear.lineTo(42f, 62f);
        rear.quadTo(0f, 68f, -42f, 62f);
        rear.close();
        c.drawPath(rear, p);
        for (int side = -1; side <= 1; side += 2) {
            Path sideGlass = new Path();
            sideGlass.moveTo(side * 45f, -46f);
            sideGlass.lineTo(side * 49f, -18f);
            sideGlass.lineTo(side * 49f, 40f);
            sideGlass.lineTo(side * 45f, 60f);
            sideGlass.lineTo(side * 42f, 60f);
            sideGlass.lineTo(side * 44f, 40f);
            sideGlass.lineTo(side * 44f, -18f);
            sideGlass.lineTo(side * 41f, -46f);
            sideGlass.close();
            c.drawPath(sideGlass, p);
        }
        // 열린 문: 문짝이 앞쪽 경첩을 축으로 바깥으로 35° 벌어진다. 차체엔 빈 문틀(어두운 띠).
        if (doors != null) {
            String[] keys = {"fl", "fr", "rl", "rr"};
            for (int k = 0; k < 4; k++) {
                if (!doors.optBoolean(keys[k], false)) continue;
                float side = (k % 2 == 0) ? -1f : 1f;
                float hingeY = k < 2 ? -46f : 9f;
                float length = k < 2 ? 54f : 52f;
                c.save();
                c.clipPath(body);
                p.setColor(Color.rgb(70, 77, 86));
                c.drawRect(side < 0 ? -60f : 52f, hingeY, side < 0 ? -52f : 60f, hingeY + length, p);
                c.restore();
                drawOpenDoorPanel(c, p, side * 57f, hingeY, side, length,
                        blinkOn ? blue : Color.rgb(236, 239, 242), outline);
            }
        }
        // 열린 창문(파랑): 해당 옆유리 칸
        if (blinkOn && windows != null) {
            p.setColor(blue);
            if (windows.optBoolean("fl", false)) c.drawRect(-50f, -44f, -41f, 8f, p);
            if (windows.optBoolean("fr", false)) c.drawRect(41f, -44f, 50f, 8f, p);
            if (windows.optBoolean("rl", false)) c.drawRect(-50f, 10f, -41f, 58f, p);
            if (windows.optBoolean("rr", false)) c.drawRect(41f, 10f, 50f, 58f, p);
        }

        // 윤곽선·문 틈·보닛/트렁크 선
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(outline);
        c.drawPath(body, p);
        c.drawLine(-57f, 9f, -50f, 9f, p);
        c.drawLine(50f, 9f, 57f, 9f, p);
        c.drawLine(-57f, -46f, -46f, -46f, p);
        c.drawLine(46f, -46f, 57f, -46f, p);
        c.drawLine(-57f, 62f, -45f, 62f, p);
        c.drawLine(45f, 62f, 57f, 62f, p);
        p.setStrokeWidth(1.5f);
        c.drawLine(-22f, -112f, -18f, -62f, p);
        c.drawLine(22f, -112f, 18f, -62f, p);
        p.setStyle(Paint.Style.FILL);
        c.restoreToCount(save);
    }

    /** Factory low-fuel warning, retaining the cluster's remaining range. */
    private void drawLowFuelPopup(Canvas c, Paint p, double distanceToEmpty) {
        final float cx = WARNING_CX;
        final int amber = Color.rgb(232, 158, 18);
        drawWhiteWarningPanel(c, p, cx);
        drawWarningTriangle(c, p, cx, 158f, 25f);
        text(c, p, lang("연료가 부족합니다", "LOW FUEL"),
                cx, 232f, 30f, Color.rgb(35, 39, 43), Paint.Align.CENTER);
        if (distanceToEmpty >= 0d && distanceToEmpty < 1000d) {
            text(c, p, lang("주행가능거리 ", "RANGE ")
                            + Math.round(distanceToEmpty) + " km",
                    cx, 270f, 20f, Color.rgb(91, 98, 104), Paint.Align.CENTER);
        }

        p.setShader(null);
        p.setColor(amber);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(7f);
        scratchRect.set(cx - 34f, 300f, cx + 14f, 365f);
        c.drawRoundRect(scratchRect, 7f, 7f, p);
        scratchRect.set(cx - 23f, 310f, cx + 3f, 329f);
        c.drawRoundRect(scratchRect, 3f, 3f, p);
        scratchPath.rewind();
        scratchPath.moveTo(cx + 14f, 315f);
        scratchPath.lineTo(cx + 35f, 326f);
        scratchPath.lineTo(cx + 35f, 354f);
        scratchPath.quadTo(cx + 35f, 364f, cx + 25f, 364f);
        scratchPath.lineTo(cx + 14f, 364f);
        c.drawPath(scratchPath, p);
        c.drawLine(cx - 42f, 368f, cx + 20f, 368f, p);
    }

    private void drawWarningTriangle(Canvas c, Paint p, float cx, float cy, float radius) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(255, 190, 38));
        scratchPath.rewind();
        scratchPath.moveTo(cx, cy - radius);
        scratchPath.lineTo(cx - radius * 0.92f, cy + radius * 0.75f);
        scratchPath.lineTo(cx + radius * 0.92f, cy + radius * 0.75f);
        scratchPath.close();
        c.drawPath(scratchPath, p);
        p.setColor(Color.rgb(54, 57, 59));
        scratchRect.set(cx - 3f, cy - 12f, cx + 3f, cy + 7f);
        c.drawRoundRect(scratchRect, 3f, 3f, p);
        c.drawCircle(cx, cy + 15f, 3.5f, p);
    }

    private void drawCollisionStar(Canvas c, Paint p, float cx, float cy, float radius) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(226, 159, 22));
        scratchPath.rewind();
        // 순정 그림처럼 굵은 다섯 꼭짓점 별
        for (int i = 0; i < 10; i++) {
            double a = -Math.PI / 2d + i * Math.PI / 5d;
            float r = (i & 1) == 0 ? radius : radius * 0.45f;
            float x = cx + (float) Math.cos(a) * r;
            float y = cy + (float) Math.sin(a) * r;
            if (i == 0) scratchPath.moveTo(x, y); else scratchPath.lineTo(x, y);
        }
        scratchPath.close();
        c.drawPath(scratchPath, p);
    }

    /**
     * Mirror the Genesis PAS11 six-zone parking display.  PAS11 levels are
     * preserved as 0..7; higher levels are rendered with increasing urgency.
     * Returns true only when a valid PAS11 frame contains an active sector.
     */
    private boolean drawParkingSensorPopup(Canvas c, Paint p, JSONObject s) {
        JSONObject sensors = s.optJSONObject("parkingSensors");
        if (sensors == null || !sensors.optBoolean("valid", false)) {
            return false;
        }
        int fl = parkingLevel(sensors, "fl");
        int fc = parkingLevel(sensors, "fc");
        int fr = parkingLevel(sensors, "fr");
        int rl = parkingLevel(sensors, "rl");
        int rc = parkingLevel(sensors, "rc");
        int rr = parkingLevel(sensors, "rr");
        if ((fl | fc | fr | rl | rc | rr) == 0) {
            return false;
        }
        // 2026-10-18 실차 can_printer: 계기판 앞 주차센서 고장 경고 중 PAS11 = 24 04 00 01
        // (앞 세 구역 모두 4, SystemOn 1), 정상은 00 00 00 00. 한쪽 세 구역이 모두
        // PARKING_FAULT_LEVEL 이면 거리 경고 대신 고장 표시. 뒤쪽은 같은 규칙을 가정.
        boolean frontFault = fl == PARKING_FAULT_LEVEL && fc == PARKING_FAULT_LEVEL
                && fr == PARKING_FAULT_LEVEL;
        boolean rearFault = rl == PARKING_FAULT_LEVEL && rc == PARKING_FAULT_LEVEL
                && rr == PARKING_FAULT_LEVEL;
        if (frontFault || rearFault) {
            drawParkingSensorFaultPopup(c, p, frontFault, rearFault);
            // 순정 계기판처럼 고장 아닌 쪽의 거리 경고는 같은 그림에 함께 보인다.
            final float fcy = PARKING_FAULT_CY;
            if (!frontFault) {
                drawParkingSector(c, p, WARNING_CX, fcy, 207f, 37f, fl);
                drawParkingSector(c, p, WARNING_CX, fcy, 251.5f, 37f, fc);
                drawParkingSector(c, p, WARNING_CX, fcy, 296f, 37f, fr);
            }
            if (!rearFault) {
                drawParkingSector(c, p, WARNING_CX, fcy, 27f, 37f, rr);
                drawParkingSector(c, p, WARNING_CX, fcy, 71.5f, 37f, rc);
                drawParkingSector(c, p, WARNING_CX, fcy, 116f, 37f, rl);
            }
            return true;
        }

        final float cx = WARNING_CX;
        final float cy = 290f;
        drawDarkWarningPanel(c, p, cx);
        text(c, p, lang("주차 거리 경고", "PARKING DISTANCE WARNING"),
                cx, WARNING_TOP + 52f, 27f, Color.rgb(240, 243, 246), Paint.Align.CENTER);

        // 순정 계기판과 같은 위에서 본 흰 차량. 여섯 감지 구역 호가 둘레에 뜬다.
        drawTopViewCar(c, p, cx, cy, 0.62f, null, null, false, false, false);

        // Android arc angles: 270 degrees is forward/up, 90 is rear/down.
        drawParkingSector(c, p, cx, cy, 207f, 37f, fl);
        drawParkingSector(c, p, cx, cy, 251.5f, 37f, fc);
        drawParkingSector(c, p, cx, cy, 296f, 37f, fr);
        drawParkingSector(c, p, cx, cy, 27f, 37f, rr);
        drawParkingSector(c, p, cx, cy, 71.5f, 37f, rc);
        drawParkingSector(c, p, cx, cy, 116f, 37f, rl);
        return true;
    }

    private static final int PARKING_FAULT_LEVEL = 4;
    private static final float PARKING_FAULT_CY = 272f;

    /**
     * 주차센서 고장 표시. 순정 계기판처럼 흰 차량 앞(뒤)에 회색 감지 띠와 노란
     * 경고 삼각형만 그린다(문구 없음). 그림은 94eb4cc 의 점검 표시와 같다.
     */
    private void drawParkingSensorFaultPopup(Canvas c, Paint p, boolean front, boolean rear) {
        final float cx = WARNING_CX;
        final float cy = PARKING_FAULT_CY;
        drawDarkWarningPanel(c, p, cx);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStrokeWidth(24f);
        p.setColor(Color.rgb(112, 118, 126));
        scratchRect.set(cx - 96f, cy - 96f, cx + 96f, cy + 96f);
        if (front) c.drawArc(scratchRect, 222f, 96f, false, p);
        if (rear) c.drawArc(scratchRect, 42f, 96f, false, p);
        drawTopViewCar(c, p, cx, cy, 0.62f, null, null, false, false, false);
        if (front) drawWarningTriangle(c, p, cx, cy - 136f, 22f);
        if (rear) drawWarningTriangle(c, p, cx, cy + 126f, 22f);
    }

    private int parkingLevel(JSONObject sensors, String key) {
        return Math.max(0, Math.min(7, sensors.optInt(key, 0)));
    }

    private void drawParkingSector(Canvas c, Paint p, float cx, float cy,
                                   float start, float sweep, int level) {
        if (level <= 0) {
            return;
        }
        int color = level >= 5 ? Color.rgb(238, 70, 62)
                : (level >= 3 ? Color.rgb(255, 183, 48) : Color.rgb(98, 207, 112));
        // Bring high urgency closer to the vehicle while retaining a larger,
        // easy-to-see stroke on the small external panel.
        float radius = level >= 5 ? 86f : (level >= 3 ? 99f : 112f);
        scratchRect.set(cx - radius, cy - radius, cx + radius, cy + radius);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(level >= 5 ? 14f : 11f);
        p.setColor(color);
        c.drawArc(scratchRect, start, sweep, false, p);
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    /**
     * 회전 카운트다운 팝업. carrot-wip carrot_serv.py `_update_countdown_alert()` 와
     * 같은 규칙이다. 다만 EON 이 아니라 앱에서 계산하므로 remote_hud.py 는 손대지 않는다.
     *
     *   남은초 = (turnDist - v) / v          (v: m/s)
     *   시작초 = clamp(kph/10 + 1, 6, 11)    (빠를수록 일찍 시작)
     *
     * 거리(turnDist)는 티맵 guidance_current.distance_m 이 그대로 온 값이라
     * 튀는 경우가 있어 단조감소로 묶는다.
     */
    private JSONObject turnCountdownAlert(JSONObject s) {
        JSONObject navi = s.optJSONObject("navi");
        if (navi == null || !navi.optBoolean("active", false)
                || !navi.optBoolean("guidanceLive", false)) {
            resetCountdown();
            return null;
        }

        // NOO 게이트. 티맵이 회전을 안내하는 것만으로는 뜨지 않고,
        // desire_helper 가 실제로 회전 조향을 잡았을 때(nooTurnDirection != 0)
        // 또는 lateral_planner 가 지도경로를 섞기 시작했을 때(nooMapBlend > 0) 뜬다.
        // 운전자가 반대 토크/지시등/브레이크로 취소하면 noo_driver_cancel 로
        // 방향이 0 이 되므로 팝업도 같이 사라진다.
        boolean nooOn = s.optBoolean("nooMode", false) || s.optInt("atcMode", 0) != 0;
        int nooDir = s.optInt("atcDirection", 0);
        double nooBlend = s.optDouble("atcBlend", 0d);
        if (!nooOn || (nooDir == 0 && nooBlend <= 0.005d)) {
            resetCountdown();
            return null;
        }
        int dist = navi.optInt("turnDist", -1);
        if (dist <= 0) {
            resetCountdown();
            return null;
        }
        int kph = Math.max(0, s.optInt("speed", 0));
        float v = kph / 3.6f;
        if (v < 1.0f) {
            // 정차 중엔 "남은초"가 무한대로 튄다. 카운트 자체를 하지 않는다.
            resetCountdown();
            return null;
        }

        int sec = (int) ((Math.max(dist - v, 1f) / v) + 0.5f);
        if (sec > 11) {
            resetCountdown();
            return null;
        }
        if (sec > countdownLastSec) {
            sec = countdownLastSec;
        }
        countdownLastSec = sec;

        int maxSec = Math.min(11, Math.max(6, kph / 10 + 1));
        if (sec > maxSec) {
            return null;
        }

        long now = SystemClock.elapsedRealtime();
        if (sec <= 0) {
            if (countdownZeroAtMs == 0L) {
                countdownZeroAtMs = now;
            }
            if (now - countdownZeroAtMs > 800L) {
                return null;
            }
        } else {
            countdownZeroAtMs = 0L;
        }

        // 방향은 NOO 가 실제로 잡은 쪽을 우선한다(티맵 turn_type 보다 신뢰도가 높다).
        String turn = nooDir < 0 ? lang("좌회전", "LEFT")
                : nooDir > 0 ? lang("우회전", "RIGHT")
                : turnWord(navi.optInt("turnType", 0), navi.optString("title", ""));
        String head = sec <= 0 ? turn
                : (Integer.toString(sec) + lang("초 후 ", "s  ") + turn);
        String title = navi.optString("title", "");
        if (title.length() > 16) {
            title = title.substring(0, 16);
        }
        String detail = title.length() > 0 ? title + "  ·  " + distanceText(dist) : distanceText(dist);
        // 지도경로 혼합률. 조향을 얼마나 지도에 맡기고 있는지 바로 보인다.
        if (nooBlend > 0.005d) {
            detail = detail + "  ·  NOO " + Math.round(nooBlend * 100d) + "%";
        } else {
            detail = detail + "  ·  NOO";
        }

        JSONObject box = new JSONObject();
        try {
            box.put("text1", head);
            box.put("text2", detail);
            // 3초 이하면 주황 테두리(drawAlert 의 prompt 색), 그 전엔 흰색.
            box.put("status", sec <= 3 ? "prompt" : "");
            box.put("size", "small");
        } catch (JSONException e) {
            return null;
        }
        return box;
    }

    private void resetCountdown() {
        countdownLastSec = 100;
        countdownZeroAtMs = 0L;
    }

    /** 카운트다운 문구용 회전 이름. 화살표는 이미 TBT 행에 있으니 글자만 쓴다. */
    private String turnWord(int type, String label) {
        switch (turnDirection(type, label)) {
            case TURN_LEFT:
                return lang("좌회전", "LEFT");
            case TURN_RIGHT:
                return lang("우회전", "RIGHT");
            case TURN_SLIGHT_LEFT:
            case TURN_STRAIGHT_LEFT:
                return lang("좌측방향", "KEEP LEFT");
            case TURN_SLIGHT_RIGHT:
            case TURN_STRAIGHT_RIGHT:
                return lang("우측방향", "KEEP RIGHT");
            case TURN_LEFT_RIGHT:
                return lang("좌우분기", "SPLIT");
            case TURN_UTURN:
                return lang("유턴", "U-TURN");
            case TURN_ARRIVE:
                return lang("목적지", "ARRIVE");
            default:
                return lang("직진", "STRAIGHT");
        }
    }

    /** 연속 공백을 한 칸으로 (renderer.py 의 " ".join(split()) 과 동일) */
    private static String collapse(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().replaceAll("\\s+", " ");
    }

    /**
     * 야간 전조등. 자차(뒷모습) 앞쪽 양 끝에서 도로 위로 퍼지며 옅어지는 따뜻한 흰빛
     * 두 줄기를 SCREEN 으로 겹쳐 그린다. 가장자리는 흐리게 해 실제 빛처럼 보이게 한다.
     */
    private void drawEgoHeadlights(Canvas c, Paint p, float carTop) {
        // 모양은 차 위치만으로 정해져 바뀌지 않는다. 흐림(BlurMaskFilter)은 소프트웨어
        // 캔버스에서 비싸므로 한 번만 비트맵에 그려 두고, 매 프레임은 그 비트맵만 얹는다.
        if (headlightBitmap == null || headlightBitmap.isRecycled() || headlightCarTop != carTop) {
            buildHeadlightBitmap(carTop);
        }
        if (headlightBitmap == null) return;
        int save = c.save();
        c.clipRect(0f, ModelWorldGL.TOP, DRIVE_W, ModelWorldGL.BOTTOM);
        p.setShader(null);
        p.setXfermode(HEADLIGHT_BLEND);
        p.setAlpha(255);
        p.setFilterBitmap(false);
        c.drawBitmap(headlightBitmap, headlightLeft, headlightTop, p);
        p.setXfermode(null);
        c.restoreToCount(save);
    }

    private void buildHeadlightBitmap(float carTop) {
        if (headlightBitmap != null && !headlightBitmap.isRecycled()) headlightBitmap.recycle();
        headlightBitmap = null;
        float width = EGO_CAR_WIDTH;
        float nearY = carTop + 6f;                   // 차 앞 범퍼 근처(차 그림 뒤에 숨는다)
        float farY = Math.max(ModelWorldGL.TOP, nearY - HEADLIGHT_REACH);
        float pad = 28f;                              // 흐림이 번지는 여백
        float halfSpan = width * (0.30f + HEADLIGHT_SPREAD + HEADLIGHT_FAR_HALF * 0.5f) + pad;
        headlightLeft = (float) Math.floor(DRIVE_MID - halfSpan);
        headlightTop = (float) Math.floor(farY - pad);
        int bw = (int) Math.ceil(2f * halfSpan) + 2;
        int bh = (int) Math.ceil(nearY + pad - headlightTop) + 2;
        Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            return;
        }
        Canvas bc = new Canvas(bitmap);
        bc.translate(-headlightLeft, -headlightTop);
        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        bp.setStyle(Paint.Style.FILL);
        bp.setMaskFilter(HEADLIGHT_BLUR);
        bp.setShader(new LinearGradient(0f, nearY, 0f, farY,
                new int[]{Color.argb(135, 255, 243, 213), Color.argb(60, 255, 243, 213),
                        Color.argb(25, 255, 243, 213), Color.argb(0, 255, 243, 213)},
                new float[]{0f, 0.35f, 0.70f, 1f}, Shader.TileMode.CLAMP));
        Path path = new Path();
        for (int side = -1; side <= 1; side += 2) {
            float lamp = DRIVE_MID + side * width * 0.30f;          // 램프 위치
            float drift = side * width * HEADLIGHT_SPREAD;          // 바깥으로 퍼짐
            path.rewind();
            path.moveTo(lamp - width * HEADLIGHT_NEAR_HALF * 0.5f, nearY);
            path.lineTo(lamp + width * HEADLIGHT_NEAR_HALF * 0.5f, nearY);
            path.lineTo(lamp + drift + width * HEADLIGHT_FAR_HALF * 0.5f, farY);
            path.lineTo(lamp + drift - width * HEADLIGHT_FAR_HALF * 0.5f, farY);
            path.close();
            bc.drawPath(path, bp);
        }
        headlightBitmap = bitmap;
        headlightCarTop = carTop;
    }

    /** 자차 PNG의 실제 후미등 렌즈 위치에는 브레이크등을 표시한다. */
    private void drawEgoBrakeLamps(Canvas c, Paint p, RectF carRect, JSONObject s) {
        if (!s.optBoolean("brakeLights", false)) {
            return;
        }
        drawEgoRearLamp(c, p, carRect, true, 0.535f, 0.055f,
                Color.argb(125, 255, 18, 28), Color.argb(235, 255, 30, 42));
        drawEgoRearLamp(c, p, carRect, false, 0.535f, 0.055f,
                Color.argb(125, 255, 18, 28), Color.argb(235, 255, 30, 42));
    }

    private static void recordTurnSignalStarts(JSONObject previous, JSONObject current, long now)
            throws JSONException {
        boolean left = current.optBoolean("leftBlinker", false);
        boolean right = current.optBoolean("rightBlinker", false);
        long leftStart = previous == null ? 0L : previous.optLong(LEFT_BLINK_START);
        long rightStart = previous == null ? 0L : previous.optLong(RIGHT_BLINK_START);
        // If hazard lamps join a single indicator, start both at the same phase.
        if (left && right && (leftStart == 0L || rightStart == 0L)) {
            leftStart = rightStart = now;
        }
        current.put(LEFT_BLINK_START, left ? (leftStart == 0L ? now : leftStart) : 0L);
        current.put(RIGHT_BLINK_START, right ? (rightStart == 0L ? now : rightStart) : 0L);
    }

    private static boolean turnLampOn(JSONObject current, String key, long now) {
        long start = current.optLong(key);
        return start > 0L && ((Math.max(0L, now - start) / TURN_SIGNAL_BLINK_MS) & 1L) == 0L;
    }

    /** 브레이크등 바로 아래에서 차량 신호의 시작 시각을 기준으로 깜박인다. */
    private void drawEgoTurnLamps(Canvas c, Paint p, RectF carRect, JSONObject s) {
        long now = SystemClock.elapsedRealtime();
        if (turnLampOn(s, LEFT_BLINK_START, now)) {
            drawEgoTurnLamp(c, p, carRect, true);
        }
        if (turnLampOn(s, RIGHT_BLINK_START, now)) {
            drawEgoTurnLamp(c, p, carRect, false);
        }
    }

    private void drawEgoTurnLamp(Canvas c, Paint p, RectF carRect, boolean left) {
        // 원래 폭을 유지하면서 브레이크등에 자연스럽게 붙이고, 세로만 살짝 두껍게 한다.
        drawEgoRearLamp(c, p, carRect, left, 0.650f, 0.062f,
                Color.argb(120, 118, 76, 0), Color.argb(245, 226, 156, 18));
    }

    private void drawEgoRearLamp(Canvas c, Paint p, RectF carRect, boolean left,
                                 float centerY, float halfHeight,
                                 int strokeColor, int fillColor) {
        float width = carRect.width();
        float height = carRect.height();
        float centerX = left ? 0.225f : 0.775f;
        float halfWidth = 0.125f * TURN_LAMP_SCALE;
        halfHeight *= TURN_LAMP_SCALE;
        float x0 = carRect.left + width * (centerX - halfWidth);
        float x1 = carRect.left + width * (centerX + halfWidth);
        float y0 = carRect.top + height * (centerY - halfHeight);
        float y1 = carRect.top + height * (centerY + halfHeight);

        // 후미등 사진의 안쪽은 좁고 바깥쪽은 높은 사다리꼴이다.
        float inner = width * 0.025f;
        scratchPath.rewind();
        if (left) {
            scratchPath.moveTo(x0, y0);
            scratchPath.lineTo(x1 - inner, y0 + height * 0.018f);
            scratchPath.lineTo(x1, y1 - height * 0.012f);
            scratchPath.lineTo(x0 + inner, y1);
        } else {
            scratchPath.moveTo(x1, y0);
            scratchPath.lineTo(x0 + inner, y0 + height * 0.018f);
            scratchPath.lineTo(x0, y1 - height * 0.012f);
            scratchPath.lineTo(x1 - inner, y1);
        }
        scratchPath.close();

        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(3f, width * 0.045f));
        p.setColor(strokeColor);
        c.drawPath(scratchPath, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fillColor);
        c.drawPath(scratchPath, p);
        p.setAlpha(255);
    }

    private int ink() {
        if (lightsOnBadge) return Color.rgb(245, 248, 250);
        if (skyBand) {
            return skyLightInk ? Color.rgb(245, 248, 250) : Color.rgb(18, 18, 18);
        }
        return frameDark ? Color.rgb(238, 242, 246) : Color.rgb(18, 18, 18);
    }

    private int dim() {
        if (lightsOnBadge) return Color.rgb(196, 206, 214);
        if (skyBand) {
            return skyLightInk ? Color.rgb(196, 206, 214) : Color.rgb(86, 92, 98);
        }
        return frameDark ? Color.rgb(140, 152, 163) : Color.rgb(104, 111, 116);
    }

    private int muted() {
        if (skyBand) {
            return skyLightInk ? Color.rgb(150, 160, 174) : Color.rgb(140, 148, 158);
        }
        return frameDark ? Color.rgb(88, 98, 108) : Color.rgb(174, 179, 182);
    }

    private int cardBg() {
        return frameDark ? Color.rgb(24, 30, 38) : Color.rgb(232, 235, 237);
    }

    private int cardEdge() {
        return frameDark ? Color.rgb(60, 70, 82) : Color.rgb(158, 166, 171);
    }


    /** 속도 숫자. 기준선을 84 -> SPEED_BASELINE(118, 예전 KM 라벨 자리)까지 내려서
     *  위쪽에 RPM 아크가 잘리지 않고 들어갈 공간을 만든다. 단위(KM) 라벨은 쓰지
     *  않는다. 세 자리(100km/h 이상)에서는 72px 로 줄여 아크 안쪽에 들어가게 한다. */
    // 왼쪽 원형 속도·RPM 게이지(순정 12.3인치 계기판 배치): 두꺼운 흰 링, 아래가 열린 270°.
    private static final float RING_CX = 215f;
    private static final float RING_CY = 380f;
    private static final float RING_R = 126f;      // 링 띠 중심 반지름
    private static final float RING_BAND = 54f;    // 링 띠 두께
    private static final float RING_START = 135f;
    private static final float RING_SWEEP = 270f;
    // 2026-10-22 배치: 게이지 오른쪽 한 줄(x=SIGN_COL_X)에 위에서부터 방지턱 → 과속카메라 →
    // 도로 제한속도(LIMIT) → 크루즈 설정속도(SET), SET 오른쪽에 감속(적용)속도 작은 원.
    // 아래 기준선(SIGN_BASELINE)은 x1000rpm 글자 밑선(RING_CY+155)이고 "SET"·감속 출처 글자가 여기 맞는다.
    // 방지턱·과속카메라 남은거리는 그림 오른쪽에 그림 아래선에 맞춰 쓴다. 좌표는 화면 기준이고
    // 각 그림은 scaleAbout(SIGN_SCALE) 로 기준점을 중심으로 85% 로 그린다.
    private static final float SIGN_COL_X = 427f;
    private static final float SIGN_BASELINE = 535f;
    private static final float SIGN_GAP = 14f;          // LIMIT 글자 밑선 ~ SET 원 윗선
    private static final float CAM_X = SIGN_COL_X;
    // 2026-11-07 요청: 과속카메라 원 윗선(빨간 테두리 바깥)을 게이지 링 바깥 윗선
    // (RING_CY - RING_R - RING_BAND/2 = 227)에 맞춘다. 원 반지름 36 x CAM_ICON_SCALE(1.15) +
    // 테두리 절반 3 x 1.15, 화면에서는 SIGN_SCALE(0.85) 배 → 227 + 38.1.
    private static final float CAM_Y = 227f + (36f + 3f) * 1.15f * 0.85f;
    /** 방지턱 그림의 기준점. 보이는 아래선이 과속카메라 원 윗선보다 10px 위에 온다. */
    private static final float BUMP_Y = 221.4f - (298f - CAM_Y);   // 카메라와 같이 올린다
    /** hud_speed_bump.png(120x150)에서 그림이 실제로 끝나는 세로 위치(아래 투명 여백 제외). */
    private static final float BUMP_VISIBLE_BOTTOM = 128f / 150f;
    // 과속카메라·방지턱: 그림은 1.15배, 아래 거리(·구간 평균) 글자는 1.2배(2026-10-15 요청).
    // 그림이 커진 만큼 글자를 아래로 내린다.
    private static final float CAM_ICON_SCALE = 1.15f;
    private static final float CAM_TEXT_SIZE = 18f * 1.2f;
    /** 그림 옆 남은거리 글자(예전 아래 글자의 1.7배, 2026-10-22). */
    private static final float CAM_SIDE_TEXT_SIZE = CAM_TEXT_SIZE * 1.7f;
    // 주행모드 핸들(인게이지) 표시: 방지턱 자리 위. 네비모드는 NAVI_WHEEL_X/Y 로 옮긴다.
    private static final float WHEEL_X = SIGN_COL_X;
    private static final float WHEEL_Y = 130f;
    // 크루즈 설정속도(SET): "SET" 글자 밑선이 SIGN_BASELINE 에 온다(글자는 기준점 아래 55 x 0.85).
    private static final float SET_X = SIGN_COL_X;
    private static final float SET_Y = SIGN_BASELINE - 55f * 0.85f;
    /** 도로 제한속도 원: SET 과 같은 크기. "LIMIT" 글자 밑선이 SET 원 윗선보다 SIGN_GAP 위. */
    // 2026-11-07 요청: LIMIT 원 중심을 과속카메라 원 중심(CAM_Y)과 SET 원 중심의 정확히 가운데에.
    // 원 중심은 기준점보다 (SET_R - 36) x 0.85 위에 그려진다(drawRoadLimit / drawSetSpeed).
    private static final float LIMIT_Y = (CAM_Y + (SET_Y - (36f * 1.15f - 36f) * 0.85f)) / 2f
            + (36f * 1.15f - 36f) * 0.85f;
    /**
     * 감속(적용)속도 원: SET 원과 같은 크기·같은 높이, SET 오른쪽.
     * 숫자는 SET 숫자, 원인 글자는 원 오른쪽 아래(과속카메라 남은거리 글자와 같은 크기·색).
     */
    private static final float APPLY_R = 36f * 1.15f * 0.85f;
    private static final float APPLY_X = SIGN_COL_X + 36f * 1.15f * 0.85f + 12f + APPLY_R;
    private static final float APPLY_Y = SIGN_BASELINE - 55f * 0.85f - (36f * 1.15f - 36f) * 0.85f;
    // 휠·과속카메라·SET 원은 원래 그림(반지름 36)의 85% 로 그린다.
    private static final float SIGN_SCALE = 0.85f;
    /** LIMIT·SET 글자: 감속 출처(CURVE 등)·카메라 거리 글자와 같은 크기, 굵기는 "x1000rpm" 글자와 같게(textNormal). */
    private static final float SIGN_LABEL_SIZE = CAM_SIDE_TEXT_SIZE;
    /**
     * LIMIT·SET 글자 밑선(기준점 아래, 원 그림 배율 기준). 원 아래선(cy + 39.5, 테두리 포함)
     * + 간격 4.7 + 대문자 높이(0.72 x SIGN_LABEL_SIZE) 이라 글자가 원과 겹치지 않는다(SET 글자).
     */
    private static final float SIGN_LABEL_BASE = 39.5f + 4.7f + 0.72f * SIGN_LABEL_SIZE;
    private static final float TOP_ROW_SCALE = 1.1f;
    // 아래 정보줄 기준선
    private static final float INFO_Y = 702f;
    // 연료량 신호가 없어 주행가능거리로 연료 막대를 추정한다(만충 약 650 km).
    private static final float FULL_RANGE_KM = 650f;
    // CF_Clu_FuelDispLvl 는 계기판 연료 칸 수보다 1 크다. DH 계기판 16칸 중 15칸일 때 원값 16
    // (2026-10-23 EON 에서 확인). 그래서 켜진 칸 = 원값 - 1 로 쓴다.
    private static final int FUEL_DISP_OFFSET = 1;
    /** 연료·냉각수 막대 칸 수(DH 계기판과 같게). */
    private static final int GAUGE_SEGMENTS = 16;
    /** 정상 수온(75~105°C)일 때 계기판 냉각수 칸 수. */
    private static final int COOLANT_NORMAL_SEGMENTS = 7;
    // 연료 막대: 주행가능거리 숫자 뒤부터 속도 원 오른쪽 아래까지(2026-10-23 요청으로 넓힘).
    private static final float FUEL_GAUGE_LEFT = 178f;
    private static final float FUEL_GAUGE_RIGHT = 364f;
    /** 연료·냉각수 칸 두께. */
    private static final float GAUGE_BAR_H = 10f;
    // 오른쪽 EON HUD 박스: EON onroad.cc drawCarrotHud 의 475x495 패널을 그 좌표 그대로 축소해 그린다.
    private static final float EON_BOX_LEFT = 865f;
    // 냉각수 막대: EON 박스 왼쪽(네비모드는 도착정보 바 오른쪽) ~ 총주행거리 앞.
    private static final float COOL_GAUGE_LEFT = EON_BOX_LEFT - 20f;
    private static final float COOL_GAUGE_RIGHT = EON_BOX_LEFT + 122f;
    private static final float EON_BOX_TOP = 225f;
    private static final float EON_BOX_W = 270f;
    private static final float EON_BOX_SCALE = EON_BOX_W / 475f;
    private static final float EON_BOX_BOTTOM = 507f;
    private static final float EON_BOX_H = (EON_BOX_BOTTOM - EON_BOX_TOP) / EON_BOX_SCALE;
    // 경고 팝업(폭 360, cx=WARNING_CX)은 EON 박스와 같은 크기로 줄여 그 위에 덮는다.
    private static final float WARNING_CX = 960f;
    private static final float WARNING_SCALE = EON_BOX_W / 360f;
    private static final float WARNING_TOP = 257f - (EON_BOX_BOTTOM - EON_BOX_TOP) / WARNING_SCALE / 2f;
    // 제네시스 순정 계기판처럼 RPM·연료·냉각수 게이지를 짙은 청록 → 밝은 하늘색으로 채운다.
    private static final int GAUGE_DEEP = Color.rgb(0, 92, 118);
    private static final int GAUGE_BRIGHT = Color.rgb(96, 232, 255);
    private static final int GAUGE_RED_DEEP = Color.rgb(150, 24, 30);
    private static final int GAUGE_RED = Color.rgb(255, 84, 84);
    private static final BlurMaskFilter GAUGE_GLOW = new BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL);
    private static final int CAMERA_OVERSPEED_MARGIN_KPH = 5;
    private static final long CAMERA_WARNING_BLINK_MS = 500L;
    /** 과속카메라 번짐이 안쪽 테두리 안으로 들어가는 깊이(px). */
    private static final float CAMERA_GLOW_DEPTH = 45f;
    private Shader cameraGlowShader;

    private static boolean cameraWarningOn(JSONObject s, boolean speedLive, long now) {
        int limit = s.optInt("camera", 0);
        int distance = s.optInt("cameraDist", 0);
        // This visual warning uses live vehicle speed, independent of cruise
        // engagement. The control-side camera deceleration stays unchanged.
        return speedLive && limit > 0 && distance > 0
                && s.optInt("speed", -1) >= limit + CAMERA_OVERSPEED_MARGIN_KPH
                && (now / CAMERA_WARNING_BLINK_MS & 1L) == 0L;
    }

    private void drawSpeedRing(Canvas c, Paint p, int speed, int rpm, float redline,
                               boolean cameraWarningOn) {
        float limit = redline > 100f ? redline : 6500f;
        float frac = rpm < 0 ? 0f : Math.max(0f, Math.min(1f, rpm / limit));
        float redFrac = Math.max(0f, Math.min(1f, 5000f / limit));
        float outer = RING_R + RING_BAND / 2f;
        float inner = RING_R - RING_BAND / 2f;
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        // 그림자 -> 흰 띠 -> 바깥/안쪽 테두리 순서로 순정 링처럼 입체감을 준다.
        p.setStrokeWidth(RING_BAND + 6f);
        p.setColor(frameDark ? Color.argb(120, 0, 0, 0) : Color.argb(40, 40, 50, 60));
        scratchRect.set(RING_CX - RING_R, RING_CY - RING_R + 4f, RING_CX + RING_R, RING_CY + RING_R + 4f);
        c.drawArc(scratchRect, RING_START, RING_SWEEP, false, p);
        p.setStrokeWidth(RING_BAND);
        p.setColor(frameDark ? Color.rgb(52, 60, 70) : Color.rgb(250, 250, 252));
        scratchRect.set(RING_CX - RING_R, RING_CY - RING_R, RING_CX + RING_R, RING_CY + RING_R);
        c.drawArc(scratchRect, RING_START, RING_SWEEP, false, p);
        p.setStrokeWidth(3f);
        p.setColor(frameDark ? Color.rgb(96, 106, 118) : Color.rgb(206, 209, 214));
        scratchRect.set(RING_CX - outer, RING_CY - outer, RING_CX + outer, RING_CY + outer);
        c.drawArc(scratchRect, RING_START, RING_SWEEP, false, p);
        p.setColor(frameDark ? Color.rgb(82, 92, 104) : Color.rgb(186, 190, 196));
        scratchRect.set(RING_CX - inner, RING_CY - inner, RING_CX + inner, RING_CY + inner);
        c.drawArc(scratchRect, RING_START, RING_SWEEP, false, p);
        // 띠 양 끝 마감선
        for (float deg : new float[]{RING_START, RING_START + RING_SWEEP}) {
            double r = Math.toRadians(deg);
            float cos = (float) Math.cos(r), sin = (float) Math.sin(r);
            c.drawLine(RING_CX + inner * cos, RING_CY + inner * sin,
                    RING_CX + outer * cos, RING_CY + outer * sin, p);
        }
        // RPM: 두꺼운 띠 안을 채운다(테두리 안쪽까지). 제네시스 순정처럼 시작은 짙은 청록,
        // 바늘 쪽 끝은 밝은 하늘색 그라데이션에 은은한 빛을 두르고, 5000rpm 이후는 빨강으로 이어진다.
        if (frac > 0f) {
            float rr = RING_R;
            scratchRect.set(RING_CX - rr, RING_CY - rr, RING_CX + rr, RING_CY + rr);
            float sweep = RING_SWEEP * frac;
            // 그라데이션 이음매(0°)가 호 시작에 걸리지 않게 4° 앞에서 시작한다.
            float off = 4f / 360f;
            float end = off + sweep / 360f;
            int[] colors;
            float[] stops;
            if (frac > redFrac) {
                float red = off + RING_SWEEP * redFrac / 360f;
                colors = new int[]{GAUGE_DEEP, GAUGE_DEEP, GAUGE_BRIGHT, GAUGE_RED_DEEP, GAUGE_RED};
                stops = new float[]{0f, off, red, Math.min(end, red + 0.002f), end};
            } else {
                colors = new int[]{GAUGE_DEEP, GAUGE_DEEP, GAUGE_BRIGHT};
                stops = new float[]{0f, off, Math.max(end, off + 0.002f)};
            }
            SweepGradient gradient = new SweepGradient(RING_CX, RING_CY, colors, stops);
            Matrix rotate = new Matrix();
            rotate.setRotate(RING_START - 4f, RING_CX, RING_CY);
            gradient.setLocalMatrix(rotate);
            p.setShader(gradient);
            p.setStrokeCap(Paint.Cap.BUTT);
            // 은은한 빛: 같은 호를 흐리게 먼저 깐다
            p.setMaskFilter(GAUGE_GLOW);
            p.setAlpha(150);
            p.setStrokeWidth(RING_BAND - 2f);
            c.drawArc(scratchRect, RING_START, sweep, false, p);
            p.setMaskFilter(null);
            p.setAlpha(255);
            p.setStrokeWidth(RING_BAND - 6f);
            c.drawArc(scratchRect, RING_START, sweep, false, p);
            p.setShader(null);
            // 끝(바늘 자리)에 밝은 선
            double tip = Math.toRadians(RING_START + sweep);
            float cos = (float) Math.cos(tip), sin = (float) Math.sin(tip);
            p.setStrokeWidth(3f);
            p.setColor(frac > redFrac ? Color.rgb(255, 214, 214) : Color.rgb(214, 250, 255));
            c.drawLine(RING_CX + (inner + 3f) * cos, RING_CY + (inner + 3f) * sin,
                    RING_CX + (outer - 3f) * cos, RING_CY + (outer - 3f) * sin, p);
            p.setStrokeCap(Paint.Cap.BUTT);
        }
        // 과속카메라: 바깥 테두리는 진한 빨강, 안쪽으로 갈수록(링 띠 → 안쪽 테두리 안쪽
        // CAMERA_GLOW_DEPTH 까지) 연해지는 빨간 번짐. 속도 숫자는 그 위에 그대로 그린다.
        if (cameraWarningOn) {
            float fadeEnd = inner - CAMERA_GLOW_DEPTH;
            if (cameraGlowShader == null) {
                float start = fadeEnd / outer;
                // 바깥으로 갈수록 빠르게 진해지게(대략 거듭제곱 1.6) 중간 색을 몇 개 둔다.
                cameraGlowShader = new RadialGradient(RING_CX, RING_CY, outer,
                        new int[]{Color.argb(0, 235, 24, 32), Color.argb(0, 235, 24, 32),
                                Color.argb(36, 235, 24, 32), Color.argb(105, 235, 24, 32),
                                Color.argb(217, 235, 24, 32)},
                        new float[]{0f, start, start + (1f - start) * 0.4f,
                                start + (1f - start) * 0.7f, 1f},
                        Shader.TileMode.CLAMP);
            }
            p.setMaskFilter(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setShader(cameraGlowShader);
            p.setStrokeWidth(outer - fadeEnd);
            float mid = (outer + fadeEnd) / 2f;
            scratchRect.set(RING_CX - mid, RING_CY - mid, RING_CX + mid, RING_CY + mid);
            c.drawArc(scratchRect, RING_START, RING_SWEEP, false, p);
            p.setShader(null);
            p.setStrokeWidth(4f);
            p.setColor(Color.rgb(235, 24, 32));
            scratchRect.set(RING_CX - outer, RING_CY - outer,
                    RING_CX + outer, RING_CY + outer);
            c.drawArc(scratchRect, RING_START, RING_SWEEP, false, p);
        }
        int numberInk = frameDark ? Color.rgb(236, 240, 243) : Color.rgb(40, 44, 48);
        String value = speed < 0 ? "--" : Integer.toString(speed);
        text(c, p, value, RING_CX, RING_CY + 31f, value.length() < 3 ? 108f : 90f, numberInk, Paint.Align.CENTER);
        textNormal(c, p, "km/h", RING_CX, RING_CY + 69f, 23f, numberInk, Paint.Align.CENTER);
        if (rpm >= 0) {
            text(c, p, String.format(Locale.US, "%.1f", rpm / 1000f), RING_CX, RING_CY + 133f,
                    40f, numberInk, Paint.Align.CENTER);
            textNormal(c, p, "x1000rpm", RING_CX, RING_CY + 155f, 17f, numberInk, Paint.Align.CENTER);
        }
    }

    private int scaleAbout(Canvas c, float x, float y) {
        int save = c.save();
        c.translate(x, y);
        c.scale(SIGN_SCALE, SIGN_SCALE);
        c.translate(-x, -y);
        return save;
    }

    /** 도로 왼쪽: 인게이지 휠, 그 아래 방지턱/과속카메라. 게이지 아래: SET 원과 감속(적용)속도. */
    private void drawLimitSign(Canvas c, Paint p, JSONObject s, boolean stale, boolean enabled) {
        int steerWarning = s.optBoolean("steerFaultPermanent", false) ? 2
                : (s.optBoolean("steerFaultTemporary", false) ? 1 : 0);
        int wheelSave = c.save();
        if (naviLayout) {
            // 네비모드: 핸들(인게이지) 표시는 팝업 오른쪽 상단 옆.
            c.translate(NAVI_WHEEL_X - WHEEL_X, NAVI_WHEEL_Y - WHEEL_Y);
        }
        int signSave = scaleAbout(c, WHEEL_X, WHEEL_Y);
        drawSteeringWheel(c, p, WHEEL_X, WHEEL_Y, (float) s.optDouble("steer", 0d), enabled, steerWarning);
        c.restoreToCount(signSave);
        c.restoreToCount(wheelSave);
        // 방지턱은 과속카메라와 따로(위) 그려 둘이 동시에 보일 수 있다.
        int bumpDist = stale ? 0 : (int) Math.round(s.optDouble("bumpDist", 0d));
        if (bumpDist > 0) {
            signSave = scaleAbout(c, CAM_X, BUMP_Y);
            drawBumpIcon(c, p, CAM_X, BUMP_Y, bumpDist);
            c.restoreToCount(signSave);
        }
        if (!stale) {
            signSave = scaleAbout(c, CAM_X, CAM_Y);
            drawCamera(c, p, CAM_X, CAM_Y, s.optInt("camera", 0), s.optInt("cameraDist", 0),
                    s.optBoolean("cameraSection", false), s.optInt("cameraSectionAvg", 0),
                    s.optBoolean("cameraRear", false), s.optBoolean("cameraRearHold", false));
            c.restoreToCount(signSave);
        }
        // 도로 제한속도(파란 원 + LIMIT). EON 박스 LIMIT 칸은 그대로 둔다.
        int roadLimit = stale ? 0 : s.optInt("limit", 0);
        if (roadLimit > 0 && roadLimit < 255) {
            signSave = scaleAbout(c, SET_X, LIMIT_Y);
            drawRoadLimit(c, p, SET_X, LIMIT_Y, roadLimit);
            c.restoreToCount(signSave);
        }
        // 크루즈 설정속도(SET 원), 그 오른쪽 감속(적용)속도(주황 테두리 작은 원)
        signSave = scaleAbout(c, SET_X, SET_Y);
        drawSetSpeed(c, p, SET_X, SET_Y, s.optInt("set", 0), enabled, s);
        c.restoreToCount(signSave);
        int apply = s.optInt("applySpeed", 0);
        if (!stale && enabled && apply > 0) {
            drawApplySpeed(c, p, apply, s.optString("applySource", ""));
        }
    }

    /** 계기판처럼 GAUGE_SEGMENTS 칸으로 끊어 그린다. lit = 켜진 칸 수(왼쪽부터). */
    private void drawInfoGauge(Canvas c, Paint p, float left, float right, int lit,
                               String lo, String hi, boolean warn) {
        float y = INFO_Y - 5f;
        float gap = 2f;
        float cell = (right - left + gap) / GAUGE_SEGMENTS;
        int on = Math.max(0, Math.min(GAUGE_SEGMENTS, lit));
        int track = frameDark ? Color.rgb(84, 94, 106) : Color.rgb(205, 209, 214);
        // 켜진 칸은 계기판처럼 테마색(밤 흰색 / 낮 검정), 경고만 빨강.
        int fill = warn ? GAUGE_RED : ink();
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < GAUGE_SEGMENTS; i++) {
            float x1 = left + i * cell;
            p.setColor(i < on ? fill : track);
            c.drawRect(x1, y - GAUGE_BAR_H / 2f, x1 + cell - gap, y + GAUGE_BAR_H / 2f, p);
        }
        // 계기판처럼 칸 위에 가는 선과 0·1/4·1/2·3/4·끝 눈금(4칸마다)을 그린다.
        float lineY = y - GAUGE_BAR_H / 2f - 5f;
        float barRight = left + GAUGE_SEGMENTS * cell - gap;
        p.setColor(ink());
        c.drawRect(left, lineY - 0.5f, barRight, lineY + 0.5f, p);
        for (int q = 0; q <= 4; q++) {
            float x = q == 4 ? barRight - 0.6f : left + q * 4 * cell + (q == 0 ? 0.6f : -gap / 2f);
            c.drawRect(x - 0.6f, lineY - 0.5f, x + 0.6f, y - GAUGE_BAR_H / 2f - 1f, p);
        }
        text(c, p, lo, left, lineY - 8f, 22f, ink(), Paint.Align.CENTER);
        text(c, p, hi, right, lineY - 8f, 22f, ink(), Paint.Align.CENTER);
    }

    // EON 블루투스 리모컨 표시: 왼쪽 위 등화·경고등 배지(11~60, TOP_ROW_SCALE 1.1 로 화면 10~62.4)
    // 바로 아래(2026-11-07 요청). 평소엔 연결 상태 한 줄, 명령이 들어오면 REMOTE_EVENT_MS 동안
    // 같은 크기 상자에 명령·결과를 보여 준다(크기·글자 통일 요청).
    private static final float REMOTE_LEFT = 10f;
    private static final float REMOTE_RIGHT = 300f;
    private static final float REMOTE_TOP = 62.4f + 8f;
    private static final float REMOTE_LINE_H = 36f;
    private static final float REMOTE_BOTTOM = REMOTE_TOP + REMOTE_LINE_H;
    private static final float REMOTE_TEXT_SIZE = 22f;
    private static final long REMOTE_EVENT_MS = 1500L;
    private int remoteSeq = -1;
    private long remoteShowUntil;
    private String remoteCmd = "", remoteResult = "";
    private boolean remoteOk;

    // DH B-CAN 깜빡이 ESP32(bcan_blinker) 표시: 리모컨 상자 바로 아래, 같은 크기(2026-11-14 요청).
    // link: 0 ESP32 없음, 1 B-CAN 없음, 2 준비됨, 3 버스 오류. 원터치 요청 결과는 3초 동안 보여 준다.
    private static final float BLINKER_GAP = 6f;
    private void drawBlinkerStatus(Canvas c, Paint p, JSONObject b, float top) {
        if (b == null) {
            return;
        }
        int link = b.optInt("link", 0);
        int dot = link == 2 ? Color.rgb(70, 220, 120) : link == 3 ? Color.rgb(255, 80, 80)
                : link == 1 ? Color.rgb(255, 190, 60) : Color.rgb(150, 150, 150);
        boolean event = b.has("seq");
        boolean ok = b.optBoolean("ok", false);
        int edge = event ? (ok ? Color.rgb(80, 200, 255) : Color.rgb(255, 170, 60)) : dot;
        float bottom = top + REMOTE_LINE_H;
        float radius = REMOTE_LINE_H / 2f;

        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(175, 0, 0, 0));
        scratchRect.set(REMOTE_LEFT, top, REMOTE_RIGHT, bottom);
        c.drawRoundRect(scratchRect, radius, radius, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(edge);
        c.drawRoundRect(scratchRect, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(dot);
        float dotY = top + REMOTE_LINE_H / 2f;
        c.drawCircle(REMOTE_LEFT + 22f, dotY, 7f, p);

        String label;
        int color = Color.rgb(230, 230, 230);
        if (event) {
            String side = "L".equals(b.optString("dir")) ? "깜빡이 좌" : "깜빡이 우";
            String why = b.optString("why", "");
            label = ok ? side + " 켬" : side + (why.isEmpty() ? " 실패" : " · " + why);
            color = edge;
        } else if (link == 2) {
            int rssi = b.optInt("rssi", 0);
            label = rssi < 0 ? String.format(Locale.US, "깜빡이 연결됨 %ddBm", rssi) : "깜빡이 연결됨";
        } else if (link == 1) {
            label = "깜빡이 B-CAN 없음";
        } else if (link == 3) {
            label = "깜빡이 버스 오류";
        } else {
            label = "깜빡이 연결 안 됨";
        }
        float size = REMOTE_TEXT_SIZE;
        p.setTypeface(Typeface.create("sans", Typeface.NORMAL));
        p.setTextSize(size);
        float room = REMOTE_RIGHT - 14f - (REMOTE_LEFT + 38f);
        float w = p.measureText(label);
        if (w > room && room > 0f) {
            size = Math.max(12f, size * room / w);
        }
        textNormal(c, p, label, REMOTE_LEFT + 38f, dotY + 8f, size, color, Paint.Align.LEFT);
    }

    private void drawRemoteStatus(Canvas c, Paint p, JSONObject r) {
        if (r == null) {
            remoteShowUntil = 0L;
            return;
        }
        long now = SystemClock.elapsedRealtime();
        int seq = r.optInt("seq", -1);
        if (seq >= 0 && seq != remoteSeq) {
            remoteSeq = seq;
            remoteCmd = r.optString("cmd", "");
            remoteOk = r.optBoolean("ok", false);
            String why = r.optString("why", "");
            remoteResult = remoteOk ? "EON 수신" : why.isEmpty() ? "차단" : "차단 · " + why;
            remoteShowUntil = now + Math.max(0L, REMOTE_EVENT_MS - Math.max(0, r.optInt("age", 0)));
        }
        int link = r.optInt("link", 0);
        // link: 0 연결 안 됨, 1 절전(오래 안 눌러 끊김), 2 연결됨, 3 비정상 끊김(최근에 누른 뒤 끊김).
        int dot = link == 2 ? Color.rgb(70, 220, 120) : link == 3 ? Color.rgb(255, 80, 80)
                : link == 1 ? Color.rgb(255, 190, 60) : Color.rgb(150, 150, 150);
        boolean event = now < remoteShowUntil;
        int edge = event ? (remoteOk ? Color.rgb(80, 200, 255) : Color.rgb(255, 170, 60)) : dot;
        float radius = REMOTE_LINE_H / 2f;

        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(175, 0, 0, 0));
        scratchRect.set(REMOTE_LEFT, REMOTE_TOP, REMOTE_RIGHT, REMOTE_BOTTOM);
        c.drawRoundRect(scratchRect, radius, radius, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(edge);
        c.drawRoundRect(scratchRect, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(dot);
        float dotY = REMOTE_TOP + REMOTE_LINE_H / 2f;
        c.drawCircle(REMOTE_LEFT + 22f, dotY, 7f, p);

        if (event) {
            // 명령(흰색)은 왼쪽, 결과(EON 수신/차단, 테두리색)는 오른쪽. 같은 글자 크기.
            float resultSize = REMOTE_TEXT_SIZE;
            p.setTypeface(Typeface.create("sans", Typeface.NORMAL));
            p.setTextSize(resultSize);
            float cmdRight = REMOTE_LEFT + 38f + p.measureText(remoteCmd);
            float room = REMOTE_RIGHT - 14f - cmdRight - 10f;
            float resultW = p.measureText(remoteResult);
            if (resultW > room && room > 0f) {
                resultSize = Math.max(12f, resultSize * room / resultW);
            }
            textNormal(c, p, remoteCmd, REMOTE_LEFT + 38f, dotY + 8f, REMOTE_TEXT_SIZE, Color.WHITE,
                    Paint.Align.LEFT);
            textNormal(c, p, remoteResult, REMOTE_RIGHT - 14f, dotY + 8f, resultSize, edge,
                    Paint.Align.RIGHT);
        } else {
            String label = link == 2 ? "리모컨 연결됨" : link == 1 ? "절전 · 눌러 깨우기"
                    : link == 3 ? "리모컨 연결 끊김" : "리모컨 연결 안 됨";
            textNormal(c, p, label, REMOTE_LEFT + 38f, dotY + 8f, REMOTE_TEXT_SIZE, Color.rgb(230, 230, 230),
                    Paint.Align.LEFT);
        }
    }

    /** 아래 정보줄: 주유 아이콘·주행가능거리·연료 막대 | 냉각수 막대·총주행거리. */
    private void drawInfoRow(Canvas c, Paint p, JSONObject s) {
        double km = s.optDouble("distanceToEmpty", -1d);
        boolean hasRange = Double.isFinite(km) && km >= 0d;
        drawFuelIcon(c, p, 30f, INFO_Y, 26f);
        text(c, p, hasRange ? String.format(Locale.US, "%.0f", km) : "--", 60f, INFO_Y, 34f, ink(),
                Paint.Align.LEFT);
        p.setTextSize(34f);
        p.setTypeface(Typeface.create("sans", Typeface.BOLD));
        float w = p.measureText(hasRange ? String.format(Locale.US, "%.0f", km) : "--");
        textNormal(c, p, "km", 66f + w, INFO_Y, 20f, ink(), Paint.Align.LEFT);

        // 계기판 연료 표시값(CLU13, 켜진 칸 수 + 1). 없으면 주행가능거리로 추정.
        double fuelLevel = s.optDouble("fuelLevel", -1d);
        int fuelLit = Double.isFinite(fuelLevel) && fuelLevel >= 0d
                ? (int) Math.round(fuelLevel) - FUEL_DISP_OFFSET
                : (hasRange ? Math.round(Math.min(1f, (float) km / FULL_RANGE_KM) * GAUGE_SEGMENTS) : 0);
        fuelLit = Math.max(0, Math.min(GAUGE_SEGMENTS, fuelLit));
        drawInfoGauge(c, p, FUEL_GAUGE_LEFT, FUEL_GAUGE_RIGHT, fuelLit, "E", "F", fuelLit <= 2);
        drawFuelIcon(c, p, (FUEL_GAUGE_LEFT + FUEL_GAUGE_RIGHT - fuelIconWidth(20f)) / 2f,
                INFO_Y - 28f, 20f);
        if (naviLayout) {
            // 네비모드: 연료게이지 F 오른쪽, 주행가능거리 줄에 맞춰 차량 외기온도(CAN).
            double outside = s.optDouble("outsideTemp", -1000d);
            if (Double.isFinite(outside) && outside >= -50d && outside <= 80d) {
                textNormal(c, p, String.format(Locale.US, "%.0f°C", outside), FUEL_GAUGE_RIGHT + 22f,
                        INFO_Y, 19f, ink(), Paint.Align.LEFT);
            }
        }

        JSONObject system = s.optJSONObject("system");
        double coolant = system == null ? Double.NaN : system.optDouble("coolantTemp", Double.NaN);
        // 순정 계기판처럼: 50~75°C 예열 구간만 올라오고, 75~105°C 는 16칸 중 7칸(DH 계기판 정상 위치,
        // 2026-10-23 확인)에 고정, 105~120°C 에서 H(16칸)로.
        int coolLit = 0;
        if (Double.isFinite(coolant) && coolant > -50d && coolant < 200d) {
            coolLit = coolant < 75d ? (int) Math.round(Math.max(0d, (coolant - 50d) / 25d) * COOLANT_NORMAL_SEGMENTS)
                    : coolant <= 105d ? COOLANT_NORMAL_SEGMENTS
                    : (int) Math.round(Math.min(GAUGE_SEGMENTS, COOLANT_NORMAL_SEGMENTS
                            + (coolant - 105d) / 15d * (GAUGE_SEGMENTS - COOLANT_NORMAL_SEGMENTS)));
        }
        // 냉각수 게이지는 EON 박스 왼쪽보다 조금 왼쪽(COOL_GAUGE_LEFT)에서 시작한다.
        // 네비모드에서는 오른쪽 칸 맨 아래로 옮긴다(그 위에 도착정보).
        int coolSave = c.save();
        if (naviLayout) {
            c.translate(NAVI_INFO_DX, 0f);
        }
        drawInfoGauge(c, p, COOL_GAUGE_LEFT, COOL_GAUGE_RIGHT, coolLit, "C", "H", coolLit >= 15);
        drawCoolantThermometer(c, p, (COOL_GAUGE_LEFT + COOL_GAUGE_RIGHT) / 2f, INFO_Y - 40f);

        // 총주행거리(계기판 CLU12 적산거리)
        double odo = s.optDouble("odometer", -1d);
        String total = Double.isFinite(odo) && odo >= 0d ? String.format(Locale.US, "%,.0f", odo) : "--";
        textNormal(c, p, "km", 1128f, INFO_Y, 20f, ink(), Paint.Align.RIGHT);
        p.setTextSize(20f);
        p.setTypeface(Typeface.create("sans", Typeface.NORMAL));
        text(c, p, total, 1124f - p.measureText("km"), INFO_Y, 24f, ink(), Paint.Align.RIGHT);
        c.restoreToCount(coolSave);
    }

    /** Music sits below the ego car, alongside the odometer at the bottom of the screen. */
    private void drawMusicStatus(Canvas c, Paint p) {
        String song = HudNaverMusic.nowPlaying();
        if (!song.isEmpty()) {
            float songAreaWidth = naviLayout ? WIDTH - NAVI_DRIVE_LEFT : 400f;
            float songTextWidth = Math.min(270f, songAreaWidth - 32f - 48f);
            p.setTextSize(22f);
            musicTextPaint.set(p);
            song = android.text.TextUtils.ellipsize(song, musicTextPaint,
                    songTextWidth, android.text.TextUtils.TruncateAt.END).toString();
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(frameDark ? Color.argb(210, 12, 18, 24) : Color.argb(225, 242, 246, 249));
            float songHalfWidth = (p.measureText(song) + 30f) / 2f + 9f;
            int musicSave = c.save();
            float songCenter = naviLayout ? NAVI_DRIVE_CX : DRIVE_MID;
            c.translate(songCenter - DRIVE_MID, HEIGHT - 44f - 57f);
            scratchRect.set(DRIVE_MID - songHalfWidth, 57f, DRIVE_MID + songHalfWidth, 88f);
            c.drawRoundRect(scratchRect, 6f, 6f, p);
            float iconX = DRIVE_MID - songHalfWidth + 21f;
            p.setColor(Color.rgb(96, 196, 235));
            c.drawCircle(iconX, 72.5f, 12f, p);
            p.setColor(Color.WHITE);
            scratchPath.rewind();
            scratchPath.moveTo(iconX - 4f, 66f);
            scratchPath.lineTo(iconX + 6f, 64f);
            scratchPath.lineTo(iconX + 6f, 75f);
            scratchPath.lineTo(iconX + 4f, 75f);
            scratchPath.lineTo(iconX + 4f, 68f);
            scratchPath.lineTo(iconX - 2f, 69.2f);
            scratchPath.lineTo(iconX - 2f, 77f);
            scratchPath.lineTo(iconX - 4f, 77f);
            scratchPath.close();
            c.drawPath(scratchPath, p);
            scratchRect.set(iconX - 8f, 74f, iconX - 2f, 79f);
            c.drawOval(scratchRect, p);
            scratchRect.set(iconX, 72f, iconX + 6f, 77f);
            c.drawOval(scratchRect, p);
            text(c, p, song, iconX + 18f, 80f, 22f,
                    frameDark ? Color.WHITE : Color.rgb(20, 30, 36), Paint.Align.LEFT);
            c.restoreToCount(musicSave);
        }
    }

    /** 주행패널 맨 위 가운데: 날짜(작게)·시간(크게), 상자 없이. 하늘 띠 글자색(ink)을 따른다. */
    private void drawTopClock(Canvas c, Paint p, JSONObject state, boolean signalValid) {
        java.util.Date now = new java.util.Date();
        String date = new SimpleDateFormat("MM.dd (E)", Locale.KOREA).format(now);
        String time = new SimpleDateFormat("HH:mm", Locale.KOREA).format(now);
        p.setTypeface(Typeface.create("sans", Typeface.BOLD));
        p.setTextSize(24f);
        float dateW = p.measureText(date);
        p.setTextSize(36f);
        float timeW = p.measureText(time);
        float gap = 14f;
        float clockWidth = dateW + gap + timeW;
        float left = DRIVE_MID - clockWidth / 2f;
        text(c, p, date, left, 46f, 24f, ink(), Paint.Align.LEFT);
        text(c, p, time, left + dateW + gap, 48f, 36f, ink(), Paint.Align.LEFT);


        if (signalValid) {
            long nowMs = SystemClock.elapsedRealtime();
            float arrowOffset = 200f;
            if (turnLampOn(state, LEFT_BLINK_START, nowMs)) {
                drawTopTurnArrow(c, p, DRIVE_MID - arrowOffset, -1f);
            }
            if (turnLampOn(state, RIGHT_BLINK_START, nowMs)) {
                drawTopTurnArrow(c, p, DRIVE_MID + arrowOffset, 1f);
            }
        }
    }

    private void drawTopTurnArrow(Canvas c, Paint p, float centerX, float direction) {
        int save = c.save();
        c.translate(centerX, 80f);
        c.scale(direction * 1.15f, 1.15f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(frameDark ? Color.rgb(16, 28, 22) : Color.rgb(18, 68, 42));
        scratchRect.set(-21f, -16f, 21f, 16f);
        c.drawRoundRect(scratchRect, 5f, 5f, p);

        p.setColor(Color.rgb(66, 239, 112));
        scratchPath.rewind();
        scratchPath.moveTo(16f, 0f);
        scratchPath.lineTo(2f, -12f);
        scratchPath.lineTo(2f, -6f);
        scratchPath.lineTo(-16f, -6f);
        scratchPath.lineTo(-16f, 6f);
        scratchPath.lineTo(2f, 6f);
        scratchPath.lineTo(2f, 12f);
        scratchPath.close();
        c.drawPath(scratchPath, p);
        c.restoreToCount(save);
    }

    private void eonBoxRect(Canvas c, Paint p, float x, float y, float w, float h, int fill,
                            float stroke, int edge) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        scratchRect.set(x, y, x + w, y + h);
        c.drawRoundRect(scratchRect, 15f, 15f, p);
        if (stroke > 0f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setColor(edge);
            c.drawRoundRect(scratchRect, 15f, 15f, p);
        }
    }

    /** EON ctText: 가로 가운데, y 는 글자 상자 아래쪽. 기준선은 그보다 약 0.22 글자 위. */
    private void eonText(Canvas c, Paint p, String value, float x, float y, float size, int color) {
        text(c, p, value, x, y - size * 0.22f, size, color, Paint.Align.CENTER);
    }

    /** EON ctTextIn: 상자 가운데. */
    private void eonTextIn(Canvas c, Paint p, String value, float x, float y, float w, float h,
                           float size, int color) {
        text(c, p, value, x + w / 2f, y + h / 2f + size * 0.36f, size, color, Paint.Align.CENTER);
    }

    /**
     * EON onroad.cc drawCarrotHud 좌표계(475 폭)로 그린다:
     * C2 온도·사용률 / S9 온도·사용률 + TPMS 카드, 날짜·시간 + 기어, 주행모드·LIMIT·E2E 사유 + 차간거리.
     */
    /** 주행요약(carrot-wip 클러스터 TRIP SUMMARY): EON 박스 안(475 x EON_BOX_H). */
    /**
     * 학습(EonClusterHudInfoBox = 3): EON autotuned 의 LearnStatusText 두 줄
     * ("LAT auto  F 2.71/2.75  FR 0.104  SAD 0.27* (3/10)  CURVE 375/163 (300)  OFS +3cm",
     *  "LONG apply  GAP3 1.40s(set)  STOP 4.8m  REC 210/300s 3/5") 을 조향 / 롱컨 칸으로 나눠 그린다.
     * CURVE / REC 와 지연 측정 횟수는 학습에 필요한 양이 다 찰 때까지만 온다.
     */
    private void drawLearnBox(Canvas c, Paint p, JSONArray lines) {
        int muted = Color.rgb(190, 205, 235);
        int white = Color.WHITE;
        int latColor = Color.rgb(154, 216, 255);
        int longColor = Color.rgb(184, 240, 154);
        float w = 475f;
        eonBoxRect(c, p, 0f, 0f, w, EON_BOX_H, Color.argb(240, 16, 22, 40), 2f, Color.WHITE);
        // 2026-11-21 요청: "학습" 제목을 빼고 그 자리만큼 안의 글자를 키웠다.
        String lat = null, lng = null;
        for (int i = 0; lines != null && i < lines.length(); i++) {
            String line = lines.optString(i, "");
            if (line.startsWith("LAT")) lat = line;
            else if (line.startsWith("LONG")) lng = line;
        }
        float y = 8f;
        // 조향 학습은 2026-11-30 제거: 예전 EON 이 LAT 줄을 보낼 때만 조향 칸을 그린다.
        if (lat != null) {
            y = drawLearnSection(c, p, lat, lang("조향", "STEERING"), latColor, y, muted, white);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            p.setColor(Color.rgb(90, 105, 140));
            c.drawLine(18f, y + 4f, w - 18f, y + 4f, p);
            p.setStyle(Paint.Style.FILL);
            y += 12f;
        }
        drawLearnSection(c, p, lng, lang("롱컨", "LONG"), longColor, y, muted, white);
    }

    // 학습 상자 글자: 제목 32, 상태 26, 항목 이름 23, 값 34, 한 줄 64. 조향·롱컨 각 3줄까지 496 상자에 들어간다.
    private static final float LEARN_TITLE = 32f, LEARN_MODE = 26f, LEARN_LABEL = 23f, LEARN_VALUE = 34f;
    private static final float LEARN_HEAD = 42f, LEARN_ROW = 64f;

    /** 칸 너비를 넘으면 글자 크기를 줄여서 그린다. */
    private static void fitText(Canvas c, Paint p, String value, float x, float y, float size,
                                float maxWidth, int color) {
        p.setTypeface(Typeface.create("sans", Typeface.BOLD));
        p.setTextSize(size);
        float width = p.measureText(value);
        if (width > maxWidth && maxWidth > 0f) size = Math.max(12f, size * maxWidth / width);
        text(c, p, value, x, y, size, color, Paint.Align.LEFT);
    }

    private String learnLabel(String key) {
        if (key.equals("F")) return "FACTOR";
        if (key.equals("FR")) return "FRICTION";
        if (key.equals("SAD")) return lang("조향 지연", "STEER DELAY");
        if (key.equals("CURVE")) return lang("커브 좌/우", "CURVES L/R");
        if (key.equals("OFS")) return lang("중앙 보정", "CENTER");
        if (key.startsWith("GAP")) return lang("차간 ", "GAP ") + key.substring(3);
        if (key.equals("STOP")) return lang("정지 거리", "STOP DIST");
        if (key.equals("REC")) return lang("기록 차간/정지", "REC GAP/STOP");
        if (key.equals("LAG")) return lang("작은조향 지연", "SMALL LAG");
        if (key.equals("UPD")) return lang("조정 횟수", "ADJUSTMENTS");
        if (key.equals("TARGET")) return lang("내 차간/정지", "MY GAP/STOP");
        if (key.equals("BRAKE")) return lang("내 정지 감속", "MY STOP DECEL");
        if (key.equals("GO")) return lang("내 출발 반응", "MY START DELAY");
        if (key.equals("BEND")) return lang("커브 횡가속", "CURVE LAT");
        if (key.equals("APPR")) return lang("접근 감속", "APPROACH BRK");
        if (key.equals("LDLY")) return lang("롱컨 지연", "LONG DELAY");
        return key;
    }

    /** One learner: "LAT auto" heading, then "KEY value" tokens in three columns. Returns the bottom y. */
    private float drawLearnSection(Canvas c, Paint p, String line, String title, int color, float top,
                                   int muted, int white) {
        float w = 475f;
        if (line == null) {
            text(c, p, title, 18f, top + 34f, LEARN_TITLE, color, Paint.Align.LEFT);
            text(c, p, lang("꺼짐", "OFF"), w - 18f, top + 34f, LEARN_MODE, muted, Paint.Align.RIGHT);
            return top + 48f;
        }
        String[] tokens = line.split("  ");
        String[] head = tokens[0].split(" ");
        String mode = head.length > 1 ? head[1] : "";
        String modeText = mode.equals("auto") || mode.equals("apply") ? lang("적용 중", "APPLIED")
                : lang("학습만", "LEARNING");
        text(c, p, title, 18f, top + 34f, LEARN_TITLE, color, Paint.Align.LEFT);
        text(c, p, modeText, w - 18f, top + 34f, LEARN_MODE, color, Paint.Align.RIGHT);
        // three columns: up to 6 steering and 9 long values (2 + 3 rows) fit the 496 box
        float cw = (w - 36f) / 3f;
        int n = 0;
        for (int i = 1; i < tokens.length; i++) {
            String token = tokens[i].trim();
            if (token.isEmpty()) continue;
            int space = token.indexOf(' ');
            String key = space > 0 ? token.substring(0, space) : token;
            String value = space > 0 ? token.substring(space + 1) : "";
            float x = 18f + (n % 3) * cw;
            float y = top + LEARN_HEAD + (n / 3) * LEARN_ROW;
            fitText(c, p, learnLabel(key), x, y + 22f, LEARN_LABEL, cw - 8f, muted);
            fitText(c, p, value, x, y + 56f, LEARN_VALUE, cw - 8f, white);
            n++;
        }
        return top + LEARN_HEAD + ((n + 2) / 3) * LEARN_ROW;
    }

    private void drawTripSummaryBox(Canvas c, Paint p, JSONObject t) {
        // 지도 위에 반투명으로 겹쳐 낮에 글자가 안 보였다(2026-10-18). 불투명한 어두운 카드에
        // 굵고 밝은 글자로 그린다.
        int muted = Color.rgb(190, 205, 235);
        int white = Color.WHITE;
        float w = 475f;
        eonBoxRect(c, p, 0f, 0f, w, EON_BOX_H, Color.argb(240, 16, 22, 40), 2f, Color.WHITE);
        text(c, p, lang("주행 요약", "TRIP SUMMARY"), 18f, 42f, 28f, muted, Paint.Align.LEFT);
        text(c, p, lang("시간", "TIME"), 18f, 96f, 24f, muted, Paint.Align.LEFT);
        int sec = Math.max(0, t.optInt("time", 0));
        text(c, p, String.format(Locale.US, "%02d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60),
                w - 18f, 100f, 46f, Color.rgb(250, 200, 140), Paint.Align.RIGHT);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(Color.rgb(90, 105, 140));
        c.drawLine(18f, 120f, w - 18f, 120f, p);
        p.setStyle(Paint.Style.FILL);

        double dist = t.optDouble("dist", 0d);
        String[][] cells = {
            {lang("거리", "DISTANCE"), dist >= 1000d ? String.format(Locale.US, "%.1f", dist / 1000d)
                    : String.format(Locale.US, "%.0f", dist), dist >= 1000d ? "km" : "m"},
            {lang("평균속도", "AVG SPEED"), String.format(Locale.US, "%.1f", t.optDouble("avg", 0d)), "km/h"},
            {lang("최고속도", "MAX SPEED"), String.format(Locale.US, "%.1f", t.optDouble("max", 0d)), "km/h"},
            {lang("자동주행", "AUTO"), String.valueOf(t.optInt("auto", 0)), "%"},
            {lang("최대가속", "MAX ACCEL"), String.format(Locale.US, "%+.2f", t.optDouble("maxAccel", 0d)), "m/s\u00B2"},
            {lang("최대감속", "MAX DECEL"), String.format(Locale.US, "%+.2f", t.optDouble("maxDecel", 0d)), "m/s\u00B2"},
        };
        float cw = (w - 36f) / 2f;
        for (int i = 0; i < cells.length; i++) {
            float x = 18f + (i % 2) * cw;
            float y = 134f + (i / 2) * 93f;
            text(c, p, cells[i][0], x, y + 22f, 23f, muted, Paint.Align.LEFT);
            text(c, p, cells[i][1], x, y + 64f, 40f, white, Paint.Align.LEFT);
            text(c, p, cells[i][2], x + cw - 12f, y + 62f, 21f, muted, Paint.Align.RIGHT);
        }

        String[] chipLabels = {lang("급가속", "HARD ACC"), lang("급감속", "HARD BRK"), lang("급코너", "CORNER")};
        int[] chipValues = {t.optInt("hardAccel", 0), t.optInt("hardBrake", 0), t.optInt("hardCorner", 0)};
        int[] chipColors = {Color.rgb(240, 190, 110), Color.rgb(240, 110, 120), Color.rgb(110, 160, 250)};
        float chipW = (w - 36f - 16f) / 3f;
        float chipTop = EON_BOX_H - 68f;
        for (int i = 0; i < 3; i++) {
            float x = 18f + i * (chipW + 8f);
            eonBoxRect(c, p, x, chipTop, chipW, 50f, Color.rgb(10, 14, 28), 3f, chipColors[i]);
            text(c, p, chipLabels[i], x + 10f, chipTop + 34f, 21f, white, Paint.Align.LEFT);
            text(c, p, String.valueOf(chipValues[i]), x + chipW - 10f, chipTop + 36f, 28f, chipColors[i],
                    Paint.Align.RIGHT);
        }
    }

    private void drawEonHudBox(Canvas c, Paint p, JSONObject s, boolean stale, boolean enabled) {
        int save = c.save();
        c.translate(EON_BOX_LEFT, EON_BOX_TOP);
        c.scale(EON_BOX_SCALE, EON_BOX_SCALE);
        eonBoxRect(c, p, 0f, 0f, 475f, EON_BOX_H, Color.argb(frameDark ? 90 : 120, 0, 0, 0), 2f, Color.WHITE);
        // 리모컨 음성 비서가 동작 중이면 정보 박스 자리를 음성 카드로 잠시 바꾼다.
        VoiceAssistant assistant = voice;
        if (assistant != null && assistant.drawInBox(c, 475f, EON_BOX_H)) {
            c.restoreToCount(save);
            return;
        }
        if (stale) {
            c.restoreToCount(save);
            return;
        }
        JSONObject trip = s.optJSONObject("trip");
        if (configuredInfoBox == 2 && trip != null) {
            drawTripSummaryBox(c, p, trip);
            c.restoreToCount(save);
            return;
        }
        if (configuredInfoBox == 3) {
            drawLearnBox(c, p, s.optJSONArray("learn"));
            c.restoreToCount(save);
            return;
        }
        int white = Color.WHITE;
        JSONObject sys = s.optJSONObject("system");
        double cpuTemp = sys != null ? sys.optDouble("temp", s.optDouble("temp", 0d)) : s.optDouble("temp", 0d);
        double cpuUse = sys != null ? sys.optDouble("cpu", s.optDouble("cpu", 0d)) : s.optDouble("cpu", 0d);
        // 평소에는 눈에 띄지 않는 연한 녹색, 한계를 넘으면 빨강.
        int green190 = Color.argb(120, 110, 170, 120);
        int red = Color.argb(255, 201, 34, 49);
        // 1줄: C2 온도·C2 사용률, 2줄: S9 온도·S9 사용률, 오른쪽에 두 줄 높이 TPMS 카드
        eonBoxRect(c, p, 15f, 15f, 135f, 100f, cpuTemp > 80d ? red : green190, 2f, white);
        eonTextIn(c, p, "C2 \u00B0C", 15f, 15f, 135f, 38f, 26f, white);
        eonTextIn(c, p, String.format(Locale.US, "%.0f\u00B0C", cpuTemp), 15f, 53f, 135f, 62f, 46f, white);
        eonBoxRect(c, p, 160f, 15f, 135f, 100f, cpuUse > 90d ? red : green190, 2f, white);
        eonTextIn(c, p, "C2 CPU", 160f, 15f, 135f, 38f, 26f, white);
        eonTextIn(c, p, String.format(Locale.US, "%.0f%%", cpuUse), 160f, 53f, 135f, 62f, 46f, white);

        long statsNow = SystemClock.elapsedRealtime();
        float phoneTemp = freshStat(this.s9TempC, s9TempSampleElapsed, statsNow);
        float phoneCpu = freshStat(this.s9CpuPercent, s9CpuSampleElapsed, statsNow);
        eonBoxRect(c, p, 15f, 125f, 135f, 100f, phoneTemp >= 70f ? red : green190, 2f, white);
        eonTextIn(c, p, PHONE_NAME + " \u00B0C", 15f, 125f, 135f, 38f, 26f, white);
        eonTextIn(c, p, phoneTemp < 0f ? "--" : String.format(Locale.US, "%.0f\u00B0C", phoneTemp),
                15f, 163f, 135f, 62f, 46f, white);
        eonBoxRect(c, p, 160f, 125f, 135f, 100f, phoneCpu >= 90f ? red : green190, 2f, white);
        eonTextIn(c, p, PHONE_NAME + " CPU", 160f, 125f, 135f, 38f, 26f, white);
        eonTextIn(c, p, phoneCpu < 0f ? "--" : String.format(Locale.US, "%.0f%%", phoneCpu),
                160f, 163f, 135f, 62f, 46f, white);

        // TPMS: 기존 TPMS 카드 모양(밝은 카드, 가운데 회색 차체, 저압은 빨강·차체 노랑)
        JSONObject tpms = s.optJSONObject("tpms");
        float fl = tpmsValue(tpms, "fl"), fr = tpmsValue(tpms, "fr");
        float rl = tpmsValue(tpms, "rl"), rr = tpmsValue(tpms, "rr");
        boolean warning = tpmsLow(fl) || tpmsLow(fr) || tpmsLow(rl) || tpmsLow(rr);
        scratchRect.set(305f, 15f, 460f, 225f);
        drawCard(c, p, scratchRect);
        text(c, p, "TPMS", 382.5f, 50f, 24f, dim(), Paint.Align.CENTER);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(warning
                ? (frameDark ? Color.rgb(232, 176, 32) : Color.rgb(245, 190, 40))
                : Color.rgb(95, 102, 107));
        scratchRect.set(366f, 72f, 399f, 205f);
        c.drawRoundRect(scratchRect, 8f, 8f, p);
        int lowText = Color.rgb(205, 30, 42);
        text(c, p, tpmsText(fl), 356f, 118f, 30f, tpmsLow(fl) ? lowText : ink(), Paint.Align.RIGHT);
        text(c, p, tpmsText(fr), 409f, 118f, 30f, tpmsLow(fr) ? lowText : ink(), Paint.Align.LEFT);
        text(c, p, tpmsText(rl), 356f, 192f, 30f, tpmsLow(rl) ? lowText : ink(), Paint.Align.RIGHT);
        text(c, p, tpmsText(rr), 409f, 192f, 30f, tpmsLow(rr) ? lowText : ink(), Paint.Align.LEFT);

        // 3줄: 조향 튜닝(LatAccelFactor / Friction / 적용 조향비), 오른쪽 기어 (D 에서는 변속 단수)
        double laf = s.optDouble("latAccelFactor", -1d);
        double fric = s.optDouble("latFriction", -1d);
        double sr = s.optDouble("steerRatio", -1d);
        eonBoxRect(c, p, 15f, 245f, 345f, 100f, Color.argb(170, 30, 30, 30), 2f, white);
        eonTextIn(c, p, "LT  /  FRIC  /  SR", 15f, 245f, 345f, 40f, 24f, Color.argb(200, 255, 255, 255));
        eonTextIn(c, p, (laf > 0d ? String.format(Locale.US, "%.2f", laf) : "--") + " / "
                        + (fric >= 0d ? String.format(Locale.US, "%.3f", fric) : "--") + " / "
                        + (sr > 0d ? String.format(Locale.US, "%.2f", sr) : "--"),
                15f, 283f, 345f, 62f, 32f, white);
        String gear = s.optString("gear", "--");
        int gearStep = s.optInt("gearStep", 0);
        if ("D".equals(gear) && gearStep > 0) {
            gear = Integer.toString(gearStep);
        }
        eonBoxRect(c, p, 370f, 245f, 90f, 100f, Color.argb(210, 0, 203, 0), 3f, white);
        eonTextIn(c, p, gear, 370f, 245f, 90f, 100f, 76f, white);
        // 팝업이 날아와 앉을 자리: 기어칸 글자 자리(화면 좌표)와 그때의 글자 크기.
        c.getMatrix(gearBoxMatrix);
        gearBoxPoint[0] = 415f;
        gearBoxPoint[1] = 245f + 100f / 2f + 76f * 0.36f;
        gearBoxMatrix.mapPoints(gearBoxPoint);
        gearAnimX = gearBoxPoint[0];
        gearAnimY = gearBoxPoint[1];
        gearAnimSize = gearBoxMatrix.mapRadius(76f);
        if (!gearLast.isEmpty() && !gearLast.equals(gear) && s.optInt("gearAnim", 1) != 0) {
            gearAnimText = gear;
            gearAnimStart = SystemClock.elapsedRealtime();
        }
        gearLast = gear;

        // 주행모드
        int mode = s.optInt("drivingMode", 3);
        String modeText = mode == 1 ? "SAFE" : mode == 2 ? "ECO" : mode == 4 ? "FAST" : "NORM";
        int modeColor = mode == 1 ? Color.argb(210, 255, 175, 3) : mode == 2 ? Color.argb(210, 0, 203, 0)
                : mode == 4 ? Color.argb(210, 201, 34, 49) : Color.argb(210, 191, 191, 191);
        eonBoxRect(c, p, 15f, 400f, 105f, 70f, modeColor, 2f, white);
        eonTextIn(c, p, modeText, 15f, 400f, 105f, 70f, 30f, white);

        // LIMIT / CAM / BUMP
        int camera = s.optInt("camera", 0);
        int bumpDist = (int) Math.round(s.optDouble("bumpDist", 0d));
        int limit = s.optInt("limit", 0);
        String label;
        String limitText;
        int limitFill;
        int limitInk = white;
        if (bumpDist > 0) {
            label = "BUMP";
            limitText = bumpDist + "m";
            limitFill = Color.argb(210, 218, 202, 37);
            limitInk = Color.argb(230, 0, 0, 0);
        } else if (camera > 0) {
            label = "CAM";
            limitText = Integer.toString(camera);
            limitFill = Color.argb(210, 201, 34, 49);
        } else {
            label = "LIMIT";
            limitText = Integer.toString(limit);
            // 제한속도를 넘으면 파란 칸(흰 글자), 아니면 흰 칸(검은 글자)
            boolean over = limit > 0 && s.optInt("speed", 0) > limit;
            limitFill = over ? Color.argb(220, 24, 104, 230) : Color.argb(210, 255, 255, 255);
            if (!over) limitInk = Color.argb(230, 0, 0, 0);
        }
        eonText(c, p, label, 183f, 395f, 28f, white);
        eonBoxRect(c, p, 128f, 400f, 110f, 70f, limitFill, 2f, white);
        eonTextIn(c, p, limitText, 128f, 400f, 110f, 70f, 46f, limitInk);

        // Conditional E2E 사유
        int reason = s.optInt("e2eReason", 0);
        String reasonText = "OFF";
        int reasonColor = Color.argb(150, 191, 191, 191);
        switch (reason) {
            case 1: reasonText = "ACC"; reasonColor = Color.argb(210, 191, 191, 191); break;
            case 2: reasonText = "SIG"; reasonColor = Color.argb(210, 201, 34, 49); break;
            case 3: reasonText = "VIS"; reasonColor = Color.argb(210, 0, 0, 255); break;
            case 4: reasonText = "GO"; reasonColor = Color.argb(210, 0, 203, 0); break;
            case 5: reasonText = "E2E"; reasonColor = Color.argb(210, 255, 175, 3); break;
            case 6: reasonText = "FCW"; reasonColor = Color.argb(230, 255, 0, 110); break;
            default: break;
        }
        eonBoxRect(c, p, 246f, 400f, 114f, 70f, reasonColor, 2f, white);
        eonTextIn(c, p, reasonText, 246f, 400f, 114f, 70f, 46f, white);

        // 차간거리(GAP) 막대: 기어 아래 칸
        eonBoxRect(c, p, 370f, 360f, 90f, 110f, Color.argb(120, 0, 0, 0), 2f, white);
        int gap = Math.max(0, Math.min(4, s.optInt("gap", 0)));
        for (int i = 0; i < gap; i++) {
            eonBoxRect(c, p, 380f, 465f - 26f * (i + 1), 70f, 22f, Color.argb(210, 0, 203, 0), 3f, white);
        }
        c.restoreToCount(save);
    }





    private void drawCoolantThermometer(Canvas c, Paint p, float x, float y) {
        p.setShader(null);
        p.setColor(dim());
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.5f);
        c.drawLine(x, y - 9f, x, y + 7f, p);
        c.drawCircle(x, y + 11f, 5f, p);
        c.drawLine(x - 4f, y - 7f, x + 4f, y - 7f, p);
        c.drawLine(x - 4f, y - 2f, x + 2f, y - 2f, p);
        c.drawLine(x - 4f, y + 3f, x + 4f, y + 3f, p);
    }




    private static float fuelIconWidth(float h) {
        return h * 0.80f;
    }

    private void drawOutsideTemp(Canvas c, Paint p, JSONObject s) {
        feedWeather(s);
        double temp = s.optDouble("outsideTemp", -1000d);
        // 왼쪽부터 날씨 그림 → 외기온도 → 배터리 전압. 오른쪽 끝(790)에서 거꾸로 쌓는다.
        float right = 790f;
        p.setTypeface(Typeface.create("sans", Typeface.BOLD));
        p.setTextSize(22f);
        double volt = s.optDouble("batteryVoltage", -1d);
        if (Double.isFinite(volt) && volt > 5d && volt < 20d) {
            // 판다가 잰 차량 12V. 시동 중 정상 13.2~14.8V, 꺼진 상태 12.2V 이상. 범위를 벗어나면 빨강.
            int vColor = (volt < 11.8d || volt > 15.5d) ? Color.rgb(230, 48, 58) : ink();
            String vLabel = String.format(Locale.US, "%.1fV", volt);
            float vWidth = p.measureText(vLabel);
            text(c, p, vLabel, right, 44f, 22f, vColor, Paint.Align.RIGHT);
            right -= vWidth + 24f;
        }
        if (Double.isFinite(temp) && temp >= -50d && temp <= 80d) {
            String label = String.format(Locale.US, "%.0f°C", temp);
            p.setTypeface(Typeface.create("sans", Typeface.BOLD));
            p.setTextSize(22f);
            float labelWidth = p.measureText(label);
            text(c, p, label, right, 44f, 22f, ink(), Paint.Align.RIGHT);
            int icon = weather == null ? WeatherService.ICON_NONE : weather.icon();
            if (icon != WeatherService.ICON_NONE) {
                drawWeatherIcon(c, p, right - labelWidth - 10f - 13f, 36f, 26f, icon, weather.isDay());
            }
        }
    }

    /**
     * 상단 밴드 배경. 날씨 상태가 바뀔 때만 비트맵을 만들고 매 프레임은
     * 얹기만 한다. 하늘이 어두우면 밴드 안 글자색을 밝은 쪽으로 뒤집는다.
     */
    private void drawSkyBand(Canvas c, Paint p) {
        skyBand = false;
        if (weather == null) {
            return;
        }
        int icon = weather.icon();
        if (icon == WeatherService.ICON_NONE) {
            return;
        }
        // 주행모드는 기존 주행 패널 폭, 네비모드는 지도와 주행 화면을 가르는
        // 경계가 생기지 않도록 1920 전체 폭에 하나의 하늘을 만든다.
        int skyWidth = naviLayout ? WIDTH : DRIVE_W;
        int skyHeight = naviLayout ? NAVI_SKY_HEIGHT : ModelWorldGL.TOP;
        int fadeDepth = naviLayout ? NAVI_SKY_FADE_DEPTH : SkyBackground.DEFAULT_FADE_DEPTH;
        // 하늘 낮/밤은 지도(주행화면) 테마를 따른다. 날씨의 낮/밤은 시간 단위로 바뀌어
        // 해 질 무렵 어두운 지도 위에 밝은 낮 하늘이 겹쳐 경계가 보였다(2026-10-23 17:49).
        boolean skyDay = !frameDark;
        SkyBackground.Sky sky = SkyBackground.get(icon, skyDay,
                weather.cloudPercent(), skyWidth, skyHeight, fadeDepth);
        if (sky == null || sky.bitmap == null || sky.bitmap.isRecycled()) {
            return;
        }
        p.setShader(null);
        p.setColorFilter(null);
        // 네비에서는 지도의 지명과 오른쪽 주행 장면이 아주 옅게 비치게 해
        // 별도 사진을 붙인 느낌을 줄인다. 주행모드는 기존 농도를 유지한다.
        // 흐린 밤 층운은 지도 지명이 구름 사이로 비치면 스티커처럼 보여 더 덮는다.
        boolean nightOvercast = SkyBackground.isNightOvercast(icon, skyDay);
        p.setAlpha(naviLayout ? (nightOvercast ? NAVI_SKY_ALPHA_OVERCAST_NIGHT : NAVI_SKY_ALPHA) : 255);
        c.drawBitmap(sky.bitmap, 0f, 0f, p);
        p.setAlpha(255);
        skyBand = true;
        // 옅은 내비 하늘은 낮에 검은 글자, 야간에 밝은 글자를 써 시안과 같은
        // 대비를 유지한다. 주행모드는 하늘 자체의 휘도 판정을 그대로 쓴다.
        skyLightInk = naviLayout ? frameDark : sky.lightInk;
    }

    /** 티맵이 주는 좌표를 날씨 조회에 넘긴다. 실제 요청은 서비스가 판단한다. */
    private void feedWeather(JSONObject s) {
        if (weather == null || s == null) {
            return;
        }
        // EON 은 정밀 GPS 를 전송하지 않고, TMAP 안내가 꺼져 있으면 navi 자체가
        // 비어서 내려온다. 그래서 날씨 좌표는 최상위 wxPos 를 먼저 본다.
        JSONArray pos = s.optJSONArray("wxPos");
        if (pos == null || pos.length() < 2) {
            JSONObject navi = s.optJSONObject("navi");
            JSONObject scene = navi == null ? null : navi.optJSONObject("scene");
            pos = scene == null ? null : scene.optJSONArray("pos");
        }
        if (pos == null || pos.length() < 2) {
            weather.onStartup();
            return;
        }
        weather.onPosition(pos.optDouble(0, Double.NaN), pos.optDouble(1, Double.NaN));
    }

    /**
     * 하늘상태 아이콘. PNG 없이 벡터로 그린다.
     * 구름은 테마색, 해·달·비·눈·번개만 컬러다.
     */
    private void drawWeatherIcon(Canvas c, Paint p, float cx, float cy,
                                 float size, int icon, boolean day) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        float u = size / 26f;
        switch (icon) {
            case WeatherService.ICON_CLEAR:
                if (day) {
                    drawSunDisc(c, p, cx, cy, 7.5f * u, true);
                } else {
                    drawMoon(c, p, cx, cy, 8f * u);
                }
                break;
            case WeatherService.ICON_FEW:
                if (day) {
                    drawSunDisc(c, p, cx + 5f * u, cy - 5f * u, 5.5f * u, true);
                } else {
                    drawMoon(c, p, cx + 5f * u, cy - 5f * u, 5.5f * u);
                }
                drawCloud(c, p, cx - 1f * u, cy + 3f * u, u, ink());
                break;
            case WeatherService.ICON_OVERCAST:
                drawCloud(c, p, cx + 3f * u, cy - 3f * u, u * 0.78f, dim());
                drawCloud(c, p, cx - 2f * u, cy + 2f * u, u, ink());
                break;
            case WeatherService.ICON_FOG:
                drawCloud(c, p, cx, cy - 3f * u, u * 0.9f, ink());
                p.setColor(dim());
                p.setStrokeWidth(2f * u);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(cx - 8f * u, cy + 6f * u, cx + 8f * u, cy + 6f * u, p);
                c.drawLine(cx - 5f * u, cy + 10f * u, cx + 7f * u, cy + 10f * u, p);
                p.setStyle(Paint.Style.FILL);
                break;
            case WeatherService.ICON_RAIN:
                drawCloud(c, p, cx, cy - 3f * u, u, ink());
                p.setColor(wxRain());
                p.setStrokeWidth(2.2f * u);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = -1; i <= 1; i++) {
                    float x = cx + i * 5.5f * u;
                    c.drawLine(x + 1.5f * u, cy + 5f * u,
                            x - 1.5f * u, cy + 10f * u, p);
                }
                p.setStyle(Paint.Style.FILL);
                break;
            case WeatherService.ICON_SNOW:
                drawCloud(c, p, cx, cy - 3f * u, u, ink());
                p.setColor(wxSnow());
                for (int i = -1; i <= 1; i++) {
                    c.drawCircle(cx + i * 5.5f * u, cy + 8f * u, 1.9f * u, p);
                }
                break;
            case WeatherService.ICON_THUNDER:
                drawCloud(c, p, cx, cy - 3f * u, u, ink());
                p.setColor(wxBolt());
                scratchPath.rewind();
                scratchPath.moveTo(cx + 1.5f * u, cy + 3f * u);
                scratchPath.lineTo(cx - 3.5f * u, cy + 11f * u);
                scratchPath.lineTo(cx - 0.5f * u, cy + 11f * u);
                scratchPath.lineTo(cx - 2.5f * u, cy + 16f * u);
                scratchPath.lineTo(cx + 4f * u, cy + 8f * u);
                scratchPath.lineTo(cx + 0.5f * u, cy + 8f * u);
                scratchPath.close();
                c.drawPath(scratchPath, p);
                break;
            default:
                break;
        }
    }

    private void drawCloud(Canvas c, Paint p, float cx, float cy, float u, int color) {
        p.setColor(color);
        c.drawCircle(cx - 4.5f * u, cy + 0.5f * u, 4.2f * u, p);
        c.drawCircle(cx + 0.5f * u, cy - 2.2f * u, 5.4f * u, p);
        c.drawCircle(cx + 5.5f * u, cy + 0.5f * u, 4.0f * u, p);
        c.drawRect(cx - 4.5f * u, cy + 0.2f * u, cx + 5.5f * u, cy + 4.4f * u, p);
    }

    private void drawSunDisc(Canvas c, Paint p, float cx, float cy, float r,
                             boolean rays) {
        p.setColor(wxSun());
        c.drawCircle(cx, cy, r, p);
        if (!rays) {
            return;
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.30f);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 8; i++) {
            double a = Math.PI * i / 4.0;
            float sx = cx + (float) Math.cos(a) * r * 1.45f;
            float sy = cy + (float) Math.sin(a) * r * 1.45f;
            float ex = cx + (float) Math.cos(a) * r * 1.95f;
            float ey = cy + (float) Math.sin(a) * r * 1.95f;
            c.drawLine(sx, sy, ex, ey, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private void drawMoon(Canvas c, Paint p, float cx, float cy, float r) {
        Path full = new Path();
        full.addCircle(cx, cy, r, Path.Direction.CW);
        Path bite = new Path();
        bite.addCircle(cx + r * 0.55f, cy - r * 0.42f, r * 0.88f, Path.Direction.CW);
        full.op(bite, Path.Op.DIFFERENCE);
        p.setColor(wxMoon());
        c.drawPath(full, p);
    }

    private int wxSun() {
        return frameDark ? Color.rgb(255, 196, 64) : Color.rgb(240, 164, 24);
    }

    private int wxMoon() {
        return frameDark ? Color.rgb(154, 168, 188) : Color.rgb(122, 138, 160);
    }

    private int wxRain() {
        return frameDark ? Color.rgb(96, 170, 255) : Color.rgb(38, 120, 214);
    }

    private int wxSnow() {
        return frameDark ? Color.rgb(198, 224, 255) : Color.rgb(96, 150, 200);
    }

    private int wxBolt() {
        return frameDark ? Color.rgb(255, 206, 84) : Color.rgb(232, 160, 20);
    }

    /** 주유기 아이콘. PNG 없이 벡터로 그린다.
     *  x = 아이콘 왼쪽, baseline = 옆 숫자의 baseline(아이콘 아랫변), h = 높이. */
    private void drawFuelIcon(Canvas c, Paint p, float x, float baseline, float h) {
        float top = baseline - h;
        float bodyW = h * 0.58f;
        float stroke = Math.max(1.8f, h * 0.105f);
        int color = dim();

        p.setShader(null);
        p.setColor(color);

        // 펌프 본체
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        scratchRect.set(x + stroke / 2f, top + stroke / 2f,
                x + bodyW - stroke / 2f, baseline - stroke / 2f);
        c.drawRoundRect(scratchRect, h * 0.13f, h * 0.13f, p);

        // 표시창
        p.setStyle(Paint.Style.FILL);
        scratchRect.set(x + h * 0.15f, top + h * 0.16f,
                x + bodyW - h * 0.15f, top + h * 0.42f);
        c.drawRoundRect(scratchRect, h * 0.05f, h * 0.05f, p);

        // 주유 호스 : 본체 오른쪽에서 나와 위로 꺾이는 파이프
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        scratchPath.rewind();
        scratchPath.moveTo(x + bodyW, baseline - h * 0.18f);
        scratchPath.lineTo(x + bodyW + h * 0.16f, baseline - h * 0.18f);
        scratchPath.quadTo(x + bodyW + h * 0.28f, baseline - h * 0.18f,
                x + bodyW + h * 0.28f, baseline - h * 0.34f);
        scratchPath.lineTo(x + bodyW + h * 0.28f, top + h * 0.30f);
        scratchPath.quadTo(x + bodyW + h * 0.28f, top + h * 0.14f,
                x + bodyW + h * 0.14f, top + h * 0.14f);
        c.drawPath(scratchPath, p);

        // 받침
        c.drawLine(x - h * 0.05f, baseline, x + bodyW + h * 0.05f, baseline, p);
    }

    /** 반환값: 마지막 표시등의 오른쪽 끝 x(아무것도 없으면 시작 x 21). */
    private float drawLights(Canvas c, Paint p, JSONObject s) {
        // 상태 아이콘 줄의 원래 시작 위치는 유지한다. 순정 계기판 사진과 같은
        // 래스터 자산을 축소해 그리며, 자산 누락 때만 기존 벡터를 사용한다.
        final float y = 36f;
        float x = 21f;
        boolean raster = statusIcons != null && !statusIcons.isRecycled();
        if (s.optBoolean("lowBeam", false)) {
            // lowBeam is already the vehicle's combined tail/headlamp state.
            // Drawing both sprite slots here made a low-beam-only state look
            // as if low and high beams were active together.  Slot 1 is the
            // low-beam icon; high beam remains controlled only by highBeam.
            if (raster) {
                drawStatusIcon(c, p, 1, x, y, 38f, 27f);
                x += 43f;
            } else {
                drawLamp(c, p, x, y, 0);
                x += 45f;
            }
        }
        if (s.optBoolean("highBeam", false)) { drawLamp(c, p, x, y, 1); x += 45f; }
        if (s.optBoolean("frontFog", false)) { drawLamp(c, p, x, y, 2); x += 45f; }
        if (s.optBoolean("seatbeltUnlatched", false)) {
            if (raster) drawStatusIcon(c, p, 2, x, y, 28f, 31f);
            else drawSeatbeltIcon(c, p, x + 7f, y);
            // Keep the wiper badge visually separate from the red seatbelt icon.
            x += 48f;
        }
        // 순정 경고등: 주차브레이크·에어백·배터리 충전(빨강), 엔진(주황). 켜졌을 때만.
        int lampRed = Color.rgb(230, 48, 58);
        if (s.optBoolean("parkingBrake", false)) { drawWarnLamp(c, p, x, y, 0, lampRed); x += 50f; }
        if (s.optBoolean("airbagWarning", false)) { drawWarnLamp(c, p, x, y, 1, lampRed); x += 50f; }
        if (s.optBoolean("batteryWarning", false)) { drawWarnLamp(c, p, x, y, 2, lampRed); x += 50f; }
        if (s.optBoolean("oilPressureWarning", false)) { drawWarnLamp(c, p, x, y, 4, lampRed); x += 50f; }
        if (s.optBoolean("absWarning", false)) {
            drawWarnLamp(c, p, x, y, 5, Color.rgb(240, 160, 20));
            x += 50f;
        }
        if (s.optBoolean("engineWarning", false)) {
            drawWarnLamp(c, p, x, y, 3, Color.rgb(240, 160, 20));
            x += 50f;
        }
        int wiperMode = visibleWiperMode(s.optInt("wiperMode", 0));
        if (wiperMode != 0) {
            boolean highlighted = SystemClock.elapsedRealtime() - wiperModeChangedElapsed
                    <= WIPER_MODE_HIGHLIGHT_MS;
            drawWiperStatus(c, p, x, y, wiperMode, highlighted);
            return x + (wiperMode == 4 ? 83f : 77f);
        }
        return x;
    }

    /**
     * OFF 는 즉시 숨기고, 순간 입력인 MIST 만 2.5초 동안 유지한다. AUTO/INT/LOW/HIGH
     * 는 선택된 동안 계속 표시해 운전자가 현재 레버 위치를 바로 확인할 수 있게 한다.
     */
    private int visibleWiperMode(int rawMode) {
        int mode = Math.max(0, Math.min(5, rawMode));
        long now = SystemClock.elapsedRealtime();
        if (mode != lastRawWiperMode) {
            int previous = lastRawWiperMode;
            lastRawWiperMode = mode;
            if (mode != 0) {
                heldWiperMode = mode;
                wiperModeChangedElapsed = now;
            } else if (previous != 5) {
                heldWiperMode = 0;
            }
        }
        if (mode != 0) return mode;
        if (heldWiperMode == 5
                && now - wiperModeChangedElapsed <= WIPER_MODE_HIGHLIGHT_MS) {
            return heldWiperMode;
        }
        heldWiperMode = 0;
        return 0;
    }

    /** 문 열림 상태 바로 오른쪽에 붙는 소형 와이퍼 아이콘과 모드명. */
    private void drawWiperStatus(Canvas c, Paint p, float left, float cy, int mode,
                                 boolean highlighted) {
        String label;
        switch (mode) {
            case 1: label = "AUTO"; break;
            case 2: label = "INT"; break;
            case 3: label = "LOW"; break;
            case 4: label = "HIGH"; break;
            case 5: label = "MIST"; break;
            default: return;
        }

        int color = mode == 1 ? Color.rgb(42, 145, 235) : ink();
        float right = left + ("HIGH".equals(label) ? 83f : 77f);
        if (highlighted) {
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(frameDark || lightsOnBadge ? Color.rgb(47, 56, 66) : Color.rgb(222, 229, 234));
            scratchRect.set(left - 5f, cy - 20f, right, cy + 20f);
            c.drawRoundRect(scratchRect, 8f, 8f, p);
        }

        // Windshield outline and a single swept blade, kept vector-only so it
        // remains crisp at the small status-row size.
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(2.6f);
        p.setColor(color);
        scratchRect.set(left, cy - 13f, left + 28f, cy + 14f);
        c.drawArc(scratchRect, 205f, 130f, false, p);
        c.drawLine(left + 4f, cy + 7f, left + 24f, cy - 5f, p);
        c.drawLine(left + 4f, cy + 7f, left + 1f, cy + 12f, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        text(c, p, label, left + 34f, cy + 6f, 15f, color, Paint.Align.LEFT);
    }

    /** 투명 PNG 스프라이트에서 아이콘 한 개만 잘라 원래 상태표시 줄에 그린다. */
    private void drawStatusIcon(Canvas c, Paint p, int index, float left, float cy,
                                float width, float height) {
        if (statusIcons == null || statusIcons.isRecycled()) return;
        final float[][] bounds = {
                {0.04f, 0.30f, 0.25f, 0.68f},
                {0.32f, 0.30f, 0.53f, 0.68f},
                {0.56f, 0.24f, 0.73f, 0.76f},
                {0.77f, 0.22f, 0.95f, 0.78f}
        };
        if (index < 0 || index >= bounds.length) return;
        float[] b = bounds[index];
        int sw = statusIcons.getWidth();
        int sh = statusIcons.getHeight();
        scratchIRect.set(Math.round(sw * b[0]), Math.round(sh * b[1]),
                Math.round(sw * b[2]), Math.round(sh * b[3]));
        scratchRect.set(left, cy - height * 0.5f, left + width, cy + height * 0.5f);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        // 주간의 흰 배경에서는 흰 차체가 사라지므로 문 열림 아이콘에만
        // 진회색 변환을 건다. 빨간 문은 행렬상 원래 색을 유지한다.
        p.setColorFilter(index == 3 && !frameDark ? dayDoorFilter : null);
        p.setFilterBitmap(true);
        c.drawBitmap(statusIcons, scratchIRect, scratchRect, p);
        p.setColorFilter(null);
    }


    /**
     * 실제 차량(주행화면 자차 그림, 뒤에서 내려다본 모습) 위에 열린 문·트렁크·보닛을
     * 짙은 판으로 그린다. 좌표는 그림 폭·높이에 대한 비율(0~1)이다.
     */
    /** 위에서 본 열린 문짝: 경첩(hx,hy)에서 뒤·바깥쪽으로 35° 벌어진 두께 11 의 판. */
    private void drawOpenDoorPanel(Canvas c, Paint p, float hx, float hy, float side,
                                   float length, int fill, int edge) {
        double a = Math.toRadians(35);
        float dx = (float) Math.sin(a) * length * side;
        float dy = (float) Math.cos(a) * length;
        float nx = (float) Math.cos(a) * 11f * -side;   // 두께 방향(차체 쪽)
        float ny = (float) Math.sin(a) * 11f;
        Path leaf = new Path();
        leaf.moveTo(hx, hy);
        leaf.lineTo(hx + dx, hy + dy);
        leaf.lineTo(hx + dx + nx, hy + dy + ny);
        leaf.lineTo(hx + nx, hy + ny);
        leaf.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawPath(leaf, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(edge);
        c.drawPath(leaf, p);
        p.setStyle(Paint.Style.FILL);
    }


    private boolean hasOpenDoor(JSONObject doors) {
        return doors != null && (doors.optBoolean("fl", false)
                || doors.optBoolean("fr", false) || doors.optBoolean("rl", false)
                || doors.optBoolean("rr", false));
    }

    private boolean hasOpenWindow(JSONObject windows) {
        return windows != null && (windows.optBoolean("fl", false)
                || windows.optBoolean("fr", false) || windows.optBoolean("rl", false)
                || windows.optBoolean("rr", false));
    }

    /** 경고등 벡터(왼쪽 끝 x, 가운데 y, 폭 약 32). 0 주차브레이크, 1 에어백, 2 배터리, 3 엔진, 4 오일압력, 5 ABS. */
    private void drawWarnLamp(Canvas c, Paint p, float x, float y, int type, int color) {
        float cx = x + 16f;
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(3.5f);
        p.setColor(color);
        if (type == 0) {
            c.drawCircle(cx, y, 10f, p);
            scratchRect.set(cx - 16f, y - 13f, cx + 16f, y + 13f);
            c.drawArc(scratchRect, 125f, 110f, false, p);
            c.drawArc(scratchRect, -55f, 110f, false, p);
            text(c, p, "P", cx, y + 6f, 16f, color, Paint.Align.CENTER);
        } else if (type == 1) {
            // 순정 에어백 경고: 앉은 사람(왼쪽, 굵은 몸통) 앞에 펼쳐진 에어백(오른쪽 원)
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx - 6f, y - 11f, 4f, p);
            c.drawCircle(cx + 9f, y - 5f, 6.5f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(5f);
            p.setStrokeJoin(Paint.Join.ROUND);
            scratchPath.rewind();
            scratchPath.moveTo(cx - 5f, y - 4f);
            scratchPath.lineTo(cx - 8f, y + 5f);
            scratchPath.lineTo(cx + 1f, y + 6f);
            scratchPath.lineTo(cx + 3f, y + 13f);
            c.drawPath(scratchPath, p);
            p.setStrokeWidth(3f);
            c.drawLine(cx - 4f, y - 2f, cx + 3f, y + 1f, p);
            p.setStrokeJoin(Paint.Join.MITER);
        } else if (type == 2) {
            scratchRect.set(cx - 14f, y - 8f, cx + 14f, y + 11f);
            c.drawRoundRect(scratchRect, 2f, 2f, p);
            p.setStyle(Paint.Style.FILL);
            scratchRect.set(cx - 11f, y - 12f, cx - 5f, y - 8f);
            c.drawRect(scratchRect, p);
            scratchRect.set(cx + 5f, y - 12f, cx + 11f, y - 8f);
            c.drawRect(scratchRect, p);
            p.setStyle(Paint.Style.STROKE);
            c.drawLine(cx - 10f, y + 2f, cx - 4f, y + 2f, p);
            c.drawLine(cx + 4f, y + 2f, cx + 10f, y + 2f, p);
            c.drawLine(cx + 7f, y - 1f, cx + 7f, y + 5f, p);
        } else if (type == 5) {
            // 순정 ABS 경고: 원 안의 ABS 글자, 양옆 괄호
            c.drawCircle(cx, y, 11f, p);
            scratchRect.set(cx - 17f, y - 14f, cx + 17f, y + 14f);
            c.drawArc(scratchRect, 125f, 110f, false, p);
            c.drawArc(scratchRect, -55f, 110f, false, p);
            text(c, p, "ABS", cx, y + 3.5f, 9.5f, color, Paint.Align.CENTER);
        } else if (type == 4) {
            // 순정 엔진오일 압력 경고: 오일통(왼쪽 손잡이, 오른쪽 주둥이)과 떨어지는 방울
            p.setStrokeJoin(Paint.Join.ROUND);
            scratchPath.rewind();
            scratchPath.moveTo(cx - 9f, y - 2f);
            scratchPath.lineTo(cx - 5f, y - 6f);
            scratchPath.lineTo(cx + 2f, y - 6f);
            scratchPath.lineTo(cx + 5f, y - 3f);
            scratchPath.lineTo(cx + 15f, y - 7f);
            scratchPath.lineTo(cx + 5f, y + 7f);
            scratchPath.lineTo(cx - 9f, y + 7f);
            scratchPath.close();
            c.drawPath(scratchPath, p);
            c.drawLine(cx - 9f, y - 1f, cx - 16f, y - 5f, p);
            c.drawLine(cx - 16f, y - 5f, cx - 15f, y - 9f, p);
            c.drawLine(cx - 4f, y - 6f, cx - 4f, y - 10f, p);
            c.drawLine(cx - 7f, y - 10f, cx - 1f, y - 10f, p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx + 15f, y + 6f, 2.2f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeJoin(Paint.Join.MITER);
        } else {
            // 순정 엔진 경고: 엔진 블록 옆모습(위 흡기, 왼쪽 마운트, 오른쪽 팬)
            p.setStrokeJoin(Paint.Join.ROUND);
            scratchPath.rewind();
            scratchPath.moveTo(cx - 9f, y - 5f);
            scratchPath.lineTo(cx + 6f, y - 5f);
            scratchPath.lineTo(cx + 9f, y - 1f);
            scratchPath.lineTo(cx + 12f, y - 1f);
            scratchPath.lineTo(cx + 12f, y - 5f);
            scratchPath.lineTo(cx + 15f, y - 5f);
            scratchPath.lineTo(cx + 15f, y + 9f);
            scratchPath.lineTo(cx + 12f, y + 9f);
            scratchPath.lineTo(cx + 12f, y + 6f);
            scratchPath.lineTo(cx + 8f, y + 11f);
            scratchPath.lineTo(cx - 5f, y + 11f);
            scratchPath.lineTo(cx - 9f, y + 7f);
            scratchPath.lineTo(cx - 9f, y + 4f);
            scratchPath.lineTo(cx - 13f, y + 4f);
            scratchPath.lineTo(cx - 13f, y + 9f);
            scratchPath.lineTo(cx - 16f, y + 9f);
            scratchPath.lineTo(cx - 16f, y - 3f);
            scratchPath.lineTo(cx - 13f, y - 3f);
            scratchPath.lineTo(cx - 13f, y + 1f);
            scratchPath.lineTo(cx - 9f, y + 1f);
            scratchPath.close();
            c.drawPath(scratchPath, p);
            c.drawLine(cx - 2f, y - 5f, cx - 2f, y - 10f, p);
            c.drawLine(cx - 7f, y - 10f, cx + 3f, y - 10f, p);
            p.setStrokeJoin(Paint.Join.MITER);
        }
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    private boolean hasVehicleOpening(JSONObject doors, JSONObject windows) {
        return hasOpenDoor(doors) || hasOpenWindow(windows)
                || (doors != null && (doors.optBoolean("hood", false)
                || doors.optBoolean("trunk", false)));
    }

    private void drawSeatbeltIcon(Canvas c, Paint p, float x, float y) {
        int red = Color.rgb(230, 48, 58);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(4f);
        p.setColor(red);
        c.drawCircle(x, y - 10f, 4f, p);
        scratchPath.rewind();
        scratchPath.moveTo(x - 2f, y - 5f);
        scratchPath.lineTo(x - 7f, y + 11f);
        scratchPath.lineTo(x + 8f, y + 11f);
        scratchPath.lineTo(x + 3f, y - 3f);
        c.drawPath(scratchPath, p);
        c.drawLine(x - 6f, y - 4f, x + 8f, y + 13f, p);
        p.setStrokeCap(Paint.Cap.BUTT);
    }


    private void drawLamp(Canvas c, Paint p, float x, float y, int kind) {
        int color = kind == 1 ? Color.rgb(44, 128, 238) : Color.rgb(39, 177, 89);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(color);
        scratchRect.set(x + 22f, y - 10f, x + 36f, y + 10f);
        c.drawArc(scratchRect, 90f, 180f, false, p);
        for (int i = -1; i <= 1; i++) {
            float yy = y + i * 7f;
            if (kind == 2) {
                c.drawLine(x, yy + 4f, x + 18f, yy, p);
            } else {
                c.drawLine(x, yy, x + 18f, yy, p);
            }
        }
        if (kind == 2) {
            scratchPath.rewind();
            scratchPath.moveTo(x + 9f, y - 12f);
            scratchPath.lineTo(x + 13f, y - 6f);
            scratchPath.lineTo(x + 9f, y);
            scratchPath.lineTo(x + 13f, y + 6f);
            scratchPath.lineTo(x + 9f, y + 12f);
            c.drawPath(scratchPath, p);
        }
    }

    private void drawSteeringWheel(Canvas c, Paint p, float cx, float cy, float angle,
                                   boolean enabled, int steerWarning) {
        if (wheelImage != null && !wheelImage.isRecycled()) {
            drawWheelImage(c, p, cx, cy, angle, enabled, steerWarning);
            return;
        }
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        int wheelBg = wheelStatusColor(enabled, steerWarning);
        p.setColor(wheelBg);
        c.drawCircle(cx, cy, 36f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4f);
        p.setColor(Color.rgb(246, 248, 249));
        c.drawCircle(cx, cy, 28f, p);
        double rad = Math.toRadians(-angle);
        double[] spokes = {-90d, 30d, 150d};
        for (double deg : spokes) {
            double a = rad + Math.toRadians(deg);
            c.drawLine(cx + (float) Math.cos(a) * 7f, cy + (float) Math.sin(a) * 7f,
                    cx + (float) Math.cos(a) * 24f, cy + (float) Math.sin(a) * 24f, p);
        }
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy, 6f, p);
    }

    /** hud_wheel.png 을 지름 72px 원 안에 맞춰 조향각만큼 회전시켜 그린다.
     *  해제 상태에서는 회색조 + 반투명으로 낮춰 기존 벡터 핸들과 같은 인상을 유지한다. */
    private void drawWheelImage(Canvas c, Paint p, float cx, float cy, float angle,
                                boolean enabled, int steerWarning) {
        float target = 72f;
        int w = wheelImage.getWidth();
        int h = wheelImage.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float scale = target / Math.max(w, h);

        wheelMatrix.reset();
        wheelMatrix.postTranslate(-w * 0.5f, -h * 0.5f);
        wheelMatrix.postScale(scale, scale);
        wheelMatrix.postRotate(-angle);
        wheelMatrix.postTranslate(cx, cy);

        // 핸들 사진이 검정이라 어두운 주행 패널에서 묻힌다.
        // 뒤에 상태색 원을 깔아 스포크 사이로 비치게 하고, 바깥 링으로 한 번 더 구분한다.
        p.setShader(null);
        p.setColorFilter(null);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
        int wheelBg = wheelStatusColor(enabled, steerWarning);
        p.setColor(wheelBg);
        c.drawCircle(cx, cy, 34f, p);

        boolean vivid = enabled || steerWarning > 0;
        p.setFilterBitmap(true);
        p.setColorFilter(vivid ? null : wheelGrayFilter());
        p.setAlpha(vivid ? 255 : 170);
        c.drawBitmap(wheelImage, wheelMatrix, p);
        p.setColorFilter(null);
        p.setAlpha(255);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(wheelBg);
        c.drawCircle(cx, cy, 36f, p);
    }

    private static int wheelStatusColor(boolean enabled, int steerWarning) {
        return steerWarning >= 2 ? Color.rgb(210, 42, 52)
                : (steerWarning == 1 ? Color.rgb(242, 177, 38)
                : (enabled ? Color.rgb(18, 95, 225) : Color.rgb(92, 101, 107)));
    }

    private ColorMatrixColorFilter wheelGrayFilter() {
        if (wheelGray == null) {
            ColorMatrix m = new ColorMatrix();
            m.setSaturation(0f);
            wheelGray = new ColorMatrixColorFilter(m);
        }
        return wheelGray;
    }

    /**
     * NOO·곡선·카메라 감속으로 실제 적용 중인 상한과 그 원인.
     * SET 원 오른쪽에 EON 화면과 같은 황토색으로 세운다. 설정속도와 차이가
     * 없으면(EON 기준 0.5 km/h 이내) EON 이 0 을 보내므로 아무것도 안 그린다.
     */
    private void drawApplySpeed(Canvas c, Paint p, JSONObject s) {
        int applySpeed = s.optInt("applySpeed", 0);
        if (applySpeed <= 0) {
            return;
        }
        String source = s.optString("applySource", "");
        float cx = DRIVE_CX + APPLY_DX;
        text(c, p, Integer.toString(applySpeed), cx, 171f + 12f, 40f, APPLY_OCHRE,
                Paint.Align.LEFT);
        if (!source.isEmpty()) {
            text(c, p, source.toUpperCase(Locale.US), cx, 171f + 36f, 18f, APPLY_OCHRE,
                    Paint.Align.LEFT);
        }
    }

    /** SET 원 크기 배율(원래 반지름 36). */
    private static final float SET_SCALE = 1.15f;
    private static final float SET_R = 36f * SET_SCALE;

    /** SET 원이 전방충돌 경고도 함께 표시한다. AEB(빨강)가 FCW(노랑)보다 우선한다. */
    private void drawSetSpeed(Canvas c, Paint p, float cx, float cy, int set,
                              boolean enabled, JSONObject s) {
        boolean valid = enabled && set > 0 && set < 255;
        boolean aeb = s.optBoolean("stockAeb", false);
        boolean fcw = !aeb && s.optBoolean("stockFcw", false);
        int inactiveAccent = frameDark
                ? Color.rgb(139, 147, 152) : Color.rgb(88, 98, 106);
        int accent = aeb ? Color.rgb(210, 42, 52)
                : (fcw ? Color.rgb(214, 151, 20)
                : (valid ? Color.rgb(18, 149, 224) : inactiveAccent));
        int fill = aeb ? Color.rgb(230, 48, 58)
                : (fcw ? Color.rgb(255, 205, 52)
                : (frameDark ? Color.rgb(26, 32, 40) : Color.rgb(232, 235, 237)));
        // This value sits inside its own opaque badge. Using sky-band ink here
        // made cloudy daytime skies select white text on the white daytime badge.
        int valueColor = aeb ? Color.WHITE : (fcw ? Color.rgb(28, 30, 32)
                : (frameDark ? Color.rgb(238, 242, 246) : Color.rgb(18, 18, 18)));

        // 2026-10-15 요청: 원·테두리·숫자를 15% 크게(SET_SCALE). 아래 "SET" 글자는 그대로.
        // 커진 만큼 원을 위로 올려 아래 "SET" 글자와의 간격을 원래대로 둔다.
        float ccy = cy - (SET_R - 36f);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawCircle(cx, ccy, SET_R, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6f * SET_SCALE);
        p.setColor(accent);
        c.drawCircle(cx, ccy, SET_R, p);
        text(c, p, valid ? Integer.toString(set) : "--", cx, ccy + 9f * SET_SCALE, 29f * SET_SCALE,
                valueColor, Paint.Align.CENTER);
        textNormal(c, p, "SET", cx, cy + SIGN_LABEL_BASE, SIGN_LABEL_SIZE, accent, Paint.Align.CENTER);
    }

    /** 도로 제한속도: SET 원과 같은 크기의 파란 원(흰 테두리·어두운 가장자리), 흰 숫자, 아래 "LIMIT". */
    private void drawRoadLimit(Canvas c, Paint p, float cx, float cy, int limit) {
        float ccy = cy - (SET_R - 36f);
        int blue = Color.rgb(28, 108, 200);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(40, 44, 50));
        c.drawCircle(cx, ccy, SET_R + 1.8f, p);
        p.setColor(Color.rgb(246, 248, 250));
        c.drawCircle(cx, ccy, SET_R, p);
        p.setColor(blue);
        c.drawCircle(cx, ccy, SET_R - 6.5f, p);
        text(c, p, Integer.toString(limit), cx, ccy + 9f * SET_SCALE, 29f * SET_SCALE,
                Color.WHITE, Paint.Align.CENTER);
        // 2026-11-07 요청: 과속카메라 남은거리 글자처럼 원 오른쪽, 아랫줄을 원 아래선에 맞춘다.
        float outerR = SET_R + 1.8f;
        // 색은 카메라·감속 출처 글자처럼 주야 배경에 따라 검정/흰색(ink()).
        textNormal(c, p, "LIMIT", cx + outerR + 10f / SIGN_SCALE, ccy + outerR - 3f / SIGN_SCALE, SIGN_LABEL_SIZE,
                ink(), Paint.Align.LEFT);
    }

    /** 감속(적용)속도: SET 원 2/3 크기의 주황 테두리 원, 숫자는 SET 숫자색, 아래 출처(CAM/SEC…). 화면 좌표. */
    private void drawApplySpeed(Canvas c, Paint p, int apply, String source) {
        float k = SIGN_SCALE;  // SET 원과 같은 배율
        int orange = Color.rgb(236, 104, 12);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(frameDark ? Color.rgb(26, 32, 40) : Color.rgb(232, 235, 237));
        c.drawCircle(APPLY_X, APPLY_Y, APPLY_R, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6f * SET_SCALE * k);
        p.setColor(orange);
        c.drawCircle(APPLY_X, APPLY_Y, APPLY_R, p);
        text(c, p, Integer.toString(apply), APPLY_X, APPLY_Y + 9f * SET_SCALE * k, 29f * SET_SCALE * k,
                frameDark ? Color.rgb(238, 242, 246) : Color.rgb(18, 18, 18), Paint.Align.CENTER);
        if (source != null && !source.isEmpty()) {
            // 2026-11-07 요청: 과속카메라 남은거리 글자처럼 원 오른쪽, 아랫줄을 원 아래선에 맞추고
            // 같은 크기(CAM_SIDE_TEXT_SIZE, 화면 배율 SIGN_SCALE)·같은 색(주야 배경에 따라 ink()).
            text(c, p, source.toUpperCase(Locale.US), APPLY_X + APPLY_R + 10f, APPLY_Y + APPLY_R - 3f,
                    CAM_SIDE_TEXT_SIZE * SIGN_SCALE, ink(), Paint.Align.LEFT);
        }
    }

    /**
     * 과속방지턱 아이콘.
     *
     * 2026-08-19: EON 이 쓰는 것과 같은 삼각 경고표지 그림
     * (selfdrive/assets/images/speed_bump.png 사본 = res/drawable-nodpi/hud_speed_bump.png)
     * 을 그대로 쓴다. 리소스가 없으면 예전 벡터 아이콘으로 떨어진다.
     */
    private void drawBumpIcon(Canvas c, Paint p, float cx, float cy, int dist) {
        p.setShader(null);
        if (speedBumpImage != null && !speedBumpImage.isRecycled()) {
            float h = 86f * CAM_ICON_SCALE;
            float w = h * speedBumpImage.getWidth() / (float) speedBumpImage.getHeight();
            scratchRect.set(cx - w / 2f, cy - h / 2f + 2f, cx + w / 2f, cy + h / 2f + 2f);
            p.setStyle(Paint.Style.FILL);
            p.setAlpha(255);
            p.setFilterBitmap(true);
            c.drawBitmap(speedBumpImage, null, scratchRect, p);
            // 남은거리는 그림 오른쪽, 그림이 보이는 아래선에 맞춘다. 테마색(낮 검정 / 밤 흰색)
            float bottom = scratchRect.top + h * BUMP_VISIBLE_BOTTOM;
            text(c, p, distanceText(dist), cx + w / 2f + 8f / SIGN_SCALE, bottom - 3f / SIGN_SCALE,
                    CAM_SIDE_TEXT_SIZE, ink(), Paint.Align.LEFT);
            return;
        }
        int iconSave = c.save();
        c.scale(CAM_ICON_SCALE, CAM_ICON_SCALE, cx, cy);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(250, 250, 250));
        c.drawCircle(cx, cy, 36f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6f);
        p.setColor(Color.rgb(240, 192, 32));
        c.drawCircle(cx, cy, 36f, p);

        // 둔덕 실루엣 + 줄무늬
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(46, 48, 52));
        scratchRect.set(cx - 24f, cy - 8f, cx + 24f, cy + 32f);
        c.drawArc(scratchRect, 180f, 180f, false, p);
        c.drawRect(cx - 24f, cy + 10f, cx + 24f, cy + 13f, p);
        p.setColor(Color.rgb(240, 192, 32));
        for (int i = -1; i <= 1; i++) {
            float bx = cx + i * 11f;
            float half = 24f;
            float t = Math.abs(bx - cx) / half;
            float h = 19f * (float) Math.sqrt(Math.max(0f, 1f - t * t));
            c.drawRect(bx - 2.5f, cy + 11f - h, bx + 2.5f, cy + 11f, p);
        }
        c.restoreToCount(iconSave);

        float r = 36f * CAM_ICON_SCALE;
        text(c, p, distanceText(dist), cx + r + 10f / SIGN_SCALE, cy + r - 3f / SIGN_SCALE,
                CAM_SIDE_TEXT_SIZE, ink(), Paint.Align.LEFT);
    }

    private void drawCamera(Canvas c, Paint p, float cx, float cy, int limit, int dist, boolean section,
                            int sectionAvg, boolean rear, boolean rearHold) {
        // Match EON onroad.cc: a camera is valid only while both the limit and
        // positive remaining distance are present.  This also fails closed if
        // an older sender leaves only camLimitSpeed behind after passing it.
        if (limit <= 0 || dist <= 0) {
            return;
        }
        p.setShader(null);
        int iconSave = c.save();
        c.scale(CAM_ICON_SCALE, CAM_ICON_SCALE, cx, cy);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(250, 250, 250));
        c.drawCircle(cx, cy, 36f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6f);
        p.setColor(Color.rgb(220, 45, 45));
        c.drawCircle(cx, cy, 36f, p);
        text(c, p, Integer.toString(limit), cx, cy + 9f, 29f, Color.rgb(20, 20, 20), Paint.Align.CENTER);
        c.restoreToCount(iconSave);
        // 남은거리는 원 오른쪽, 아랫줄이 원 아래선에 맞는다. 구간단속은 "구간 거리" 위, "평균 속도" 아래.
        float r = 36f * CAM_ICON_SCALE;
        float tx = cx + r + 10f / SIGN_SCALE;
        float base = cy + r - 3f / SIGN_SCALE;
        // 후면 단속: 다가갈 때는 "후면 거리", 지난 뒤에는 남은 유지거리를 "후면 유지 거리"로.
        String prefix = section ? lang("구간 ", "ZONE ")
                : rearHold ? lang("후면 유지 ", "REAR HOLD ")
                : rear ? lang("후면 ", "REAR ") : "";
        String distText = prefix + distanceText(dist);
        if (section && sectionAvg > 0) {
            // 구간단속 평균속도. 제한속도를 넘으면 빨간색.
            int color = sectionAvg > limit ? Color.rgb(220, 45, 45) : ink();
            text(c, p, lang("평균 ", "AVG ") + sectionAvg, tx, base, CAM_SIDE_TEXT_SIZE, color,
                    Paint.Align.LEFT);
            base -= CAM_SIDE_TEXT_SIZE * 1.05f;
        }
        text(c, p, distText, tx, base, CAM_SIDE_TEXT_SIZE, ink(), Paint.Align.LEFT);
    }

    private static final float TPMS_LOW_PSI = 30f;


    private boolean tpmsLow(float value) {
        return value >= 5f && value <= 60f && value <= TPMS_LOW_PSI;
    }

    private String tpmsText(float v) {
        return (v < 5f || v > 60f) ? "--" : Integer.toString(Math.round(v));
    }

    private float tpmsValue(JSONObject t, String key) {
        return t == null ? -1f : (float) t.optDouble(key, -1d);
    }

    private Bitmap decodeUnscaled(String name) {
        int id = getResources().getIdentifier(name, "drawable", getPackageName());
        if (id == 0) {
            return null;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inScaled = false;
        return BitmapFactory.decodeResource(getResources(), id, opts);
    }

    /**
     * 회전 그림 고르기.
     * 1순위 = 티맵이 보내준 현재 회전 아이콘(모든 회전종류 지원, current=true 일 때만).
     * 2순위 = 앱에 넣은 hud_turn_* 그림(직진·좌우회전·유턴·분기·방향·도착).
     * 둘 다 없으면 null 을 돌려주어 호출부가 벡터 화살표로 폴백한다.
     */
    private Bitmap turnIcon(int type, String label, boolean current) {
        if (current && tmapIconEnabled) {
            Bitmap tmap = tbtCompactFrame.get();
            // 자산 교체(swapAsset)도 assetLock 안에서 일어나므로 렌더 중 재활용되지 않는다.
            if (tmap != null && !tmap.isRecycled() && tmap.getWidth() > 0 && tmap.getHeight() > 0) {
                return tmap;
            }
        }
        int dir = turnDirection(type, label);
        Bitmap icon = (dir >= 0 && dir < turnImages.length) ? turnImages[dir] : null;
        return (icon != null && !icon.isRecycled()) ? icon : null;
    }

    /**
     * NOO 안내 — 지도 패널의 카드를 없애고 주행 패널 한가운데에 표시한다.
     * 화살표와 남은거리는 안내가 살아 있을 때만, 상태줄은 항상 표시한다.
     * 색은 동작 중이면 테마색(낮 검정 / 밤 흰색), 대기 중이면 흐린색.
     */
    private void drawNooTurn(Canvas c, Paint p, JSONObject s) {
        drawNooTurn(c, p, s, false);
    }

    /** center: NOO_CX 를 가운데로 삼아 화살표·거리·상태줄을 모두 가운데 맞춘다(네비모드). */
    private void drawNooTurn(Canvas c, Paint p, JSONObject s, boolean center) {
        JSONObject navi = s.optJSONObject("navi");
        int nooMode = s.optInt("nooMode", s.optInt("atcMode", 0));  // legacy wire key fallback
        boolean guidance = navi != null && navi.optBoolean("active", false)
                && navi.optBoolean("guidanceLive", false)
                && navi.optInt("remainDist", 0) > 0;
        int dist = guidance ? navi.optInt("turnDist", -1) : -1;
        boolean armed = nooMode >= 1 && guidance && dist >= 0;
        int color = armed ? ink() : dim();

        // 화살표는 안내가 살아 있을 때만, 깜박이지 않고 계속 떠 있는다.
        if (armed) {
            // NOO_CX 는 오른쪽 끝. 화살표·남은거리는 그 왼쪽 열에 가운데 맞춘다.
            float arrowX = center ? NOO_CX : NOO_CX - NOO_ICON_H * 0.75f;
            if (!drawTurnIcon(c, p, arrowX, NOO_CY, NOO_ICON_H, navi.optInt("turnType", 0),
                    navi.optString("title", ""), color, true)) {
                drawScaledArrow(c, p, arrowX, NOO_CY, navi.optInt("turnType", 0),
                        NOO_ARROW_SCALE, navi.optString("title", ""), color);
            }
            text(c, p, distanceText(dist), arrowX, NOO_CY + NOO_TEXT_DY, 28f, color,
                    Paint.Align.CENTER);
        }
        // 상태 줄은 안내가 없어도 항상 뜬다. NOO 가 무엇을 할 참인지(몇 m 앞
        // 어느 방향) 또는 왜 못 하는지를 한 줄로 알려준다.
        text(c, p, nooEventText(s, nooMode, guidance, dist), NOO_CX, NOO_CY + NOO_LANE_DY,
                NOO_LANE_SIZE, color, center ? Paint.Align.CENTER : Paint.Align.RIGHT);
    }

    private String nooSide(int direction) {
        return direction < 0 ? lang("좌", "L") : lang("우", "R");
    }

    /**
     * NOO 상태 한 줄. 우선순위는 실제로 무엇을 하고 있는지 → 무엇을 할 참인지 →
     * 왜 못 하는지 순이다.
     */
    private String nooEventText(JSONObject s, int nooMode, boolean guidance, int dist) {
        if (nooMode < 1) {
            return lang("NOO 꺼짐", "NOO OFF");
        }
        JSONObject noo = s.optJSONObject("noo");
        int laneDir = noo == null ? 0 : noo.optInt("dir", 0);
        int cur = noo == null ? 0 : noo.optInt("cur", 0);
        int tgt = noo == null ? 0 : noo.optInt("tgt", 0);
        int cam = noo == null ? 0 : noo.optInt("cam", 0);
        int map = noo == null ? 0 : noo.optInt("map", 0);
        int turnDir = s.optInt("atcDirection", 0);
        double blend = s.optDouble("atcBlend", 0d);
        // 거리는 바로 윗줄에 크게 떠 있으므로 여기서는 방향과 사유만 짧게 쓴다.
        // 주행패널 오른쪽 끝(952)까지 여유가 70px 뿐이라 길면 잘린다.
        String reason = noo == null ? "" : noo.optString("reason", "");
        // A request may still be waiting at the regular lane-change speed gate.
        if (turnDir == 0 && blend <= 0.005d && "low_speed".equals(reason)) {
            return lang("차선변경 속도 대기", "WAIT SPEED");
        }
        // 1) 차선변경을 이미 요청한 상태.
        if (laneDir != 0) {
            return nooSide(laneDir) + lang(" 차선변경", " LANE CHG");
        }
        // 2) 회전 조향을 잡았거나 지도경로를 섞기 시작한 상태.
        if (turnDir != 0 || blend > 0.005d) {
            return nooSide(turnDir) + lang("회전 조향", " TURN");
        }
        if (!guidance) {
            return lang("안내 없음", "NO ROUTE");
        }
        // 인게이지 전에는 NOO 가 네비 차로를 읽지 않아 cam/map 이 0 이다. 네비에
        // 차로가 떠 있어도 "차로안내 없음"으로 보이지 않게 대기로 쓴다.
        if (!s.optBoolean("enabled", false) && cur == 0 && cam == 0 && map == 0) {
            return lang("NOO 대기", "NOO STANDBY");
        }
        // Show the planner's actual gate before the intended target lane.
        switch (reason) {
            case "blindspot": return lang("옆 차량 감지", "BLIND SPOT");
            case "road_edge": return lang("옆 차로 공간 부족", "LANE BLOCKED");
            case "confirm_open": return lang("옆 차로 확인 중", "CHECKING LANE");
            case "confirm_lane": return lang("변경 차로 확인 중", "CONFIRMING LANE");
            case "canceled": return lang("운전자 취소", "DRIVER CANCEL");
            case "too_close": return lang("분기·회전 임박", "TOO CLOSE");
            case "too_far": return lang("차선변경 거리 대기", "WAIT DISTANCE");
            case "stale": return lang("최신 안내 대기", "WAIT NAV DATA");
            case "off_route": return lang("경로 재탐색 중", "OFF ROUTE");
            case "lc_off": return lang("차선변경 꺼짐", "LANE CHG OFF");
            case "nav_gps": return lang("내비 위치 불량", "NAV GPS WAIT");
            // 카메라 차로판정이 안 된 이유(lane_count.estimate).
            case "cam_prob": return lang("차선 인식 약함", "WEAK LINES");
            case "cam_edge": return lang("도로끝 불확실", "EDGE UNSURE");
            case "cam_sect": return lang("차선폭 판정 불가", "LANE WIDTH ?");
            case "cam_fork": return lang("분기·합류 구간", "FORK/MERGE");
            case "cam_count": return lang("차로수 범위 밖", "LANE COUNT ?");
            case "cam_none": return lang("차선 정보 없음", "NO LANES");
            default: break;
        }
        // 3) 계획은 섰지만 아직 실행 전 — 어느 차로로 갈지.
        if (cur > 0 && tgt > 0 && cur != tgt) {
            return cur + "→" + tgt + lang("차로 ", "L ") + nooSide(tgt - cur);
        }
        if (cur > 0 && tgt > 0) {
            return lang("차로 유지", "KEEP LANE");
        }
        // 4) 계획이 안 서는 이유.
        if (cam > 0 && map > 0) {
            return lang("차로 c", "LANE c") + cam + "/m" + map;
        }
        if (map > 0) {
            return lang("차로판정 실패", "NO CAM LANES");
        }
        return lang("차로안내 없음", "NO LANE GUIDE");
    }

    private static final int TBT_GREEN = Color.rgb(31, 122, 72);
    private static final int TBT_GREEN_DARK = Color.rgb(20, 98, 57);
    /** 분기 실사 이미지 폭과, 도착정보 바를 침범하지 않는 아래 한계. */
    private static final float JUNCTION_W = 340f;
    private static final float JUNCTION_LEFT = MAP_LEFT + 2f;
    /** 도착정보 바(위끝 396) 바로 위까지. */
    private static final float JUNCTION_BOTTOM_MAX = HEIGHT - 62f;
    /** 도착정보 바는 실사 이미지와 같은 폭·같은 왼쪽 기준. */
    private static final float ETA_H = 58f;
    /** 차로 상자: 마커 가로 위치(지도 폭 비율). 높이는 도착정보 바(ETA_H)와 같다. */
    private static final float KAKAO_MARKER_X = 0.78f;
    private static final float TMAP_MARKER_X = 0.5f;
    private static final float NAVER_MARKER_X = 0.63f;
    /** 패널 아래끝(HEIGHT)에 딱 붙인다. */
    private static final float ETA_TOP = HEIGHT - ETA_H;

    /**
     * 실제 회전 그림(turn_l/turn_r)을 중심 (cx, cy) 에 height 픽셀로 그린다.
     * 흰색 원본이라 color 가 흰색이면 그대로, 아니면 그 색으로 물들인다.
     * 그림이 없는 회전종류면 false 를 돌려주어 호출부가 벡터로 폴백한다.
     */
    private boolean drawTurnIcon(Canvas c, Paint p, float cx, float cy, float height,
                                 int type, String label, int color, boolean current) {
        Bitmap icon = turnIcon(type, label, current);
        if (icon == null) {
            return false;
        }
        float w = height * icon.getWidth() / (float) icon.getHeight();
        scratchRect.set(cx - w / 2f, cy - height / 2f, cx + w / 2f, cy + height / 2f);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        p.setFilterBitmap(true);
        p.setColorFilter(color == Color.WHITE ? null
                : new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        c.drawBitmap(icon, null, scratchRect, p);
        p.setColorFilter(null);
        return true;
    }

    /**
     * 1행(현재 회전)은 티맵 PNG 를 그대로 쓴다 — 고가차도·복잡분기 아이콘이
     * 살아 있어야 하기 때문. 2행(다음 회전)만 1행과 같은 녹색으로 직접 그려
     * 폭을 줄인다. 패킷의 navi.next 가 없으면 그리지 않는다.
     */
    /**
     * TBT 1행 — 폰 티맵 화면의 초록 배너와 같은 형태로 직접 그린다.
     * 티맵이 보내주는 tbt_current_full.png 는 "157m 교차로" 가 한 줄로 붙은
     * 가로형이라, 거리 아래에 도로명을 넣는 폰 화면 모양이 나오지 않는다.
     * 패킷에 turnType / turnDist / title 이 있으므로 직접 그린다.
     * 그린 아래쪽 y 를 돌려주어 2행을 바로 밑에 붙인다.
     */
    private float drawTbtBanner(Canvas c, Paint p, JSONObject navi, float left, float top) {
        if (navi == null || !navi.optBoolean("active", false)) {
            return top;
        }
        int dist = navi.optInt("turnDist", -1);
        if (dist < 0) {
            return top;
        }
        final float w = 342f;
        final float h = 126f;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(TBT_GREEN);
        scratchRect.set(left, top, left + w, top + h);
        c.drawRoundRect(scratchRect, 8f, 8f, p);
        String label = navi.optString("title", "");
        int turnType = navi.optInt("turnType", 0);
        // 실제 티맵 화면처럼 굵은 흰 화살표 그림을 쓴다. 그림이 없는 회전종류는 벡터.
        if (!drawTurnIcon(c, p, left + 52f, top + 50f, 68f, turnType, label, Color.WHITE, true)) {
            drawScaledArrow(c, p, left + 46f, top + 50f, turnType, 1.25f, label);
        }
        text(c, p, distanceText(dist), left + 104f, top + 74f, 50f, Color.WHITE, Paint.Align.LEFT);
        String title = label;
        if (title.length() > 7) {
            title = title.substring(0, 7);
        }
        if (title.length() > 0) {
            // 도로명은 한 단 어두운 녹색 박스에 넣는다(티맵과 같은 형태).
            p.setStyle(Paint.Style.FILL);
            p.setColor(TBT_GREEN_DARK);
            scratchRect.set(left + 100f, top + 84f, left + w - 8f, top + h - 6f);
            c.drawRoundRect(scratchRect, 6f, 6f, p);
            text(c, p, title, left + 110f, top + h - 14f, 26f, Color.WHITE, Paint.Align.LEFT);
        }
        return top + h;
    }


    private void drawTbtNext(Canvas c, Paint p, JSONObject navi, float left, float top) {
        if (navi == null || !navi.optBoolean("active", false)) {
            return;
        }
        JSONObject next = navi.optJSONObject("next");
        if (next == null) {
            return;
        }
        int nextDist = next.optInt("turnDist", -1);
        if (nextDist < 0) {
            return;
        }
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(TBT_GREEN);
        // 폭 352 -> 176 (절반). 안쪽 화살표/글자도 같이 줄인다.
        scratchRect.set(left, top, left + 176f, top + 52f);
        c.drawRoundRect(scratchRect, 7f, 7f, p);
        int nextType = next.optInt("turnType", 0);
        String nextLabel = next.optString("title", "");
        if (!drawTurnIcon(c, p, left + 28f, top + 25f, 30f, nextType, nextLabel, Color.WHITE, false)) {
            drawScaledArrow(c, p, left + 28f, top + 26f, nextType, 0.62f, nextLabel);
        }
        text(c, p, distanceText(nextDist), left + 56f, top + 36f, 24f, Color.WHITE, Paint.Align.LEFT);
    }

    // 회전 방향 종류. EON onroad_navi.inc 의 CarrotTurnDirection 과 1:1 대응.
    private static final int TURN_STRAIGHT = 0;
    private static final int TURN_LEFT = 1;
    private static final int TURN_RIGHT = 2;
    private static final int TURN_STRAIGHT_LEFT = 3;
    private static final int TURN_STRAIGHT_RIGHT = 4;
    private static final int TURN_LEFT_RIGHT = 5;
    private static final int TURN_UTURN = 6;
    private static final int TURN_SLIGHT_LEFT = 7;
    private static final int TURN_SLIGHT_RIGHT = 8;
    private static final int TURN_ARRIVE = 9;

    /**
     * 티맵 turn_type + 안내문구 → 회전 방향.
     *
     * 2026-08-19: 예전 매핑({12,16,20,3,5} 좌 / {13,18,21,4,6} 우)은 근거 없는
     * 추정이라 티맵 화면과 자주 어긋났다. EON onroad_navi.inc 의
     * carrotTurnDirection() 과 완전히 같은 규칙으로 교체한다(코드 우선,
     * 못 맞추면 안내문구로 보정).
     */
    private static int turnDirection(int type, String label) {
        String v = label == null ? "" : label.toLowerCase(Locale.US);
        if (type == 20) return TURN_STRAIGHT_LEFT;
        if (type == 21) return TURN_STRAIGHT_RIGHT;
        if (type == 22) return TURN_LEFT_RIGHT;
        if (v.contains("\uc720\ud134") || v.contains("u-turn") || type == 14) return TURN_UTURN;
        if (v.contains("\ubaa9\uc801\uc9c0") || v.contains("\ub3c4\ucc29") || type == 2) return TURN_ARRIVE;
        if (v.contains("\uc67c\ucabd \ubc29\ud5a5") || v.contains("\uc88c\uce21 \ubc29\ud5a5")
                || v.contains("\ube44\uc2a4\ub4ec\ud788 \uc67c\ucabd")
                || type == 16 || type == 17) return TURN_SLIGHT_LEFT;
        if (v.contains("\uc624\ub978\ucabd \ubc29\ud5a5") || v.contains("\uc6b0\uce21 \ubc29\ud5a5")
                || v.contains("\ube44\uc2a4\ub4ec\ud788 \uc624\ub978\ucabd")
                || type == 18 || type == 19) return TURN_SLIGHT_RIGHT;
        if (v.contains("\uc88c\ud68c\uc804") || v.contains("\uc67c\ucabd") || type == 12) return TURN_LEFT;
        if (v.contains("\uc6b0\ud68c\uc804") || v.contains("\uc624\ub978\ucabd") || type == 13) return TURN_RIGHT;
        return TURN_STRAIGHT;
    }

    private void drawScaledArrow(Canvas c, Paint p, float cx, float cy, int type,
                                 float scale, String label) {
        drawScaledArrow(c, p, cx, cy, type, scale, label, Color.WHITE);
    }

    private void drawScaledArrow(Canvas c, Paint p, float cx, float cy, int type,
                                 float scale, String label, int color) {
        int save = c.save();
        c.scale(scale, scale, cx, cy);
        drawAtcArrow(c, p, cx, cy, type, label, color);
        c.restoreToCount(save);
    }

    /** EON drawCarrotTurnArrow() 의 도형을 그대로 옮긴 것(기준 s=22px). */
    private void drawAtcArrow(Canvas c, Paint p, float cx, float cy, int type, String label) {
        drawAtcArrow(c, p, cx, cy, type, label, Color.WHITE);
    }

    private void drawAtcArrow(Canvas c, Paint p, float cx, float cy, int type, String label,
                              int color) {
        int dir = turnDirection(type, label);
        float s = 22f;
        p.setShader(null);
        p.setStrokeWidth(6f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);

        if (dir == TURN_ARRIVE) {
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx, cy, s * 0.45f, p);
            p.setStyle(Paint.Style.STROKE);
            c.drawCircle(cx, cy, s * 0.85f, p);
            p.setStyle(Paint.Style.FILL);
            return;
        }

        p.setStyle(Paint.Style.STROKE);
        scratchPath.rewind();
        if (dir == TURN_STRAIGHT_LEFT || dir == TURN_STRAIGHT_RIGHT || dir == TURN_LEFT_RIGHT) {
            boolean drawStraight = dir != TURN_LEFT_RIGHT;
            boolean drawLeft = dir == TURN_STRAIGHT_LEFT || dir == TURN_LEFT_RIGHT;
            boolean drawRight = dir == TURN_STRAIGHT_RIGHT || dir == TURN_LEFT_RIGHT;
            if (drawStraight) {
                scratchPath.moveTo(cx, cy + s);
                scratchPath.lineTo(cx, cy - s);
                scratchPath.moveTo(cx - s * 0.35f, cy - s * 0.6f);
                scratchPath.lineTo(cx, cy - s);
                scratchPath.lineTo(cx + s * 0.35f, cy - s * 0.6f);
            }
            if (drawLeft) {
                scratchPath.moveTo(cx, cy + s * 0.25f);
                scratchPath.lineTo(cx, cy - s * 0.15f);
                scratchPath.lineTo(cx - s, cy - s * 0.15f);
                scratchPath.moveTo(cx - s * 0.55f, cy - s * 0.5f);
                scratchPath.lineTo(cx - s, cy - s * 0.15f);
                scratchPath.lineTo(cx - s * 0.55f, cy + s * 0.2f);
            }
            if (drawRight) {
                scratchPath.moveTo(cx, cy + s * 0.25f);
                scratchPath.lineTo(cx, cy - s * 0.15f);
                scratchPath.lineTo(cx + s, cy - s * 0.15f);
                scratchPath.moveTo(cx + s * 0.55f, cy - s * 0.5f);
                scratchPath.lineTo(cx + s, cy - s * 0.15f);
                scratchPath.lineTo(cx + s * 0.55f, cy + s * 0.2f);
            }
        } else if (dir == TURN_UTURN) {
            scratchPath.moveTo(cx + s * 0.55f, cy + s);
            scratchPath.lineTo(cx + s * 0.55f, cy - s * 0.25f);
            scratchPath.cubicTo(cx + s * 0.55f, cy - s, cx - s * 0.65f, cy - s,
                    cx - s * 0.65f, cy - s * 0.2f);
            scratchPath.moveTo(cx - s, cy - s * 0.35f);
            scratchPath.lineTo(cx - s * 0.65f, cy + s * 0.05f);
            scratchPath.lineTo(cx - s * 0.3f, cy - s * 0.35f);
        } else {
            float dx = 0f;
            if (dir == TURN_LEFT) dx = -s;
            else if (dir == TURN_RIGHT) dx = s;
            else if (dir == TURN_SLIGHT_LEFT) dx = -s * 0.7f;
            else if (dir == TURN_SLIGHT_RIGHT) dx = s * 0.7f;

            float tipX;
            float tipY;
            scratchPath.moveTo(cx, cy + s);
            if (dir == TURN_LEFT || dir == TURN_RIGHT) {
                scratchPath.lineTo(cx, cy - s * 0.2f);
                scratchPath.lineTo(cx + dx, cy - s * 0.2f);
                tipX = cx + dx;
                tipY = cy - s * 0.2f;
            } else {
                scratchPath.lineTo(cx + dx, cy - s);
                tipX = cx + dx;
                tipY = cy - s;
            }
            float side = dx < 0f ? 1f : (dx > 0f ? -1f : 0f);
            if (dx == 0f) {
                scratchPath.moveTo(tipX - s * 0.35f, tipY + s * 0.4f);
                scratchPath.lineTo(tipX, tipY);
                scratchPath.lineTo(tipX + s * 0.35f, tipY + s * 0.4f);
            } else {
                scratchPath.moveTo(tipX + side * s * 0.05f, tipY + s * 0.45f);
                scratchPath.lineTo(tipX, tipY);
                scratchPath.lineTo(tipX + side * s * 0.45f, tipY + s * 0.05f);
            }
        }
        c.drawPath(scratchPath, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawCard(Canvas c, Paint p, RectF box) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(cardBg());
        c.drawRoundRect(box, 9f, 9f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(cardEdge());
        c.drawRoundRect(box, 9f, 9f, p);
    }




    private String distanceText(int meters) {
        return meters >= 1000
                ? String.format(Locale.US, "%.1f km", meters / 1000f)
                : meters + " m";
    }

    // ── 우측 패널 ─────────────────────────────────────────────────────────

    private String systemValue(JSONObject system, String key, String unit) {
        if (system == null || system.isNull(key)) {
            return "--";
        }
        double value = system.optDouble(key, Double.NaN);
        return (Double.isNaN(value) || Double.isInfinite(value))
                ? "--" : String.format(Locale.US, "%.0f%s", value, unit);
    }

    /** 폭 192px 패널이라 라벨을 위, 값을 아래로 쌓는다. */
    private void drawSystemMetric(Canvas c, Paint p, float top, String label, String value) {
        float bottom = top + 84f;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(16, 23, 32));
        scratchRect.set(1734f, top, 1914f, bottom);
        c.drawRoundRect(scratchRect, 9f, 9f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(Color.rgb(55, 68, 80));
        c.drawRoundRect(scratchRect, 9f, 9f, p);
        text(c, p, label, 1824f, top + 26f, 15f, Color.rgb(145, 158, 168), Paint.Align.CENTER);
        text(c, p, value, 1824f, top + 66f, 30f, Color.rgb(235, 240, 245), Paint.Align.CENTER);
    }

    private void drawSystem(Canvas c, Paint p, JSONObject s) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(7, 12, 18));
        c.drawRect(SYSTEM_LEFT, 0f, SYSTEM_RIGHT, HEIGHT, p);
        text(c, p, "SYSTEM", 1824f, 26f, 17f, Color.rgb(235, 240, 245), Paint.Align.CENTER);

        JSONObject system = s.optJSONObject("system");
        if (system == null) {
            system = s;
        }
        drawSystemMetric(c, p, 42f, "CPU", systemValue(system, "cpu", "%"));
        drawSystemMetric(c, p, 132f, "TEMP", systemValue(system, "temp", "°C"));
        drawSystemMetric(c, p, 222f, "ENGINE", systemValue(system, "engineTemp", "°C"));
        drawSystemMetric(c, p, 312f, "COOLANT", systemValue(system, "coolantTemp", "°C"));

        double accel = s.optDouble("accel", Double.NaN);
        if (Double.isFinite(accel)) {
            double planAccel = s.optDouble("planAccel", Double.NaN);
            String label = Double.isFinite(planAccel) ? "SCC / PLAN" : "SCC ACCEL";
            String value = Double.isFinite(planAccel)
                    ? String.format(Locale.US, "%+.2f / %+.2f", accel, planAccel)
                    : String.format(Locale.US, "%+.2f", accel);
            text(c, p, label, 1824f, 424f, 13f, Color.rgb(120, 132, 142), Paint.Align.CENTER);
            text(c, p, value, 1824f, 448f, Double.isFinite(planAccel) ? 17f : 20f,
                    Color.rgb(173, 184, 192), Paint.Align.CENTER);
        }
    }

    /** 출력모드 2 — 폭 192px 자리에 들어가는 실시간 디버그. */
    private void drawSystemDebug(Canvas c, Paint p, JSONObject s) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(7, 12, 18));
        c.drawRect(SYSTEM_LEFT, 0f, SYSTEM_RIGHT, HEIGHT, p);
        text(c, p, "DEBUG", 1824f, 26f, 17f, Color.rgb(255, 190, 120), Paint.Align.CENTER);

        JSONObject sys = s.optJSONObject("system");
        if (sys == null) {
            sys = s;
        }
        JSONObject lead = s.optJSONObject("lead");
        String leadText = lead == null ? "--" : String.format(Locale.US, "%.0fm", lead.optDouble("d", 0d));
        String relText = lead == null ? "--" : String.format(Locale.US, "%+.0f", lead.optDouble("v", 0d));

        String[][] rows = {
                {"CPU", String.format(Locale.US, "%.0f%%", sys.optDouble("cpu", 0d))},
                {"TEMP", String.format(Locale.US, "%.0f°C", sys.optDouble("temp", 0d))},
                {"SPEED", Integer.toString(s.optInt("speed", 0))},
                {"SET", Integer.toString(s.optInt("set", 0))},
                {"GAP", Integer.toString(s.optInt("gap", 0))},
                {"LEAD", leadText},
                {"REL", relText},
                {"FPS", String.format(Locale.US, "%.1f", measuredFps)},
                {"JPEG", String.format(Locale.US, "%.0fK", lastJpegBytes / 1024.0f)},
        };
        // NOO 차선변경 진단은 주행패널의 회전화살표 위로 옮겼다(drawNooTurn).
        // 9 rows: 38 + 8*42 + 38 = 412 < HEIGHT(462).
        float top = 38f;
        for (String[] row : rows) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.rgb(16, 23, 32));
            scratchRect.set(1734f, top, 1914f, top + 38f);
            c.drawRoundRect(scratchRect, 6f, 6f, p);
            text(c, p, row[0], 1744f, top + 26f, 14f, Color.rgb(140, 152, 162), Paint.Align.LEFT);
            text(c, p, row[1], 1904f, top + 27f, 19f, Color.rgb(235, 240, 245), Paint.Align.RIGHT);
            top += 42f;
        }
    }

    /** 출력모드 3 — S9(폰) 자신의 상태와 USB 경로 진단. */
    private void drawS9Remote(Canvas c, Paint p) {
        long statsNow = SystemClock.elapsedRealtime();
        float s9TempC = freshStat(this.s9TempC, s9TempSampleElapsed, statsNow);
        float s9CpuPercent = freshStat(this.s9CpuPercent, s9CpuSampleElapsed, statsNow);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(7, 12, 18));
        c.drawRect(SYSTEM_LEFT, 0f, SYSTEM_RIGHT, HEIGHT, p);
        text(c, p, lang(PHONE_NAME + " 리모트", PHONE_NAME + " REMOTE"), 1824f, 26f, 17f,
                Color.rgb(140, 210, 255), Paint.Align.CENTER);

        long now = SystemClock.elapsedRealtime();
        long silence = display == null ? -1L : display.silenceMs();
        long linkAge = lastReconnectElapsed == 0L ? -1L : now - lastReconnectElapsed;
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / 1048576L;

        String[][] rows = {
                {"SoC", s9TempC < 0f ? "--" : String.format(Locale.US, "%.0f°C", s9TempC)},
                {"CPU", s9CpuPercent < 0f ? "--" : String.format(Locale.US, "%.0f%%", s9CpuPercent)},
                {"MEM", usedMb + "M"},
                {"USB ERR", Integer.toString(usbErrorStreak)},
                {"PANEL", silence < 0L ? "--" : String.format(Locale.US, "%.0fs", silence / 1000f)},
                {"LINK", linkAge < 0L ? "--" : durationText(linkAge)},
        };
        float top = 46f;
        for (String[] row : rows) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.rgb(16, 23, 32));
            scratchRect.set(1734f, top, 1914f, top + 54f);
            c.drawRoundRect(scratchRect, 8f, 8f, p);
            text(c, p, row[0], 1824f, top + 20f, 13f, Color.rgb(140, 152, 162), Paint.Align.CENTER);
            text(c, p, row[1], 1824f, top + 45f, 24f, Color.rgb(235, 240, 245), Paint.Align.CENTER);
            top += 60f;
        }
        text(c, p, lang("USB 오류 누적 / 패널 무응답", "USB ERRORS / PANEL SILENCE"),
                1824f, 424f, 10f, Color.rgb(110, 122, 132), Paint.Align.CENTER);
        text(c, p, lang("LINK = 마지막 재연결 경과", "LINK = SINCE RECONNECT"),
                1824f, 442f, 10f, Color.rgb(110, 122, 132), Paint.Align.CENTER);
    }

    private String durationText(long ms) {
        long sec = ms / 1000L;
        if (sec < 100L) {
            return sec + "s";
        }
        if (sec < 6000L) {
            return (sec / 60L) + "m";
        }
        return (sec / 3600L) + "h";
    }

    // ── S9 자체 상태 샘플러 ───────────────────────────────────────────
    //
    // 안드로이드 12+ 는 일반 앱의 /proc/stat, /sys/class/thermal 접근을
    // 막는다(hidepid + SELinux). 직접 읽기를 먼저 시도하고, 막히면 su 로
    // 넘어간다. 폰이 루팅돼 있지 않으면 그대로 "--" 로 남는다.
    //
    // 프로세스를 띄우는 일이라 렌더 스레드가 아니라 전용 스레드에서
    // 3초마다 돌린다.

    private static final long STATS_PERIOD_MS = 3000L;
    /** HUD 에 보이는 휴대폰 이름(S20 / S9). */
    static final String PHONE_NAME = PhoneName.of(Build.MODEL);

    /** 진단 로그를 EON(7714/trace)으로 올린다. 평소 1분, USB 기록이 생기면 10초 간격. */
    private void logUploadLoop() {
        HudLogUploader uploader = new HudLogUploader(getFilesDir());
        long lastUpload = 0L;
        while (running.get()) {
            if ("--".equals(lastEonAddress)) {   // EON 주소를 받기 전에는 올릴 곳이 없다
                SystemClock.sleep(2000L);
                continue;
            }
            long now = SystemClock.elapsedRealtime();
            boolean urgent = HudDiagnostics.lastUsbEventElapsed() > lastUpload
                    && now - lastUpload >= HudLogUploader.URGENT_MS;
            if (lastUpload == 0L || urgent || now - lastUpload >= HudLogUploader.PERIOD_MS) {
                lastUpload = now;
                uploader.uploadChanged(lastEonAddress);
            }
            SystemClock.sleep(2000L);
        }
    }

    private void statsLoop() {
        while (running.get()) {
            try {
                sampleS9Stats();
            } catch (Exception ignored) {
                applyThermal(null);
                applyCpu(null);
            }
            if (SystemClock.elapsedRealtime() - lastTempLogElapsed >= TEMP_LOG_PERIOD_MS) {
                logTemperature("periodic");
            }
            SystemClock.sleep(STATS_PERIOD_MS);
        }
    }

    /**
     * 휴대폰 온도 기록(무선 미러링 끊김이 열 때문인지 보려고). statsLoop 가 3초마다 이미 읽는
     * 온도 존 값을 1분마다, 그리고 미러링이 붙거나 끊길 때 hud-session.log 에 한 줄 남긴다.
     * 새로 읽지 않으므로 추가 부하는 1분에 한 줄 쓰기뿐이다.
     */
    private static final long TEMP_LOG_PERIOD_MS = 60_000L;
    private static final java.util.regex.Pattern TEMP_LOG_ZONES = java.util.regex.Pattern.compile(
            "skin|xo|quiet|sdm|wlan|wifi|cnss|modem|mdm|pa[-_]|battery|gpu|conn|usb|charg");
    private volatile String lastThermalDump;
    private volatile long lastTempLogElapsed;

    private void logTemperature(String reason) {
        lastTempLogElapsed = SystemClock.elapsedRealtime();
        String dump = lastThermalDump;
        StringBuilder out = new StringBuilder("temp reason=").append(reason);
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                // 0 없음, 1 약함, 2 보통, 3 심함, 4 위험, 5 비상, 6 종료 직전(시스템 열 제한 단계)
                if (pm != null) out.append(" status=").append(pm.getCurrentThermalStatus());
            } catch (Exception ignored) { }
        }
        if (dump == null) {
            HudDiagnostics.log(out.append(" zones=none").toString());
            return;
        }
        float cpu = -1f;
        float hottest = -1f;
        String hottestType = "";
        java.util.List<String> picked = new java.util.ArrayList<>();
        for (String line : dump.split("\n")) {
            int sep = line.lastIndexOf(':');
            if (sep < 0) continue;
            float value;
            try {
                value = Float.parseFloat(line.substring(sep + 1).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (value > 1000f) value /= 1000f;
            if (!Float.isFinite(value) || value <= 0f || value >= 150f) continue;
            String type = line.substring(0, sep).trim();
            String lower = type.toLowerCase(Locale.US);
            if (lower.contains("cpu") || lower.contains("big") || lower.contains("soc")
                    || lower.contains("apollo") || lower.contains("atlas")) {
                cpu = Math.max(cpu, value);
            }
            if (value > hottest) {
                hottest = value;
                hottestType = type;
            }
            if (picked.size() < 12 && TEMP_LOG_ZONES.matcher(lower).find()) {
                picked.add(type + "=" + String.format(Locale.US, "%.1f", value));
            }
        }
        out.append(" cpu=").append(String.format(Locale.US, "%.1f", cpu));
        out.append(" max=").append(String.format(Locale.US, "%.1f", hottest)).append('(').append(hottestType).append(')');
        if (!picked.isEmpty()) out.append(" | ").append(android.text.TextUtils.join(" ", picked));
        HudDiagnostics.log(out.toString());
    }

    private void sampleS9Stats() {
        String thermal = readThermalDump();
        String stat = readProcStat();
        long now = SystemClock.elapsedRealtime();
        // S20: 온도는 직접 읽히고 /proc/stat 만 막힌다. 그때 온도 존(80여 개)을 su 로 하나씩
        // 다 읽으면 2초 제한에 걸려 마지막 CPU 줄까지 못 가 CPU 가 "--" 였다. CPU 만 따로 읽는다.
        if (thermal != null && stat == null && now >= nextSuStatsRetryElapsed) {
            String line = shellRead("head -1 /proc/stat");
            if (line != null && line.trim().startsWith("cpu ")) {
                stat = line.trim();
            } else {
                nextSuStatsRetryElapsed = now + 30000L;
            }
        }
        if ((thermal == null || stat == null) && now >= nextSuStatsRetryElapsed) {
            String dump = shellRead(
                    "for z in /sys/class/thermal/thermal_zone*; do "
                            + "echo \"T:$(cat $z/type 2>/dev/null):$(cat $z/temp 2>/dev/null)\"; done; "
                            + "echo \"S:$(head -1 /proc/stat)\"");
            if (dump == null) {
                // 패키지 교체/부팅 직후에는 Magisk 서비스가 늦게 준비될 수 있다.
                // 한 번 실패했다고 영구 차단하지 말고 낮은 빈도로 계속 복구한다.
                nextSuStatsRetryElapsed = now + 30000L;
            } else {
                StringBuilder zones = new StringBuilder();
                for (String line : dump.split("\n")) {
                    if (line.startsWith("T:")) {
                        zones.append(line.substring(2)).append('\n');
                    } else if (line.startsWith("S:") && stat == null) {
                        stat = line.substring(2);
                    }
                }
                if (thermal == null && zones.length() > 0) {
                    thermal = zones.toString();
                }
                nextSuStatsRetryElapsed = thermal == null || stat == null ? now + 30000L : 0L;
            }
        }
        applyThermal(thermal);
        applyCpu(stat);
    }

    /** 권한이 있으면 직접 읽는다. "type:temp" 줄들을 돌려준다. */
    private String readThermalDump() {
        java.io.File base = new java.io.File("/sys/class/thermal");
        java.io.File[] zones = base.listFiles();
        if (zones == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (java.io.File zone : zones) {
            if (!zone.getName().startsWith("thermal_zone")) {
                continue;
            }
            String type = readFirstLine(new java.io.File(zone, "type"));
            String temp = readFirstLine(new java.io.File(zone, "temp"));
            if (temp != null) {
                sb.append(type == null ? "" : type).append(':').append(temp).append('\n');
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private String readProcStat() {
        String line = readFirstLine(new java.io.File("/proc/stat"));
        return (line != null && line.startsWith("cpu ")) ? line : null;
    }

    /** cpu/big/soc 존을 우선하고, 없으면 가장 높은 온도를 쓴다. */
    private void applyThermal(String dump) {
        lastThermalDump = dump;
        s9TempC = -1f;
        s9TempSampleElapsed = 0L;
        if (dump == null) {
            return;
        }
        float best = -1f;
        float hottest = -1f;
        for (String line : dump.split("\n")) {
            int sep = line.lastIndexOf(':');
            if (sep < 0) {
                continue;
            }
            float value;
            try {
                value = Float.parseFloat(line.substring(sep + 1).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (value > 1000f) {
                value /= 1000f;
            }
            if (!Float.isFinite(value) || value <= 0f || value >= 150f) {
                continue;
            }
            String type = line.substring(0, sep).toLowerCase(Locale.US);
            if (type.contains("cpu") || type.contains("big") || type.contains("soc")
                    || type.contains("apollo") || type.contains("atlas")) {
                best = Math.max(best, value);
            }
            hottest = Math.max(hottest, value);
        }
        s9TempC = best > 0f ? best : hottest;
        if (s9TempC > 0f) s9TempSampleElapsed = SystemClock.elapsedRealtime();
    }

    private void applyCpu(String line) {
        long now = SystemClock.elapsedRealtime();
        if (now < cpuLastSampleElapsed || now - cpuLastSampleElapsed >= 9000L) {
            cpuLastTotal = cpuLastIdle = 0L;
        }
        cpuLastSampleElapsed = now;
        s9CpuPercent = -1f;
        s9CpuSampleElapsed = 0L;
        if (line == null) {
            cpuLastTotal = cpuLastIdle = 0L;
            return;
        }
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 9 || !"cpu".equals(parts[0])) {
            cpuLastTotal = cpuLastIdle = 0L;
            return;
        }
        long total = 0L;
        long idle = 0L;
        try {
            for (int i = 1; i < parts.length && i <= 8; i++) {
                long v = Long.parseLong(parts[i]);
                if (v < 0L) throw new NumberFormatException("negative CPU counter");
                total = Math.addExact(total, v);
                if (i == 4 || i == 5) {
                    idle += v;
                }
            }
        } catch (NumberFormatException | ArithmeticException e) {
            cpuLastTotal = cpuLastIdle = 0L;
            return;
        }
        if (cpuLastTotal > 0L && total > cpuLastTotal) {
            long dt = total - cpuLastTotal;
            long di = idle - cpuLastIdle;
            if (di >= 0L && di <= dt) {
                s9CpuPercent = (dt - di) * 100f / dt;
                s9CpuSampleElapsed = SystemClock.elapsedRealtime();
            }
        }
        cpuLastTotal = total;
        cpuLastIdle = idle;
    }

    private static String shellRead(String command) {
        try {
            // Inner timeout also terminates the root shell's children; outer
            // deadline covers su authorization waits and incomplete stdout.
            String bounded = "timeout 2 sh -c '" + command.replace("'", "'\\''") + "'";
            Process proc = new ProcessBuilder("su", "-c", bounded).redirectErrorStream(true).start();
            return BoundedProcessRead.read(proc, 2500L);
        } catch (Exception e) {
            return null;
        }
    }

    private static String readFirstLine(java.io.File file) {
        java.io.BufferedReader reader = null;
        try {
            reader = new java.io.BufferedReader(new java.io.FileReader(file), 256);
            return reader.readLine();
        } catch (Exception e) {
            return null;
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private String lang(String ko, String en) {
        return configuredLanguage == 1 ? en : ko;
    }

    private boolean darkTheme() {
        if (configuredTheme == 1) {
            return true;
        }
        if (configuredTheme == 2) {
            return false;
        }
        int mapTheme = mapThemePolicy.current(SystemClock.elapsedRealtime());
        if (mapTheme != MapThemePolicy.UNKNOWN) {
            return mapTheme == MapThemePolicy.NIGHT;
        }
        // Fixed 19:00-07:00 was an hour off in summer and winter; follow the sun.
        return SunTimes.isNight(System.currentTimeMillis());
    }

    // Called under assetLock, before any HUD tint/overlay is applied.
    // Only inspect fresh frames, at most twice a second (192 pixel reads).
    private void updateMapTheme(Bitmap map, long now) {
        if (map == null || map.isRecycled() || lastMapAcceptedElapsed == 0L
                || lastMapAcceptedElapsed == lastThemeMapElapsed
                || now - lastThemeSampleElapsed < 500L) return;
        lastThemeMapElapsed = lastMapAcceptedElapsed;
        lastThemeSampleElapsed = now;
        int width = map.getWidth(), height = map.getHeight();
        if (width < 16 || height < 12) return;
        int index = 0;
        // Avoid the usual guidance banner at the top and ETA at the bottom.
        for (int row = 0; row < 12; row++) {
            int y = Math.min(height - 1, (int) (height * (0.22f + (row + 0.5f) * 0.66f / 12f)));
            for (int col = 0; col < 16; col++) {
                int x = Math.min(width - 1, (int) (width * (col + 0.5f) / 16f));
                mapThemePixels[index++] = map.getPixel(x, y);
            }
        }
        mapThemePolicy.observe(MapThemePolicy.classify(mapThemePixels), now,
                !SunTimes.isNight(System.currentTimeMillis()));
    }

    private void applyThemeOverlay(Canvas c, Paint p) {
        if (!darkTheme()) {
            return;
        }
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(28, 0, 0, 0));
        c.drawRect(0f, 0f, WIDTH, HEIGHT, p);
    }

    private void updateTrip(JSONObject s, long now) {
        if (tripStartElapsed == 0L) {
            tripStartElapsed = now;
            tripLastElapsed = now;
            return;
        }
        long dt = Math.max(0L, Math.min(2000L, now - tripLastElapsed));
        tripLastElapsed = now;
        double speed = Math.max(0d, s.optDouble("speed", 0d));
        tripDistanceKm += dt * speed / 3600000d;
    }

    private int mapRight() {
        return configuredLayoutMode == 2 ? WIDTH : MAP_RIGHT;
    }

    private float mapCenterX() {
        // 네비모드: 게이지 칸과 오른쪽 칸 사이(지도가 가려지지 않은 가운데).
        return naviLayout ? (400f + NAVI_COL_LEFT) * 0.5f : (MAP_LEFT + mapRight()) * 0.5f;
    }

    /** 신호등의 오른쪽 끝. 네비모드는 오른쪽 칸(회전 안내) 왼쪽. */
    private float overlayRight() {
        return naviLayout ? NAVI_COL_LEFT - 12f : mapRight();
    }

    /**
     * 네비모드: 지도 칸 기준(MAP_LEFT+2, 폭 342)으로 그리는 회전 안내·분기 실사·도착정보를
     * 오른쪽 칸(NAVI_COL_LEFT, 폭 270)으로 줄여 옮긴다. anchorY 의 원래 높이가 y 로 간다.
     */
    private int beginNaviGuide(Canvas c, float y, float anchorY) {
        return beginNaviGuide(c, y, anchorY, NAVI_GUIDE_SCALE);
    }

    private int beginNaviGuide(Canvas c, float y, float anchorY, float scale) {
        return beginNaviGuide(c, NAVI_COL_LEFT, y, anchorY, scale);
    }

    private int beginNaviGuide(Canvas c, float x, float y, float anchorY, float scale) {
        int save = c.save();
        if (naviLayout) {
            c.translate(x, y);
            c.scale(scale, scale);
            c.translate(-(MAP_LEFT + 2f), -anchorY);
        }
        return save;
    }

    private void drawRightBase(Canvas c, Paint p, String title) {
        boolean dark = darkTheme();
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(dark ? Color.rgb(8, 13, 19) : Color.rgb(232, 235, 237));
        c.drawRect(MAP_LEFT, 0f, mapRight(), HEIGHT, p);
        text(c, p, title, mapCenterX(), 42f, 27f, dark ? Color.WHITE : Color.rgb(25, 30, 34), Paint.Align.CENTER);
    }

    private void drawDebugRight(Canvas c, Paint p, JSONObject s) {
        drawRightBase(c, p, lang("실시간 디버그", "LIVE DEBUG"));
        JSONObject sys = s.optJSONObject("system");
        if (sys == null) {
            sys = s;
        }
        boolean dark = darkTheme();
        int fg = dark ? Color.rgb(235, 240, 245) : Color.rgb(25, 30, 34);
        int sub = dark ? Color.rgb(160, 172, 182) : Color.rgb(90, 100, 108);

        float y = 95f;
        text(c, p, String.format(Locale.US, "CPU %.0f%%   TEMP %.0f°C",
                sys.optDouble("cpu", 0d), sys.optDouble("temp", 0d)), MAP_LEFT + 40f, y, 25f, fg, Paint.Align.LEFT);
        y += 52f;
        text(c, p, String.format(Locale.US, "SPEED %d   SET %d   GAP %d",
                s.optInt("speed", 0), s.optInt("set", 0), s.optInt("gap", 0)),
                MAP_LEFT + 40f, y, 23f, fg, Paint.Align.LEFT);
        y += 52f;
        JSONObject lead = s.optJSONObject("lead");
        if (lead != null) {
            text(c, p, String.format(Locale.US, "LEAD %.0fm  %+.0fkm/h",
                    lead.optDouble("d", 0d), lead.optDouble("v", 0d)), MAP_LEFT + 40f, y, 23f, fg, Paint.Align.LEFT);
        } else {
            text(c, p, "LEAD --", MAP_LEFT + 40f, y, 23f, sub, Paint.Align.LEFT);
        }
        y += 52f;
        text(c, p, String.format(Locale.US, "FPS %d   MAP %dfps   JPEG %d",
                configuredFps, Math.max(2, Math.min(5, s.optInt("hudMapFps", 5))), jpegQuality),
                MAP_LEFT + 40f, y, 22f, fg, Paint.Align.LEFT);
        y += 52f;
        text(c, p, lang(PHONE_NAME + " 렌더링 / USB 출력", PHONE_NAME + " RENDER / USB OUTPUT"),
                MAP_LEFT + 40f, y, 20f, sub, Paint.Align.LEFT);
    }

    private void drawTripRight(Canvas c, Paint p, JSONObject s) {
        drawRightBase(c, p, lang("주행 리포트", "TRIP REPORT"));
        long elapsed = tripStartElapsed != 0L ? SystemClock.elapsedRealtime() - tripStartElapsed : 0L;
        double hours = elapsed / 3600000d;
        double avg = hours > 1.0e-4d ? tripDistanceKm / hours : 0d;
        boolean dark = darkTheme();
        int fg = dark ? Color.rgb(235, 240, 245) : Color.rgb(25, 30, 34);
        int sub = dark ? Color.rgb(160, 172, 182) : Color.rgb(90, 100, 108);

        text(c, p, String.format(Locale.US, "%.1f km", tripDistanceKm), mapCenterX(), 145f, 54f, fg, Paint.Align.CENTER);
        text(c, p, lang("주행거리", "DISTANCE"), mapCenterX(), 178f, 18f, sub, Paint.Align.CENTER);
        text(c, p, String.format(Locale.US, "%02d:%02d", elapsed / 3600000L, (elapsed / 60000L) % 60L),
                mapCenterX(), 255f, 48f, fg, Paint.Align.CENTER);
        text(c, p, lang("주행시간", "DRIVE TIME"), mapCenterX(), 286f, 18f, sub, Paint.Align.CENTER);
        text(c, p, String.format(Locale.US, "AVG %.0f km/h", avg), mapCenterX(), 363f, 35f, fg, Paint.Align.CENTER);
    }

    // 야간 테마 지도 마스크 알파(0~155). 지도 자체가 야간 지도(네이버 등)로
    // 판정되면 이미 어두우므로 약하게, 밤에 주간 지도가 들어오는 경우(티맵·
    // 시간 기준·테마 고정)는 155. 목표가 바뀌면 약 1초에 걸쳐 따라간다.
    private int nightMapMaskAlpha() {
        long maskNow = SystemClock.elapsedRealtime();
        float maskTarget = 0f;
        if (frameDark) {
            maskTarget = mapThemePolicy.current(maskNow) == MapThemePolicy.NIGHT
                    ? NIGHT_MAP_MASK_ALPHA : DAY_MAP_MASK_ALPHA;
        }
        if (mapMaskElapsed == 0L || maskNow - mapMaskElapsed > 2000L) {
            mapMaskAlphaNow = maskTarget;
        } else {
            float maxStep = MAP_MASK_FADE_PER_SEC * (maskNow - mapMaskElapsed) / 1000f;
            float diff = maskTarget - mapMaskAlphaNow;
            mapMaskAlphaNow += Math.max(-maxStep, Math.min(maxStep, diff));
        }
        mapMaskElapsed = maskNow;
        return Math.round(mapMaskAlphaNow);
    }

    private void drawMap(Canvas c, Paint p, JSONObject s, Bitmap map, Bitmap tbtCurrent,
                         Bitmap tbtNext, Bitmap lane, Bitmap trafficSignal) {
        drawMapImage(c, p, s, map);
        drawMapOverlays(c, p, s, lane, trafficSignal);
    }

    /**
     * 지도 그림을 칸에 맞춘다. 주행모드는 예전처럼 칸에 그대로, 네비모드는 0~1536 칸을
     * 비율을 지켜 꽉 채운다(넘치는 쪽은 가운데 기준으로 잘라냄). 휴대폰이 네비모드에서
     * 가로로 넓게 보내면 거의 자르지 않고, 예전 760x720 이 오면 위아래를 자른다.
     */
    private Rect mapSource(Bitmap map) {
        if (!naviLayout) {
            return null;
        }
        int bw = map.getWidth(), bh = map.getHeight();
        float dest = NAVI_MAP_RIGHT / (float) HEIGHT;
        if (bw <= 0 || bh <= 0) {
            return null;
        }
        if (bw / (float) bh < dest) {
            int h = Math.max(1, Math.round(bw / dest));
            int top = (bh - h) / 2;
            mapSourceRect.set(0, top, bw, top + h);
        } else {
            int w = Math.max(1, Math.round(bh * dest));
            int left = (bw - w) / 2;
            mapSourceRect.set(left, 0, left + w, bh);
        }
        return mapSourceRect;
    }

    private final Rect mapSourceRect = new Rect();

    // 주행/네비모드가 막 바뀌었을 때 휴대폰이 아직 이전 모드 크기의 지도를 보내면(주행 760x720 ↔
    // 네비 1080x506) 그 지도를 새 칸에 맞춰 늘려 아주 크게(또는 찌그러지게) 보였다.
    // 부팅 직후 모든 내비의 HUD 전용 지도가 늦게 준비될 수 있다. 시간이 지났다는
    // 이유로 잘못된 모양의 프레임을 확대하지 않고, 맞는 프레임이 올 때까지 기다린다.
    private static final float MAP_WIDE_MIN_ASPECT = 1.6f;

    private Bitmap mapForLayout(Bitmap map) {
        if (map == null || map.isRecycled() || map.getHeight() <= 0) {
            return map;
        }
        boolean wideFrame = map.getWidth() >= map.getHeight() * MAP_WIDE_MIN_ASPECT;
        return wideFrame == naviLayout ? map : null;
    }

    private void drawMapImage(Canvas c, Paint p, JSONObject s, Bitmap map) {
        map = mapForLayout(map);
        if (naviLayout) {
            scratchIRect.set(0, 0, NAVI_MAP_RIGHT, HEIGHT);
        } else {
            scratchIRect.set(MAP_LEFT, 0, mapRight(), HEIGHT);
        }
        final boolean mapAvailable = map != null && !map.isRecycled();
        final long fadeNow = SystemClock.elapsedRealtime();
        if (!mapAvailable) {
            mapShownSince = 0L;
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(mapEmptyColor());
            c.drawRect(scratchIRect, p);
            long fadeAge = fadeNow - fadingMapSince;
            if (fadingMap != null && !fadingMap.isRecycled() && fadeAge < MAP_FADE_MS) {
                // 이전 지도가 검게 어두워지며 사라진다.
                p.setFilterBitmap(true);
                p.setAlpha(Math.round(255f * (1f - fadeAge / (float) MAP_FADE_MS)));
                c.drawBitmap(fadingMap, mapSource(fadingMap), scratchIRect, p);
                p.setAlpha(255);
            } else {
                if (fadingMap != null) {
                    if (!fadingMap.isRecycled()) fadingMap.recycle();
                    fadingMap = null;
                }
                JSONObject l = layout(s);
                // Navi map coordinates already use the 720px frame. Applying
                // legacy driving-widget offsets added EXTRA_HEIGHT here and
                // pushed the message from the centre to the bottom.
                int waitSave = naviLayout ? c.save()
                        : beginElement(c, l, "mapWait", mapCenterX(), HEIGHT / 2f);
                float waitY = HEIGHT / 2f + (naviLayout ? 12f : 0f);
                text(c, p, lang("지도 화면 대기", "WAITING FOR MAP"), mapCenterX(), waitY, 34f,
                        Color.GRAY, Paint.Align.CENTER);
                c.restoreToCount(waitSave);
            }
        } else {
            if (fadingMap != null) {
                if (!fadingMap.isRecycled()) fadingMap.recycle();
                fadingMap = null;
            }
            if (mapShownSince == 0L) mapShownSince = fadeNow;
            long shownAge = fadeNow - mapShownSince;
            p.setFilterBitmap(true);
            int mapSave = c.save();
            if (shownAge < MAP_FADE_MS) {
                // 새 지도가 검은 화면에서 밝아지며 나타난다.
                p.setShader(null);
                p.setStyle(Paint.Style.FILL);
                p.setColor(mapEmptyColor());
                c.drawRect(scratchIRect, p);
                p.setAlpha(Math.round(255f * shownAge / (float) MAP_FADE_MS));
                c.drawBitmap(map, mapSource(map), scratchIRect, p);
                p.setAlpha(255);
            } else {
                c.drawBitmap(map, mapSource(map), scratchIRect, p);
            }
            c.restoreToCount(mapSave);
        }

        // TMAP 캡처는 앱의 주간 지도가 그대로 들어오므로 전체 HUD 야간
        // 오버레이만으로는 흰 배경이 지나치게 밝다. 야간 테마일 때 지도
        // 영역에만 짙은 남청색 마스크를 추가한다. TBT 배너는 이 다음에
        // 그리므로 안내 정보의 원래 밝기와 색상은 유지된다.
        int maskAlpha = nightMapMaskAlpha();
        if (mapAvailable && maskAlpha > 0) {
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(maskAlpha, 2, 9, 20));
            c.drawRect(scratchIRect, p);
        }
        if (naviLayout) {
            drawNaviSideFade(c, p);
        }
    }

    /**
     * 네비모드: 게이지 칸(왼쪽)과 회전 안내·팝업 칸(오른쪽) 뒤의 지도를 배경색으로 살짝
     * 덮어 연하게 한다. 가운데 쪽 경계는 부드럽게 풀어 지도와 자연스럽게 이어진다.
     */
    private final int[] naviFadeColors = new int[9];
    private final float[] naviFadePositions = new float[9];

    /** 네비모드 지도 칸 바탕색(양옆 연하게 덮는 색과 같다). */
    private int naviBaseColor() {
        return frameDark ? Color.rgb(22, 28, 36) : Color.rgb(226, 229, 231);
    }

    /**
     * 지도가 없을 때 지도 칸 바탕. 네비모드는 화면 대부분이 지도 칸이라 검정이면 양옆의 연한
     * 덮개와 섞여 가운데만 검은 상자로 보였다(2026-10-14 실차) → 계기판 바탕색으로 채운다.
     */
    private int mapEmptyColor() {
        return naviLayout ? naviBaseColor() : Color.BLACK;
    }

    private void drawNaviSideFade(Canvas c, Paint p) {
        int base = naviBaseColor();
        int rgb = base & 0x00FFFFFF;
        // 진하기가 일정하게 줄면 경계에 띠가 보인다. smoothstep 곡선(양 끝이 완만)으로
        // 넓게(NAVI_FADE_EDGE) 풀어 지도와 이어지게 한다. 경계 가운데는 칸 끝에 둔다.
        int n = naviFadeColors.length;
        for (int i = 0; i < n; i++) {
            float t = i / (float) (n - 1);
            float smooth = t * t * (3f - 2f * t);
            naviFadeColors[i] = (Math.round(NAVI_SIDE_FADE_ALPHA * (1f - smooth)) << 24) | rgb;
            naviFadePositions[i] = t;
        }
        float half = NAVI_FADE_EDGE / 2f;
        // Shader colours already contain the fade alpha. Do not multiply them
        // by the preceding night-map mask's alpha (40/155) left in Paint.
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
        float leftEnd = NAVI_LEFT_FADE_END + half;
        p.setShader(new LinearGradient(NAVI_LEFT_FADE_END - half, 0f, leftEnd, 0f,
                naviFadeColors, naviFadePositions, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, leftEnd, HEIGHT, p);
        float rightStart = NAVI_RIGHT_FADE_START - half;
        p.setShader(new LinearGradient(NAVI_RIGHT_FADE_START + half, 0f, rightStart, 0f,
                naviFadeColors, naviFadePositions, Shader.TileMode.CLAMP));
        c.drawRect(rightStart, 0f, NAVI_MAP_RIGHT, HEIGHT, p);
        // 아래쪽도 같은 곡선으로 연하게. 양옆과 겹치는 모서리는 더 연해져 비네트처럼 보인다.
        p.setShader(new LinearGradient(0f, HEIGHT, 0f, HEIGHT - NAVI_BOTTOM_FADE_H,
                naviFadeColors, naviFadePositions, Shader.TileMode.CLAMP));
        c.drawRect(0f, HEIGHT - NAVI_BOTTOM_FADE_H, NAVI_MAP_RIGHT, HEIGHT, p);
        p.setShader(null);
    }

    private void drawMapOverlays(Canvas c, Paint p, JSONObject s, Bitmap lane, Bitmap trafficSignal) {
        // Navigation JSON is independent of map capture. In particular, NAVER
        // clears map_main while its Activity changes orientation or surfaces.
        // Keep valid guidance/ETA visible on the waiting background; their
        // existing active/distance checks still hide ended navigation.
        int overlaySave = c.save();
        JSONObject l = layout(s);
        if (!naviLayout) drawNavigationGuidance(c, p, s, l);

        // 차로 정보는 도착정보 바와 같은 높이(ETA_H)로 패널 아래끝에 붙인다. 앱 그림의 투명
        // 여백을 잘라내 실제 그림이 바 높이를 채우고, 가로는 그 배율만큼 같이 늘어난다
        // (2026-10-05 요청, 세 네비 공통). 목적지 없는 안심주행에서도 폰 앱이 차로를 보여 주면
        // 그대로 띄운다(2026-10-15 요청). 폰 모듈이 차로가 사라지면 그림을 지운다.
        if (!eonStale()) {
            Bitmap laneShown = trimmedLane(lane);
            int navApp = s.optInt("hudNavApp", 1);
            if (laneShown != null && (navApp == 1 || navApp == 2 || navApp == 3)) {
                // 폰 주행 화면처럼 차 마커 바로 아래. HUD 지도에서 마커 가로 위치:
                // 티맵 가운데(50%), 네이버 약 63%, 카카오 약 78%.
                float frac = navApp == 3 ? KAKAO_MARKER_X : (navApp == 2 ? NAVER_MARKER_X : TMAP_MARKER_X);
                // 네비모드는 도착정보 바 높이의 1.5배(2026-10-14 요청: 50% 크게).
                float laneH = naviLayout ? NAVI_LANE_H : ETA_H;
                // Naver 6.12's lane strip is drawn by our module at the phone box's full height and
                // came out far bigger than the phone's own box (2026-11-22): draw it smaller.
                // 0.52 suited the drawn strip; the original crop (box + its distance) came out too small
                // (2026-11-23).
                boolean naverLabelAbove = false;
                float[] naverBox = {1f, 1f};
                if (navApp == 2) {
                    // One box height for every lane count: 0.641 (56 px), the size tuned on 2026-11-23
                    // (0.75, -10 %, -5 %). 0.368 (32 px, the phone's proportion by photo) was far too
                    // small on the HUD (2026-11-25).
                    laneH *= 0.641f;
                    // The image is the lane box plus its distance: beside the box up to 4 lanes, above it
                    // from 5. naverLaneBox says which part is the box, so the box itself always gets the
                    // same height. (2026-11-25, r663: a wrong guess here made every strip 2.4x too big.)
                    naverBox = naverLaneBox(laneShown);
                    naverLabelAbove = naverBox[0] > 0.3f && naverBox[0] < 0.85f;
                    if (naverLabelAbove) laneH /= naverBox[0];
                }
                float w = laneH * laneShown.getWidth() / (float) laneShown.getHeight();
                float halfW = Math.min(w / 2f, (mapRight() - MAP_LEFT) / 2f);
                float cx = MAP_LEFT + (mapRight() - MAP_LEFT) * frac;
                cx = Math.max(MAP_LEFT + halfW, Math.min(mapRight() - halfW, cx));
                float laneBottom = HEIGHT;
                if (naviLayout) {
                    // 네비모드: 차량 마커 바로 아래(세 앱 모두 HUD 지도 가로 가운데 768)에, 아래끝은
                    // 연료·냉각수 막대·총주행거리 줄(INFO_Y)에 맞춘다(2026-10-14 요청).
                    cx = NAVI_LANE_MARKER_CX;
                    halfW = Math.min(w / 2f, Math.min(cx - NAVI_LANE_LEFT, NAVI_COL_LEFT - 8f - cx));
                    laneBottom = NAVI_LANE_BOTTOM;
                }
                if (navApp == 2) {
                    // Naver (2026-11-25): the box, not box + distance, is centred under the car as on the
                    // phone (the +40 of 11-23 made up for the distance beside it); 40 up as tuned then.
                    // literals: the navigation render check compiles this block without class constants
                    cx = Math.min(mapRight() - halfW, cx + (0.5f - naverBox[1] / 2f) * w);
                    laneBottom -= 40f;
                }
                // 네비모드에서 beginElement 를 쓰면 기준점(x 823)이 주행패널 범위(≤952)라 주행패널
                // 보정(아래 위젯 +258px)까지 받아 화면 밖으로 밀려 안 보였다. 네비모드는 그대로 둔다.
                int save3 = beginGuideElement(c, l, "lane", cx, (float) HEIGHT);
                drawNativeOverlay(c, p, laneShown, cx - halfW, laneBottom - laneH, cx + halfW, laneBottom,
                        Paint.Align.CENTER);
                c.restoreToCount(save3);
            } else if (laneShown != null) {
                float laneLeft = naviLayout ? NAVI_LANE_LEFT : JUNCTION_LEFT + JUNCTION_W + 8f;
                float laneRight = naviLayout ? NAVI_COL_LEFT - 8f : mapRight() - 8f;
                int save3 = beginGuideElement(c, l, "lane", laneLeft, (float) HEIGHT);
                drawNativeOverlay(c, p, laneShown, laneLeft, naviLayout ? NAVI_LANE_BOTTOM - NAVI_LANE_H : ETA_TOP,
                        laneRight, naviLayout ? NAVI_LANE_BOTTOM : (float) HEIGHT, Paint.Align.LEFT);
                c.restoreToCount(save3);
            }
        }

        // The native navigation apps publish the signal lamp/countdown as a
        // separate transparent bitmap.  Render it after the night mask so red,
        // amber and green remain distinguishable.  NAVER versions which paint
        // the signal directly into map_main simply leave this asset absent.
        // 네비모드: 시계(오른쪽 끝 약 930)와 GPS 배지(NAVI_COL_LEFT) 사이 윗줄 가운데에
        // 배지 높이 정도(약 48px)로 줄여 그린다. 칸은 원래 302x192 의 0.7배.
        int signalSave = naviLayout ? c.save()
                : beginElement(c, l, "signal", overlayRight() - 169f, 164f);
        if (naviLayout) {
            drawNativeOverlay(c, p, trafficSignal, 967f, -36f, 1178f, 98f, Paint.Align.RIGHT);
        } else {
            drawNativeOverlay(c, p, trafficSignal,
                    overlayRight() - 320f, 68f, overlayRight() - 18f, 260f, Paint.Align.RIGHT);
        }
        c.restoreToCount(signalSave);

        // Always keep the selected map source visible above native map labels.
        // This sits in the user's requested top-right corner and is deliberately
        // independent of map/guidance availability during an app transition.
        drawMapSourceBadge(c, p, s);

        // The navi column has fixed anchors. Render its guidance last so map
        // assets cannot cover the turn rows or the ETA, and discard paint state
        // inherited from the driving scene and native image overlays.
        if (naviLayout) {
            p.reset();
            p.setAntiAlias(true);
            drawNavigationGuidance(c, p, s, l);
        }

        // NOO 안내는 지도 패널이 아니라 주행 패널 중앙에 그린다(drawNooTurn).
        c.restoreToCount(overlaySave);
    }

    private int beginGuideElement(Canvas c, JSONObject l, String name, float x, float y) {
        return naviLayout ? c.save() : beginElement(c, l, name, x, y);
    }

    private void drawNavigationGuidance(Canvas c, Paint p, JSONObject s, JSONObject l) {
        // 배너 위끝(0)이 곧 기준점이어야 패널 최상단에 딱 붙는다. 기준점이 71 이면
        // 배율이 1 이 아닐 때 71x(1-배율) 만큼 아래로 밀린다.
        int guideSave = beginNaviGuide(c, NAVI_TBT_TOP, 0f);
        int save = beginGuideElement(c, l, "tbt1", MAP_LEFT + 179f, 0f);
        float tbtBottom = drawTbtBanner(c, p, s.optJSONObject("navi"), MAP_LEFT + 2f, 0f);
        c.restoreToCount(save);
        // 세로 기준점(py)을 1행과 같은 71 로 맞춘다. 순정 화면에서는
        // beginElement 가 py 를 중심으로 위젯 배율을 역보정하는데, 1행(71)과
        // 2행(190)의 기준점이 119px 떨어져 있어서 배율이 1 이 아닌 순간
        // 그 차이만큼(119 x (1-배율)) 두 배너 사이가 벌어졌다.
        // 기준점을 1행과 같은 0 으로 맞춘 뒤로는 별도 보정이 필요 없다.
        // 예전 보정(-18px)이 남아 있으면 1행 아래끝을 파고들어 겹친다.
        int save2 = beginGuideElement(c, l, "tbt2", MAP_LEFT + 184f, 0f);
        if (!naviLayout) drawTbtNext(c, p, s.optJSONObject("navi"), MAP_LEFT + 2f, tbtBottom);
        c.restoreToCount(save2);
        // 분기 실사도 1행 바로 아래에 붙어야 하므로 같은 기준점을 쓴다.
        int junctionSave = beginGuideElement(c, l, "junction", MAP_LEFT + 172f, 0f);
        // 분기 실사는 1행 배너 바로 아래에서 시작해 2행(다음 회전) 배너를 덮는다.
        // 그리기 순서상 2행보다 뒤라 별도 처리 없이 위에 얹힌다.
        // 네비모드는 분기 실사를 EON 박스 자리 팝업으로 띄운다(drawNaviJunctionPopup).
        if (!naviLayout) drawJunction(c, p, tbtBottom);
        c.restoreToCount(junctionSave);
        if (naviLayout) {
            // Junction imagery occupies the same area as row 2. Keep the next
            // maneuver visible above it in the navi column.
            drawTbtNext(c, p, s.optJSONObject("navi"), MAP_LEFT + 2f, tbtBottom);
        }
        c.restoreToCount(guideSave);
        // 기준점을 패널 아래끝으로 두면 배율이 어떻든 아래끝에 붙은 채로 남는다.
        // 도착정보 바는 원래 폭이 340 이라 칸 폭(270)에 딱 맞게 따로 줄인다.
        int etaGuideSave = beginNaviGuide(c, NAVI_ETA_RIGHT - NAVI_COL_W, INFO_Y, HEIGHT,
                NAVI_COL_W / JUNCTION_W);
        int etaSave = beginGuideElement(c, l, "eta", MAP_LEFT + 172f, (float) HEIGHT);
        drawNaviEta(c, p, s);
        c.restoreToCount(etaSave);
        c.restoreToCount(etaGuideSave);

    }

    private void drawMapSourceBadge(Canvas c, Paint p, JSONObject s) {
        // 네비모드: 오른쪽 칸 맨 위(회전 안내 위). GPS 와 내비 이름을 합친 줄이 칸 폭과 같도록
        // 이름 배지 폭을 맞추고(왼쪽 끝이 회전 안내·박스·도착정보와 한 줄), 모자라면 줄을 줄인다.
        final float right = naviLayout ? NAVI_COL_RIGHT : mapRight() - 18f;
        final float top = naviLayout ? NAVI_BADGE_TOP : 12f;
        float width = 146f;
        final float height = 48f;
        int rowSave = c.save();
        if (naviLayout) {
            float gpsW = 0f;
            if (gpsSourceIcons != null && gpsSourceMonitor != null) {
                gpsW = gpsSourceIcons.width(gpsSourceMonitor.snapshot()) + 12f;
            }
            width = Math.max(100f, NAVI_COL_W - gpsW);
            float row = width + gpsW;
            if (row > NAVI_COL_W) {
                float scale = NAVI_COL_W / row;
                c.scale(scale, scale, right, top);
            }
        }
        scratchRect.set(right - width, top, right, top + height);
        GpsSourceIcons.badge(c, p, scratchRect, frameDark);
        text(c, p, NavSelectionProtocol.appLabel(s.optInt("hudNavApp", 1)),
                right - width * 0.5f, top + 34f, 25f, Color.WHITE, Paint.Align.CENTER);
        drawGpsSourceBadge(c, p, right - width - 12f, top, height);
        c.restoreToCount(rowSave);
    }

    private static final String[] WEEKDAYS = {"", "일", "월", "화", "수", "목", "금", "토"};

    /**
     * 네비모드 날씨 칸: 주행 장면 칸 위쪽 빈 곳(NAVI_DRIVE_LEFT..WIDTH, 위 0~177).
     * 읍면동(폰 내비가 준 주소), 날씨 그림·현재기온·최고/최저·체감, 미세먼지, 3일 예보.
     * 2026-10-16 요청: 지도 위 날씨 배지를 없애고 여기로 옮겼다.
     */
    private void drawNaviWeatherPanel(Canvas c, Paint p, JSONObject s) {
        feedWeather(s);
        WeatherService.Detail d = weather == null ? null : weather.detail();
        int icon = weather == null ? WeatherService.ICON_NONE : weather.icon();
        if (d == null || icon == WeatherService.ICON_NONE || eonStale()) return;
        int ink = frameDark ? Color.WHITE : Color.rgb(17, 20, 24);
        int sub = frameDark ? Color.rgb(207, 214, 222) : Color.rgb(52, 58, 64);
        float left = NAVI_DRIVE_LEFT + 16f;
        float right = WIDTH - 16f;

        String area = s.optString("wxArea", "");
        if (!area.isEmpty()) {
            text(c, p, area, left, 30f, 22f, ink, Paint.Align.LEFT);
        }
        // 날씨 그림은 칸 배경(하늘)에 맞춘 기존 색을 그대로 쓴다.
        drawWeatherIcon(c, p, left + 30f, 72f, 50f, icon, weather.isDay());
        if (Double.isFinite(d.temp)) {
            textNormal(c, p, degree(d.temp), left + 70f, 96f, 58f, ink, Paint.Align.LEFT);
        }
        if (Double.isFinite(d.max) && Double.isFinite(d.min)) {
            textNormal(c, p, degree(d.max) + "/" + degree(d.min), right, 70f, 25f, ink, Paint.Align.RIGHT);
        }
        if (Double.isFinite(d.feels)) {
            textNormal(c, p, "체감 " + degree(d.feels), right, 97f, 19f, sub, Paint.Align.RIGHT);
        }

        // 미세먼지: 등급(환경부 기준) 색 글자와 수치.
        float x = left;
        x = drawDust(c, p, "미세 ", d.pm10, pm10Grade(d.pm10), x, 127f, sub);
        if (Double.isFinite(d.pm10) && Double.isFinite(d.pm25)) {
            textNormal(c, p, " · ", x, 127f, 18f, sub, Paint.Align.LEFT);
            x += p.measureText(" · ");
        }
        drawDust(c, p, "초미세 ", d.pm25, pm25Grade(d.pm25), x, 127f, sub);

        p.setColor(frameDark ? Color.argb(70, 255, 255, 255) : Color.argb(70, 0, 0, 0));
        c.drawRect(left, 138f, right, 139.5f, p);
        float slot = (right - left) / 3f;
        for (int i = 0; i < 3; i++) {
            if (d.dayOfWeek[i] <= 0 || !Double.isFinite(d.dayMax[i]) || !Double.isFinite(d.dayMin[i])) continue;
            float cx = left + slot * (i + 0.5f);
            textNormal(c, p, WEEKDAYS[d.dayOfWeek[i]], cx - 54f, 166f, 18f, ink, Paint.Align.LEFT);
            drawWeatherIcon(c, p, cx - 24f, 159f, 18f, d.dayIcon[i], true);
            textNormal(c, p, degree(d.dayMax[i]) + "/" + degree(d.dayMin[i]), cx - 8f, 166f, 17f, ink,
                    Paint.Align.LEFT);
        }
    }

    /** 빗줄기 시작 위치(0~1)·길이·굵기 비율. 한 번만 만들어 매 프레임 떨어뜨리기만 한다. */
    private static final float[] RAIN_DROPS = rainDrops(Math.max(NAVI_RAIN_DRIVE_DROPS, NAVI_RAIN_MAP_DROPS));

    private static float[] rainDrops(int count) {
        java.util.Random rnd = new java.util.Random(11);
        float[] d = new float[count * 4];
        for (int i = 0; i < count; i++) {
            d[i * 4] = rnd.nextFloat();
            d[i * 4 + 1] = rnd.nextFloat();
            d[i * 4 + 2] = rnd.nextFloat();
            d[i * 4 + 3] = 0.8f + rnd.nextFloat() * 0.4f;
        }
        return d;
    }

    private void drawNaviRain(Canvas c, Paint p) {
        if (weather == null || eonStale()) return;
        int icon = weather.icon();
        if (icon != WeatherService.ICON_RAIN && icon != WeatherService.ICON_THUNDER) return;
        float phase = (SystemClock.uptimeMillis() % NAVI_RAIN_FALL_MS) / (float) NAVI_RAIN_FALL_MS;
        int rgb = frameDark ? Color.rgb(184, 206, 232) : Color.rgb(225, 235, 250);

        // 오른쪽 주행 칸 하늘: 살짝 어둡게 한 뒤 빗줄기.
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0f, NAVI_RAIN_DRIVE_TOP, 0f, NAVI_RAIN_DRIVE_BOTTOM,
                Color.argb(55, 60, 72, 90), Color.argb(0, 60, 72, 90), Shader.TileMode.CLAMP));
        c.drawRect(NAVI_DRIVE_LEFT, NAVI_RAIN_DRIVE_TOP, WIDTH, NAVI_RAIN_DRIVE_BOTTOM, p);
        p.setShader(null);
        drawRainDrops(c, p, NAVI_DRIVE_LEFT, WIDTH, NAVI_RAIN_DRIVE_TOP, NAVI_RAIN_DRIVE_BOTTOM,
                NAVI_RAIN_DRIVE_DROPS, phase, rgb, 170, 0.6f);
        // 지도 위쪽: 지명이 읽히도록 더 옅게.
        drawRainDrops(c, p, 0f, NAVI_MAP_RIGHT, NAVI_RAIN_MAP_TOP, NAVI_RAIN_MAP_BOTTOM,
                NAVI_RAIN_MAP_DROPS, phase, rgb, 140, 1f);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
    }

    private void drawRainDrops(Canvas c, Paint p, float left, float right, float top, float bottom,
                               int count, float phase, int rgb, int maxAlpha, float fade) {
        float h = bottom - top;
        float w = right - left + h * NAVI_RAIN_SLANT;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        int save = c.save();
        c.clipRect(left, top, right, bottom);
        for (int i = 0; i < count; i++) {
            float x0 = RAIN_DROPS[i * 4];
            float y0 = RAIN_DROPS[i * 4 + 1];
            float layer = RAIN_DROPS[i * 4 + 2];
            float speed = RAIN_DROPS[i * 4 + 3];
            float len = 14f + layer * 20f;
            // 위에서 아래로 떨어지며 바람 방향(오른쪽 → 왼쪽 아래)으로 함께 흐른다.
            float t = (y0 + phase * speed) % 1f;
            float y = top - len + t * (h + len);
            float x = left + x0 * w - t * h * NAVI_RAIN_SLANT;
            float depth = Math.max(0f, Math.min(1f, (y - top) / h));
            int a = Math.round(maxAlpha * (0.55f + 0.45f * layer) * (1f - fade * depth));
            if (a <= 0) continue;
            p.setColor(rgb);
            p.setAlpha(Math.min(255, a));
            p.setStrokeWidth(1.5f + layer * 1.5f);
            c.drawLine(x, y, x - len * NAVI_RAIN_SLANT, y + len, p);
        }
        c.restoreToCount(save);
        p.setStyle(Paint.Style.FILL);
    }

    private static String degree(double value) {
        return String.format(Locale.US, "%.0f°", value);
    }

    /** 라벨 + 색 등급 + (수치). 그린 오른쪽 끝 x 를 돌려준다. 값이 없으면 그리지 않는다. */
    private float drawDust(Canvas c, Paint p, String label, double value, int grade, float x, float y, int sub) {
        if (!Double.isFinite(value) || grade < 0) return x;
        textNormal(c, p, label, x, y, 18f, sub, Paint.Align.LEFT);
        x += p.measureText(label);
        String[] names = {"좋음", "보통", "나쁨", "매우나쁨"};
        int[] colors = frameDark
                ? new int[]{Color.rgb(79, 195, 247), Color.rgb(102, 220, 120), Color.rgb(255, 170, 40), Color.rgb(255, 82, 82)}
                : new int[]{Color.rgb(2, 119, 189), Color.rgb(46, 125, 50), Color.rgb(196, 110, 0), Color.rgb(198, 40, 40)};
        text(c, p, names[grade], x, y, 18f, colors[grade], Paint.Align.LEFT);
        x += p.measureText(names[grade]);
        String num = String.format(Locale.US, "(%.0f)", value);
        textNormal(c, p, num, x, y, 18f, sub, Paint.Align.LEFT);
        return x + p.measureText(num);
    }

    /** 환경부 예보 등급: 좋음 ~30, 보통 ~80, 나쁨 ~150, 매우나쁨. 값이 없으면 -1. */
    static int pm10Grade(double v) {
        if (!Double.isFinite(v) || v < 0) return -1;
        return v <= 30 ? 0 : v <= 80 ? 1 : v <= 150 ? 2 : 3;
    }

    /** 초미세먼지: 좋음 ~15, 보통 ~35, 나쁨 ~75, 매우나쁨. */
    static int pm25Grade(double v) {
        if (!Double.isFinite(v) || v < 0) return -1;
        return v <= 15 ? 0 : v <= 35 ? 1 : v <= 75 ? 2 : 3;
    }

    /**
     * Replace the old GPS health badge in the same top-row slot with actual
     * Android GPS source. No EON age/rate/speed, status dot or map-delay text.
     */
    private void drawGpsSourceBadge(Canvas c, Paint p, float right, float top, float height) {
        if (gpsSourceIcons == null || gpsSourceMonitor == null) return;
        GpsSourceMonitor.Reading reading = gpsSourceMonitor.snapshot();
        float leftLimit = naviLayout ? 400f : MAP_LEFT + 356f;
        if (right - leftLimit < gpsSourceIcons.width(reading)) return;
        gpsSourceIcons.draw(c, right, top, reading, frameDark);
    }

    /**
     * 티맵 분기 실사 이미지. TBT 배너 바로 아래에 폰과 같은 순서로 붙인다.
     * 파일이 사라지면(안내 종료) EON 이 빈 자산을 보내 비트맵이 null 이 되므로
     * 별도의 표시 조건이 필요 없다.
     */
    private void drawJunction(Canvas c, Paint p, float top) {
        if (junctionMode == 0) {
            return;
        }
        Bitmap image = crossroadFrame.get();
        if (image == null || image.isRecycled() || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return;
        }
        float width = JUNCTION_W;
        float height = width * image.getHeight() / (float) image.getWidth();
        if (top + height > JUNCTION_BOTTOM_MAX) {
            height = JUNCTION_BOTTOM_MAX - top;
            width = height * image.getWidth() / (float) image.getHeight();
        }
        if (width < 40f || height < 30f) {
            return;
        }
        float left = JUNCTION_LEFT;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        p.setFilterBitmap(true);
        scratchRect.set(left, top, left + width, top + height);
        c.drawBitmap(image, null, scratchRect, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(TBT_GREEN_DARK);
        c.drawRect(left, top, left + width, top + height, p);
    }

    /** 폰 티맵 하단처럼 도착시각 · 남은 분 · 남은 km 를 한 줄로. */
    private void drawNaviEta(Canvas c, Paint p, JSONObject s) {
        JSONObject navi = s.optJSONObject("navi");
        boolean active = navi != null && navi.optBoolean("active", false);
        int remainTime = navi == null ? 0 : navi.optInt("remainTime", 0);
        int navApp = s.optInt("hudNavApp", configuredNavApp);
        long arrivalWallMs = navigationEtaClock.update(
                active, remainTime, navApp, System.currentTimeMillis());
        if (junctionMode < 2) {
            return;
        }
        if (!active) {
            return;
        }
        int remainDist = navi.optInt("remainDist", 0);
        if (remainTime <= 0 && remainDist <= 0) {
            return;
        }
        float left = JUNCTION_LEFT;
        float top = ETA_TOP;
        float right = left + JUNCTION_W;
        float bottom = top + ETA_H;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(248, 249, 250));
        scratchRect.set(left, top, right, bottom);
        c.drawRoundRect(scratchRect, 8f, 8f, p);

        String eta = "--:--";
        if (arrivalWallMs > 0L) {
            eta = new SimpleDateFormat("HH:mm", Locale.KOREA)
                    .format(new Date(arrivalWallMs));
        }
        // 내비 앱들은 남은 분을 올림 표시한다. 초를 버리면 매 분 경계 전까지
        // 티맵·네이버·카카오보다 항상 1분 작게 보인다.
        String minutes = remainTime > 0 ? Integer.toString((remainTime + 59) / 60) : "--";
        String kilometres = remainDist > 0
                ? String.format(Locale.US, "%.1f", remainDist / 1000.0) : "--";
        int value = Color.rgb(20, 24, 28);
        int label = Color.rgb(82, 90, 98);
        float[] columns = {left + JUNCTION_W * 0.24f, left + JUNCTION_W * 0.55f,
                           left + JUNCTION_W * 0.80f};
        String[][] cells = {{eta, lang("도착", "ETA")},
                            {minutes, lang("분", "MIN")},
                            {kilometres, "km"}};
        for (int i = 0; i < columns.length; i++) {
            text(c, p, cells[i][0], columns[i], top + 30f, 30f, value, Paint.Align.CENTER);
            text(c, p, cells[i][1], columns[i], top + 52f, 21f, label, Paint.Align.CENTER);
        }
    }


    private Bitmap laneTrimSource;
    private Bitmap laneTrimmed;

    /** 차로 그림의 투명 여백을 잘라낸 사본(같은 그림이면 캐시). */
    private Bitmap naverBoxSource;        // render thread only
    private final float[] naverBoxResult = {1f, 1f};

    /**
     * Where the lane box sits in Naver's lane image: {box rows / image rows, box columns / image
     * columns}. The box is at the bottom left; the distance text is above it (5+ lanes: an empty band
     * of rows between them) or to its right (an empty band of columns). {1, 1} when it is all box.
     */
    private float[] naverLaneBox(Bitmap b) {
        if (b == naverBoxSource) return naverBoxResult;
        naverBoxSource = b;
        naverBoxResult[0] = naverBoxResult[1] = 1f;
        int w = b.getWidth(), h = b.getHeight();
        if (w < 8 || h < 8) return naverBoxResult;
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int boxRows = h;
        for (int y = h - 5; y >= 0; y--) {
            boolean any = false;
            for (int x = 0; x < w && !any; x++) any = (px[y * w + x] >>> 24) > 40;
            if (!any) {
                boxRows = h - 1 - y;
                break;
            }
        }
        int top = h - boxRows, boxCols = w;
        for (int x = Math.max(4, w / 8); x < w; x++) {
            boolean any = false;
            for (int y = top; y < h && !any; y++) any = (px[y * w + x] >>> 24) > 40;
            if (!any) {
                boxCols = x;
                break;
            }
        }
        naverBoxResult[0] = boxRows / (float) h;
        naverBoxResult[1] = boxCols / (float) w;
        return naverBoxResult;
    }

    private Bitmap trimmedLane(Bitmap src) {
        if (src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) {
            return null;
        }
        if (src == laneTrimSource) {
            return laneTrimmed;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((px[y * w + x] >>> 24) > 16) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        Bitmap out;
        if (maxX < 0) {
            out = null;   // 완전히 투명: 표시할 차로 없음
        } else if (minX == 0 && minY == 0 && maxX == w - 1 && maxY == h - 1) {
            out = src;
        } else {
            out = Bitmap.createBitmap(src, minX, minY, maxX - minX + 1, maxY - minY + 1);
        }
        if (laneTrimmed != null && laneTrimmed != laneTrimSource && !laneTrimmed.isRecycled()) {
            laneTrimmed.recycle();
        }
        laneTrimSource = src;
        laneTrimmed = out;
        return out;
    }

    private void drawNativeOverlay(Canvas c, Paint p, Bitmap bitmap,
                                   float left, float top, float right, float bottom, Paint.Align align) {
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return;
        }
        float boundsW = right - left;
        float boundsH = bottom - top;
        float scale = Math.min(boundsW / bitmap.getWidth(), boundsH / bitmap.getHeight());
        float w = bitmap.getWidth() * scale;
        float h = bitmap.getHeight() * scale;
        float x;
        if (align == Paint.Align.RIGHT) {
            x = right - w;
        } else if (align == Paint.Align.CENTER) {
            x = (left + right) * 0.5f - w / 2f;
        } else {
            x = left;
        }
        float y = top + (boundsH - h) / 2f;
        p.setAlpha(255);
        p.setFilterBitmap(true);
        scratchRect.set(x, y, x + w, y + h);
        c.drawBitmap(bitmap, null, scratchRect, p);
    }

    // ── 레이아웃 헬퍼 ─────────────────────────────────────────────────────

    private JSONObject layout(JSONObject s) {
        JSONObject l = s == null ? null : s.optJSONObject("layout");
        return l == null ? new JSONObject() : l;
    }

    private float lv(JSONObject l, String key, float def) {
        double v = l.optDouble(key, def);
        return Double.isFinite(v) ? (float) v : def;
    }

    private int lc(JSONObject l, String key, int def) {
        int v = l.optInt(key, -1);
        return v < 0 ? def : Color.rgb((v >> 16) & 255, (v >> 8) & 255, v & 255);
    }

    private int beginElement(Canvas c, JSONObject l, String name, float px, float py) {
        int save = c.save();
        float dx = lv(l, name + "Dx", 0f);
        float dy = lv(l, name + "Dy", 0f);
        if (px <= DRIVE_RIGHT) {
            // 주행패널 위젯: 예전 952x462 기준점을 1152x720 으로 통째로 옮긴다.
            // 크기는 그대로 두고 가로는 폭 비율만큼, 아래쪽 위젯은 늘어난 높이만큼.
            dx += px * (DRIVE_SCALE_X - 1f);
            if (py >= BOTTOM_ANCHOR_Y) dy += EXTRA_HEIGHT;
        }
        float scale = Math.max(0.5f, Math.min(2f, lv(l, name + "Scale", 1f)));
        c.translate(dx, dy);
        c.scale(scale, scale, px, py);
        return save;
    }

    private static void text(Canvas c, Paint p, String value, float x, float y,
                             float size, int color, Paint.Align align) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.create("sans", Typeface.BOLD));
        p.setTextSize(size);
        p.setTextAlign(align);
        p.setColor(color);
        c.drawText(value, x, y, p);
    }

    private static void textNormal(Canvas c, Paint p, String value, float x, float y,
                                   float size, int color, Paint.Align align) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.create("sans", Typeface.NORMAL));
        p.setTextSize(size);
        p.setTextAlign(align);
        p.setColor(color);
        c.drawText(value, x, y, p);
    }

    // ── 종료 ──────────────────────────────────────────────────────────────

    private void recycleRef(AtomicReference<Bitmap> ref) {
        Bitmap old = ref.getAndSet(null);
        if (old != null && !old.isRecycled()) {
            old.recycle();
        }
    }

    private static void interrupt(Thread thread) {
        if (thread != null) thread.interrupt();
    }

    private void stopWorkerIo() {
        DatagramSocket udp = receiverSocket;
        if (udp != null) udp.close();
        Socket tcp = assetSocket;
        if (tcp != null) {
            try {
                tcp.close();
            } catch (Exception ignored) {
            }
        }
        java.net.ServerSocket local = localMapServer;
        if (local != null) {
            try {
                local.close();
            } catch (Exception ignored) {
            }
        }
        interrupt(receiverThread);
        interrupt(mapThread);
        interrupt(localMapThread);
        interrupt(renderThread);
        interrupt(statsThread);
        interrupt(logUploadThread);
        interrupt(bootNavigationThread);
        interrupt(bootUsbThread);
        interrupt(usbRecoveryThread);
    }

    /** Wait off the Android main thread, then release objects no worker can still touch. */
    private void cleanupAfterWorkers() {
        if (display != null) display.close();
        Thread[] workers = {receiverThread, mapThread, renderThread,
                statsThread, logUploadThread, bootNavigationThread, bootUsbThread, usbRecoveryThread};
        long deadline = SystemClock.elapsedRealtime() + 15_000L;
        boolean stopped = true;
        for (Thread worker : workers) {
            if (worker == null || worker == Thread.currentThread()) continue;
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining > 0L) {
                try {
                    worker.join(remaining);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            stopped &= !worker.isAlive();
        }
        // Never recycle a bitmap underneath a late USB/renderer call. If a
        // vendor call ignored its timeout, let process GC reclaim the objects.
        if (!stopped) return;

        if (egoCar != null && !egoCar.isRecycled()) egoCar.recycle();
        if (gpsSourceIcons != null) gpsSourceIcons.close();
        egoCar = null;
        if (wheelImage != null && !wheelImage.isRecycled()) wheelImage.recycle();
        wheelImage = null;
        if (statusIcons != null && !statusIcons.isRecycled()) statusIcons.recycle();
        statusIcons = null;
        if (speedBumpImage != null && !speedBumpImage.isRecycled()) speedBumpImage.recycle();
        speedBumpImage = null;
        for (int i = 0; i < turnImages.length; i++) {
            Bitmap image = turnImages[i];
            if (image != null && !image.isRecycled()) image.recycle();
            turnImages[i] = null;
        }
        if (outFrame != null && !outFrame.isRecycled()) outFrame.recycle();
        outFrame = null;
        outCanvas = null;
        if (outFrame123 != null && !outFrame123.isRecycled()) outFrame123.recycle();
        outFrame123 = null;
        outCanvas123 = null;
        synchronized (phoneFrameLock) {
            if (phoneFrame != null && !phoneFrame.isRecycled()) phoneFrame.recycle();
            phoneFrame = null;
            phoneCanvas = null;
        }
        synchronized (assetLock) {
            recycleRef(mapFrame);
            if (headlightBitmap != null && !headlightBitmap.isRecycled()) headlightBitmap.recycle();
            headlightBitmap = null;
            if (fadingMap != null && !fadingMap.isRecycled()) fadingMap.recycle();
            fadingMap = null;
            recycleRef(tbtCurrentFrame);
            recycleRef(tbtNextFrame);
            recycleRef(tbtCompactFrame);
            recycleRef(crossroadFrame);
            recycleRef(laneFrame);
            recycleRef(trafficSignalFrame);
        }
    }

    @Override
    public void onDestroy() {
        if (naverMusic != null) naverMusic.stop();
        naverMusic = null;
        VoiceAssistant assistant = voice;
        if (assistant != null) assistant.shutdown();
        voice = null;
        if (gpsSourceMonitor != null) gpsSourceMonitor.stop();
        if (mirrorDisplays != null) mirrorDisplays.unregisterDisplayListener(mirrorDisplayListener);
        running.set(false);
        navSwitchGeneration.incrementAndGet();
        stopWorkerIo();
        workersStarted = false;
        serviceRunning = false;
        mapConnected = false;
        usbConnected = false;
        usbError = false;
        usbStatus = "서비스 중지됨";
        measuredFps = 0.0f;
        lastJpegBytes = 0;
        lastRenderElapsed = 0L;
        if (activeInstance == this) {
            activeInstance = null;
        }
        new Thread(this::cleanupAfterWorkers, "hud-worker-cleanup").start();
        if (usbReceiverRegistered) {
            try {
                unregisterReceiver(usbReceiver);
            } catch (Exception ignored) {
            }
            usbReceiverRegistered = false;
        }
        if (navForegroundReceiverRegistered) {
            try {
                unregisterReceiver(navForegroundReceiver);
            } catch (Exception ignored) {
            }
            navForegroundReceiverRegistered = false;
        }
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
