package ai.comma.tmaphud;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.Method;

/**
 * 티맵을 켜면 메인 화면에서 안심주행을 자동으로 시작한다.
 *
 * 메인 화면의 "안심주행" 버튼과 같은 함수(AppUtil.StartSafeDrive = com.skt.tmap.util.i.h(Activity),
 * 11.8.3.4061)를 부른다. 이 함수가 GPS 확인, 내비 리소스 확인, TmapNaviActivity 실행,
 * 엔진 SAFE_DRIVE 모드 전환까지 한다. 외부에서 보내는 연동 명령(EDC 204)은 차량 연동
 * 인증이 필요해서 쓸 수 없다.
 *
 * 앱 동작을 바꾸므로 확인한 버전(behaviorHooksAllowed)에서만, 앱 실행 때 한 번과 목적지
 * 경로 안내가 끝나거나 지워져 메인 화면으로 돌아올 때마다 한 번 시작한다. 메인 화면이 뜬 뒤
 * 3초가 지나고, 팝업이 없고(창 포커스 있음), 목적지 경로 안내 중이 아닐 때다. 끄려면
 * /sdcard/Android/data/com.skt.tmap.ku/files/tmap_hud_no_safedrive 파일을 만든다.
 *
 * 2026-12-01: 일주일치 기록(11-24 ~ 12-01, 실행 46번)에 시작·건너뜀·실패 줄이 하나도 없었다.
 * 전 구조는 메인 화면 onResume 마다 대기를 처음부터 다시 걸었고, 창 포커스를 약 20초만 기다린 뒤
 * 그만두었다. 엔미러처럼 폰 화면이 아닌 화면(가상 디스플레이)에 뜬 앱은 화면을 눌러 주기 전에는
 * 창 포커스를 받지 못한다(android_common NavigationForeground 참고). 그래서
 *  - 대기는 메인 화면이 앞에 있는 동안 하나의 반복으로만 돌고, onResume 이 다시 와도 처음부터
 *    세지 않으며, 시간 제한 없이 조건이 맞을 때까지 본다.
 *  - 폰 화면이 아닌 화면에서는 창 포커스가 5초 동안 없으면 포커스 없이 시작한다.
 *  - 무엇을 기다리는지 바뀔 때마다 한 줄씩 기록한다.
 */
final class TmapAutoSafeDrive {
    static final String MAIN_ACTIVITY = "com.skt.tmap.activity.TmapNewMainActivity";
    private static final String NAVI_ACTIVITY = "com.skt.tmap.activity.TmapNaviActivity";
    private static final String STARTER = "com.skt.tmap.util.i";
    // 2026-11-24: 바로 진입(0.2초)은 티맵 준비 전이라 안 떴다. 5초까지는 기다려도 된다고 해서
    // 전에 잘 되던 3초로 둔다. 그래도 안 뜨면 verify 가 다시 부른다.
    private static final long DELAY_MS = 3000;
    private static final long SETTLE_MS = 1000;          // 메인 화면이 다시 앞에 온 뒤 최소 대기
    private static final long POLL_MS = 300;
    private static final long NO_FOCUS_EXTERNAL_MS = 5000;
    private static final long VERIFY_MS = 1500;
    private static final int MAX_STARTS = 12;            // 약 20초
    private static final int MAX_RESUME_LINES = 40;      // 프로세스마다 onResume 기록 줄 수
    private static final String OFF_FILE =
            "/sdcard/Android/data/com.skt.tmap.ku/files/tmap_hud_no_safedrive";

    private final TmapBridge bridge;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::tick;
    // 아래는 모두 메인 스레드에서만 쓴다.
    private boolean armed = true;       // 이번 차례에 아직 시작하지 않았다
    private boolean offFile, polling, versionNoted;
    private Activity mainActivity;      // 지금 앞에 있는 메인 화면(없으면 null)
    private Activity lastResumed;       // 마지막으로 앞에 온 화면(물러나면 null)
    private long cycleSince;            // 이번 차례에 메인 화면이 처음 앞에 온 시각
    private long resumedAt;             // 메인 화면이 마지막으로 앞에 온 시각
    private long noFocusSince;
    private long naviResumedAt;
    private int starts, resumeLines;
    private String waitingFor = "";
    private String sourcesSeen = "";

    TmapAutoSafeDrive(TmapBridge bridge) {
        this.bridge = bridge;
    }

    /**
     * 메인 스레드. 화면이 앞에 왔다. source: 어디서 알았는지("hook" = Activity.onResume 후킹,
     * "lifecycle" = 앱의 ActivityLifecycleCallbacks). 같은 일이 두 곳에서 와도 한 번만 처리한다.
     */
    void onResumed(Activity activity, String source) {
        String name = activity.getClass().getName();
        boolean isMain = MAIN_ACTIVITY.equals(name);
        if (!sourcesSeen.contains(source)) {
            sourcesSeen += source + " ";
            TmapHudLog.line("auto safe drive: resume events arrive via " + source);
        }
        // 어느 화면이 어느 경로로 알려지는지 남긴다(b68 기록에는 메인 화면 줄이 아예 없었다).
        if (activity != lastResumed) {
            lastResumed = activity;
            if (resumeLines < MAX_RESUME_LINES) {
                resumeLines++;
                TmapHudLog.line("auto safe drive: resumed " + name + " via " + source + " display="
                        + displayId(activity) + " focus=" + activity.hasWindowFocus()
                        + " armed=" + armed + " allowed=" + TmapHudModule.behaviorHooksAllowed);
            }
        } else if (isMain && activity == mainActivity) {
            return;   // 같은 onResume 을 다른 경로로 한 번 더 들었다
        }
        if (!TmapHudModule.behaviorHooksAllowed) {
            if (isMain && !versionNoted) {
                versionNoted = true;
                TmapHudLog.line("auto safe drive off: TMAP version not verified");
            }
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (NAVI_ACTIVITY.equals(name)) {
            naviResumedAt = now;
            return;
        }
        if (!isMain) return;
        // 목적지 경로 안내가 있었고 메인 화면으로 돌아오면 다시 한 번 시작한다. (안심주행만 하다가
        // 메인으로 나온 경우는 다시 시작하지 않는다: 목적지를 찾는 중일 수 있다.)
        if (!armed && !offFile && bridge.takeRouteGuided()) {
            armed = true;
            starts = 0;
            cycleSince = 0;
            TmapHudLog.line("auto safe drive: armed again after route guidance");
        }
        mainActivity = activity;
        resumedAt = now;
        if (armed && cycleSince == 0) cycleSince = now;
        if (armed) poll(POLL_MS);
    }

    /** 메인 스레드(Activity.onPause 뒤). */
    void onPaused(Activity activity) {
        if (activity == lastResumed) lastResumed = null;
        if (activity == mainActivity) mainActivity = null;
    }

    private void poll(long delayMs) {
        if (polling) return;
        polling = true;
        main.postDelayed(tick, delayMs);
    }

    private void waiting(String what) {
        if (what.equals(waitingFor)) return;
        waitingFor = what;
        TmapHudLog.line("auto safe drive waits: " + what);
    }

    private static int displayId(Activity activity) {
        try {
            return activity.getWindowManager().getDefaultDisplay().getDisplayId();
        } catch (Throwable t) {
            return -1;
        }
    }

    private void tick() {
        polling = false;
        if (!armed) return;
        Activity activity = mainActivity;
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                // 다른 화면으로 갔다. 메인 화면이 다시 앞에 오면 onResumed 가 이어서 본다.
                mainActivity = null;
                noFocusSince = 0;
                waiting("main screen is not in front");
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (now - cycleSince < DELAY_MS || now - resumedAt < SETTLE_MS) {
                poll(POLL_MS);
                return;
            }
            if (new File(OFF_FILE).exists()) {
                armed = false;
                offFile = true;
                TmapHudLog.xposed("auto safe drive off (" + OFF_FILE + ")");
                return;
            }
            if (bridge.routeGuiding()) {
                // 목적지 경로가 아직 살아 있다(메인 화면만 잠깐 연 것일 수 있다). 지워지면 시작한다.
                waiting("destination route still active");
                poll(POLL_MS);
                return;
            }
            boolean focusless = false;
            if (activity.hasWindowFocus()) {
                noFocusSince = 0;
            } else {
                // 팝업(이전 경로 안내·공지 등)이 떠 있거나, 폰 화면이 아닌 화면이라 포커스가 없다.
                if (noFocusSince == 0) noFocusSince = now;
                int display = displayId(activity);
                if (display <= 0 || now - noFocusSince < NO_FOCUS_EXTERNAL_MS) {
                    waiting("main screen has no window focus (display " + display + ")");
                    poll(POLL_MS);
                    return;
                }
                focusless = true;
            }
            armed = false;
            waitingFor = "";
            bridge.takeRouteGuided();   // 지금까지의 경로 안내는 이번 시작에 포함
            Method start = activity.getClassLoader().loadClass(STARTER).getMethod("h", Activity.class);
            final long calledAt = SystemClock.elapsedRealtime();
            start.invoke(null, activity);
            starts++;
            TmapHudLog.xposed("auto safe drive started (try " + starts + ")"
                    + (focusless ? " without window focus on display " + displayId(activity) : ""));
            main.postDelayed(() -> verify(calledAt), VERIFY_MS);
        } catch (Throwable t) {
            armed = false;
            TmapHudLog.xposed("auto safe drive failed: " + t);
        }
    }

    /** 메인 스레드. 부른 뒤 주행 화면이 떴는지(또는 안내 데이터가 오는지) 보고, 아니면 다시 부른다. */
    private void verify(long calledAt) {
        if (naviResumedAt >= calledAt || bridge.guidanceLive()) {
            TmapHudLog.line("auto safe drive: driving screen is up");
            return;
        }
        if (starts >= MAX_STARTS) {
            TmapHudLog.xposed("auto safe drive gave up: driving screen did not open after " + starts + " tries");
            return;
        }
        armed = true;   // 메인 화면이 앞에 있으면 바로, 아니면 다음 onResume 에서 다시
        poll(0);
    }
}
