package ai.comma.tmaphud;

import android.os.SystemClock;

import ai.comma.hudcommon.ObjectDump;
import ai.comma.hudcommon.NaviNotice;
import ai.comma.hudcommon.RearCamera;
import ai.comma.hudcommon.TollScan;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 후킹으로 받은 티맵 내비 엔진 데이터를 carrot_navi_server JSON 항목으로 보낸다.
 * 값과 조건은 캐롯 패치판(CarrotNavi v11.2.3.3740 CarrotUiStateData/CarrotUtilj)과 같다.
 *
 * 출처(11.8.3.4061 디컴파일 기준, com.skt.tmap.engine.navigation 은 난독화 없음):
 *  - NavigationManager.setLastRGData(RGData): 패치판 postOpaKrRgdata 와 같은 RGData.
 *    RGData 필드는 네이티브 엔진이 이름으로 채우므로 이름이 유지된다.
 *  - TmapNavigationEngineInterface.getVertexArray(): 경로 좌표(패치판 postOpaKrvrtx).
 *  - TrafficSignalInfoRepository.onSignalInfoChanged(TrafficSignalStateInfo):
 *    방향별 신호(패치판 postOpaKrSSinf)와 저장소가 계산한 currentTrafficSignalInfo
 *    (패치판 postOpaKrSinf).
 *
 * 후킹 콜백에서는 참조만 저장하고, 문자열 만들기·전송은 전용 스레드(250ms)에서 한다.
 */
final class TmapBridge {
    private static final long TICK_MS = 250;
    // 서버 manifest: on_change_with_heartbeat, interval_ms 500.
    private static final long HEARTBEAT_MS = 500;
    private static final long ROUTE_MIN_INTERVAL_MS = 1000;
    // 이 시간 동안 RGData 가 안 오면 주행이 끝난 것으로 본다(EON STALE_TIMEOUT 3초와 같음).
    private static final long RG_STALE_MS = 3000;
    private static final int MAX_AHEAD_LANES = 4;

    private static final String[] ITEMS = {
            "vehicle", "guidance_current", "guidance_next", "lane_current", "lane_ahead", "speed",
            "traffic_signal", "route", "navigation_status",
    };

    private final TmapNaviClient client;
    private final TmapSignal signalImage;
    private final TmapImages images;
    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "tmap-hud-state");
        t.setDaemon(true);
        return t;
    });

    private volatile Runnable onLive;
    private volatile Object manager;
    private volatile Object rgData;
    private volatile long rgAt;

    private volatile boolean routeGuided;

    /** 지난번 물은 뒤로 목적지 경로 안내가 있었는지(한 번 읽으면 지워진다). */
    boolean takeRouteGuided() {
        boolean was = routeGuided;
        routeGuided = false;
        return was;
    }

    /** 목적지 경로 안내가 지금 살아 있는지(경로 있음 + 안내 데이터가 최근에 들어옴). */
    boolean routeGuiding() {
        Object nav = manager;
        return guidanceLive() && nav != null && call(nav, "getRouteResult") != null;
    }

    /** 안내(경로 안내 또는 안심주행) 데이터가 최근에 들어왔는지. */
    boolean guidanceLive() {
        return rgData != null && SystemClock.elapsedRealtime() - rgAt <= RG_STALE_MS;
    }
    private volatile Object signalInfo;
    private volatile Object signalLights;   // TrafficSignalInfo(저장소 계산 결과)
    private volatile long signalAt;
    private boolean started;

    private final Map<String, String> lastSent = new HashMap<>();
    private final Map<String, Long> lastSentAt = new HashMap<>();
    private boolean wasActive;
    private Object polylineRoute;
    private String polyline;
    private boolean loggedFirstRg, loggedFirstSignal, loggedPolyline;

    TmapBridge(TmapNaviClient client, TmapSignal signalImage, TmapImages images) {
        this.client = client;
        this.signalImage = signalImage;
        this.images = images;
    }

    synchronized void start() {
        if (started) return;
        started = true;
        poller.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
        TmapHudLog.line("state polling started");
    }

    Object navigationManager() {
        return manager;
    }

    /** 주행 데이터가 살아 있는 틱마다 부른다(지도 렌더 시작용). */
    void setOnLive(Runnable callback) {
        onLive = callback;
    }

    /** 후킹 스레드(티맵 위치 처리 스레드). 참조만 저장한다. */
    void onRGData(Object navigationManager, Object rg) {
        if (rg == null) return;
        manager = navigationManager;
        rgData = rg;
        rgAt = SystemClock.elapsedRealtime();
        if (!loggedFirstRg) {
            loggedFirstRg = true;
            TmapHudLog.xposed("first RGData: " + rg);
        }
    }

    /** 후킹 스레드(신호 저장소 단일 스레드, 원래 메서드 실행 뒤). 참조만 저장한다. */
    void onSignalInfo(Class<?> owner, Object repository, Object info) {
        signalInfo = info;
        signalLights = currentSignal(owner, repository);
        signalAt = SystemClock.elapsedRealtime();
        if (!loggedFirstSignal && info != null) {
            loggedFirstSignal = true;
            TmapHudLog.line("first traffic signal (" + owner.getName() + "): " + info);
        }
    }

    private static final String SIGNAL_INFO = "com.skt.tmap.engine.navigation.util.TrafficSignalInfo";
    private final Map<Class<?>, Field> signalFields = new HashMap<>();

    /**
     * 저장소가 계산해 둔 현재 신호(TrafficSignalInfo). 엔진 쪽은 currentTrafficSignalInfo, 앱 쪽은
     * 난독화된 정적 필드라 이름 대신 형으로 찾는다.
     */
    private Object currentSignal(Class<?> owner, Object repository) {
        Field f;
        synchronized (signalFields) {
            if (!signalFields.containsKey(owner)) {
                Field found = null;
                for (Field candidate : owner.getDeclaredFields()) {
                    if (SIGNAL_INFO.equals(candidate.getType().getName())) {
                        candidate.setAccessible(true);
                        found = candidate;
                        break;
                    }
                }
                if (found == null) TmapHudLog.line("field missing: TrafficSignalInfo in " + owner.getName());
                signalFields.put(owner, found);
            }
            f = signalFields.get(owner);
        }
        if (f == null) return null;
        try {
            return f.get(java.lang.reflect.Modifier.isStatic(f.getModifiers()) ? null : repository);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void tick() {
        if (!client.ready()) return;
        try {
            publish();
        } catch (Throwable error) {
            TmapHudLog.ex("state tick", error);
        }
        client.refreshIdleImages();
    }

    // 현재 위치 주소(시도 시군구 읍면동). 티맵 지도 엔진의 오프라인 행정구역 조회
    // VSMCoordinates.getDetailedAddressOffline(경도, 위도)를 쓴다(티맵 자체 호출부와 같은 순서).
    // EON 이 읍면동만 뽑아 HUD 날씨 칸에 쓴다. 150 m 이동 또는 30초마다 다시 조회한다.
    private String address = "";
    private double addressLat = Double.NaN, addressLon = Double.NaN;
    private long addressAt;
    private boolean addressFailed;

    private String address(Object rg, double lat, double lon) {
        if (addressFailed || (lat == 0.0 && lon == 0.0)) return address;
        long now = SystemClock.elapsedRealtime();
        if (!Double.isNaN(addressLat) && now - addressAt < 30000
                && Math.abs(lat - addressLat) * 111000.0 < 150.0
                && Math.abs(lon - addressLon) * 88000.0 < 150.0) {
            return address;
        }
        addressLat = lat;
        addressLon = lon;
        addressAt = now;
        try {
            Class<?> coords = Class.forName("com.skt.tmap.vsm.coordinates.VSMCoordinates", false,
                    rg.getClass().getClassLoader());
            Object detail = coords.getMethod("getDetailedAddressOffline", double.class, double.class)
                    .invoke(null, lon, lat);
            if (detail != null) {
                StringBuilder b = new StringBuilder();
                for (String name : new String[]{"sido", "gu", "detail"}) {
                    Object part = detail.getClass().getField(name).get(detail);
                    if (part != null && !part.toString().trim().isEmpty()) {
                        if (b.length() > 0) b.append(' ');
                        b.append(part.toString().trim());
                    }
                }
                address = b.toString();
            }
        } catch (Throwable error) {
            addressFailed = true;
            TmapHudLog.ex("address", error);
        }
        return address;
    }

    private void publish() {
        long now = SystemClock.elapsedRealtime();
        Object rg = rgData;
        Object nav = manager;
        boolean live = rg != null && now - rgAt <= RG_STALE_MS;

        if (!live) {
            if (wasActive) {
                // 주행이 끝났다: 남은 안내를 지우고 하트비트를 멈춘다.
                wasActive = false;
                for (String name : ITEMS) {
                    if ("navigation_status".equals(name)) continue;
                    sendNow(name, null);
                }
                signalImage.clear();
                images.clearAll();
                polylineRoute = null;
                polyline = null;
                TmapHudLog.line("RGData stale; guidance cleared");
            }
            send("navigation_status", TmapJson.status(false, false, false));
            return;
        }
        wasActive = true;
        Runnable liveHook = onLive;
        if (liveHook != null) liveHook.run();

        double lat = doubleField(rg, "vpPosPointLat");
        double lon = doubleField(rg, "vpPosPointLon");
        int speedKph = intField(rg, "nPosSpeed");
        String vehicle = TmapJson.vehicle(lat, lon, intField(rg, "nPosAngle"), speedKph,
                stringField(rg, "szPosRoadName"), intField(rg, "eVirtualGps") != 0, address(rg, lat, lon));
        send("vehicle", vehicle);

        // Guidance.from: 현재/다음 안내·차로·앞 차로가 모두 없으면 안내 없음.
        Object currentPoint = field(rg, "stGuidePoint");
        logTbtFields(currentPoint);
        String current = TollScan.withFee(guidePoint(currentPoint), tollFee(rg, currentPoint));
        if (isTollgate(currentPoint)) current = TollScan.withFlag(current);
        String next = guidePoint(field(rg, "stGuidePointNext"));
        String lane = TmapJson.lane(intField(rg, "nLaneCount"), intField(rg, "nLaneDist"),
                booleanField(rg, "bLane"), booleanField(rg, "bLanePlay"), intField(rg, "nCurrentLane"),
                intField(rg, "nLaneTurnCode"), intArrayField(rg, "nLaneTurnInfo"),
                intArrayField(rg, "nLaneEtcInfo"), intArrayField(rg, "nLaneAvailable"),
                intField(rg, "guideLineColor"), intField(rg, "roadcate"));
        String ahead = aheadLanes(objectArrayField(rg, "aheadLaneInfoData"));
        boolean guidance = current != null || next != null || lane != null || ahead != null;
        send("guidance_current", current);
        send("guidance_next", next);
        send("lane_current", lane);
        send("lane_ahead", ahead);

        String speed = speed(rg, lat, lon, speedKph);
        send("speed", speed);

        Object routeResult = call(nav, "getRouteResult");
        if (routeResult != null) routeGuided = true;
        refreshPolyline(nav, routeResult);
        int remainM = intField(rg, "nTotalDist");
        refreshCongestion(nav);
        double progress = congestionTotal > 0 && remainM >= 0 && remainM <= congestionTotal
                ? 100.0 * (congestionTotal - remainM) / congestionTotal : -1;
        String route = TmapJson.route(remainM, intField(rg, "nTotalTime"),
                intField(rg, "nAccDist"), intField(rg, "nAccTime"),
                intField(rg, "roadLengthAllRoute"), polyline, congestion, progress);
        send("route", route);

        // getV2JsonSnapshot: 이탈은 구간단속 정보의 off_route 로만 판단한다.
        Object sec = field(rg, "sectionSpeedInfo");
        boolean offRoute = sec != null && booleanField(sec, "isOffRoute");
        boolean guiding = route != null || guidance;
        send("navigation_status", TmapJson.status(guiding, offRoute, route != null));

        publishSignal(now, lat, lon, speedKph);
        images.setNavigationManager(nav);
        images.update(rg, guiding,
                Boolean.TRUE.equals(call(call(nav, "getNaviConfigData"), "getNightMode")));
    }

    /** Last logged maneuver (turn code + main text) for logTbtFields. */
    private static String lastTbtSignature = "";

    /**
     * 순정 HUD 교차로 모양(삼거리/사거리, 램프)을 맞추기 위한 기록: 현재 회전 안내가 바뀔 때만
     * 안내 지점(stGuidePoint)의 필드를 모두 tmap_hud.log 에 남긴다.
     */
    private static void logTbtFields(Object tbt) {
        if (tbt == null) return;
        String sig = intField(tbt, "nTBTTurnType") + ":" + stringField(tbt, "szTBTMainText");
        if (sig.equals(lastTbtSignature)) return;
        lastTbtSignature = sig;
        TmapHudLog.line("tbt-fields " + sig + " | " + ObjectDump.describe(tbt, 2, 6000));
    }

    /**
     * 티맵 톨게이트 코드(153·154·249, TmapAssets sign_07), 또는 직진(11) 안내인데 안내·도로 이름에
     * "톨게이트/요금소". "○○톨게이트 방면 우회전" 같은 회전 안내는 톨게이트가 아니다.
     */
    private static boolean isTollgate(Object tbt) {
        if (tbt == null) return false;
        int turn = intField(tbt, "nTBTTurnType");
        return turn == 153 || turn == 154 || turn == 249
                || (turn == 11 && (TollScan.isTollText(stringField(tbt, "szTBTMainText"))
                        || TollScan.isTollText(stringField(tbt, "szRoadName"))));
    }

    /** 톨게이트 안내 기록 상태: 마지막으로 남긴 후보 필드 묶음과 400m 안 덤프 여부. */
    private static String lastTollSignature = "";
    private static boolean tollNearLogged;

    /**
     * 현재 안내가 톨게이트(szTBTMainText/szRoadName 에 "톨게이트")일 때 통행료를 찾는다.
     * 안내 지점과 RGData 에서 이름이 toll/fee/charge… 인 필드를 바뀔 때마다 tmap_hud.log 에
     * "toll-fields" 로 남기고, 400m 안에 들어오면 RGData 전체를 한 번 더 덤프한다.
     * 요금은 이름이 분명한 필드(예: nTollFee)에서만 꺼내고, 없으면 -1.
     */
    private static int tollFee(Object rg, Object tbt) {
        if (tbt == null) return -1;
        String main = stringField(tbt, "szTBTMainText");
        String road = stringField(tbt, "szRoadName");
        if (!isTollgate(tbt)) {
            lastTollSignature = "";
            tollNearLogged = false;
            return -1;
        }
        int fee = TollScan.feeWon(tbt, 3);
        if (fee < 0) fee = TollScan.feeWon(rg, 3);
        String hits = TollScan.candidates(tbt, 3);
        String rgHits = TollScan.candidates(rg, 3);
        String sig = intField(tbt, "nTBTTurnType") + ":" + main + ":" + hits + ":" + rgHits;
        if (!sig.equals(lastTollSignature)) {
            lastTollSignature = sig;
            TmapHudLog.line("toll-fields turn=" + intField(tbt, "nTBTTurnType") + " main=" + main
                    + " road=" + road + " fee=" + fee + " | point=" + (hits.isEmpty() ? "-" : hits)
                    + " | rg=" + (rgHits.isEmpty() ? "-" : rgHits));
        }
        int dist = intField(tbt, "nTBTDist");
        if (!tollNearLogged && dist > 0 && dist <= 400) {
            tollNearLogged = true;
            TmapHudLog.line("toll-near dist=" + dist + " | rg=" + ObjectDump.describe(rg, 2, 12000));
        }
        return fee;
    }

    private static String guidePoint(Object tbt) {
        if (tbt == null) return null;
        return TmapJson.guidePoint(intField(tbt, "nTBTDist"), intField(tbt, "nTBTTime"),
                intField(tbt, "nTBTTurnType"), stringField(tbt, "szRoadName"),
                stringField(tbt, "szTBTMainText"), stringField(tbt, "szNearDirName"),
                stringField(tbt, "szMidDirName"), stringField(tbt, "szFarDirName"),
                doubleField(tbt, "vpTBTPointLat"), doubleField(tbt, "vpTBTPointLon"),
                intField(tbt, "nTBTNextRoadWidth"));
    }

    /** Lane.fromAhead: 앞 차로 최대 4개(LaneInfoData 의 Kotlin getter). */
    private static String aheadLanes(Object[] data) {
        if (data == null || data.length == 0) return null;
        int n = Math.min(data.length, MAX_AHEAD_LANES);
        String[] lanes = new String[n];
        for (int i = 0; i < n; i++) {
            Object d = data[i];
            if (d == null) continue;
            lanes[i] = TmapJson.aheadLane(number(call(d, "getNLaneCount")), number(call(d, "getNLaneDist")),
                    Boolean.TRUE.equals(call(d, "getBLanePlay")), number(call(d, "getNLaneTurnCode")),
                    ints(call(d, "getNLaneTurnInfo")), ints(call(d, "getNLaneEtcInfo")),
                    ints(call(d, "getNLaneAvailable")), number(call(d, "getGuideLineColor")),
                    number(call(d, "getRoadCate")), number(call(d, "getVoiceCode")));
        }
        return TmapJson.array(lanes);
    }

    /** Last logged set of TMAP SDI codes (type, limit, section); distance is left out. */
    private static String lastSdiSignature = "";

    /**
     * 후면 단속카메라 등 분류가 확실치 않은 코드를 찾기 위한 기록: 티맵 sdiInfo 전체와 SDI+ 의
     * 원래 nSdiType·제한속도·구간·거리를, 구성이 바뀔 때만 tmap_hud.log 에 남긴다.
     */
    private static void logSdiCodes(Object rg, Object[] sdis) {
        StringBuilder signature = new StringBuilder();
        StringBuilder detail = new StringBuilder();
        if (sdis != null) {
            for (Object s : sdis) {
                if (s == null) continue;
                int type = intField(s, "nSdiType");
                int limit = intField(s, "nSdiSpeedLimit");
                int section = intField(s, "nSdiSection");
                signature.append(type).append(':').append(limit).append(':').append(section).append(';');
                detail.append(" [").append(type).append(" limit=").append(limit).append(" section=")
                        .append(section).append(" dist=").append(intField(s, "nSdiDist")).append(']');
            }
        }
        if (booleanField(rg, "bSDIPlus")) {
            int type = intField(rg, "nSdiPlusType");
            int limit = intField(rg, "nSdiPlusSpeedLimit");
            signature.append("plus ").append(type).append(':').append(limit).append(';');
            detail.append(" [plus ").append(type).append(" limit=").append(limit)
                    .append(" dist=").append(intField(rg, "nSdiPlusDist")).append(']');
        }
        String sig = signature.toString();
        if (sig.equals(lastSdiSignature)) return;
        lastSdiSignature = sig;
        TmapHudLog.line("sdi-codes" + (detail.length() == 0 ? " none" : detail.toString()));
        // 네이버는 후면 카메라를 코드가 아니라 속성 목록으로 구분했다(2026-10-30). 티맵도
        // 숨은 구분값이 있는지 보도록 SDI 항목과 RGData 의 SDI+ 필드를 모두 남긴다.
        if (sdis != null) {
            int index = 0;
            for (Object s : sdis) {
                if (s == null) continue;
                TmapHudLog.line("sdi-fields #" + index++ + " " + ObjectDump.describe(s, 3));
            }
        }
        if (booleanField(rg, "bSDIPlus")) {
            TmapHudLog.line("sdi-fields plus " + sdiPlusFields(rg));
        }
    }

    /** RGData 의 SDI+ 관련 필드(이름에 sdiplus 가 들어간 것)만 모아 적는다. */
    private static String sdiPlusFields(Object rg) {
        StringBuilder out = new StringBuilder("{");
        for (Class<?> type = rg.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field f : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        || !f.getName().toLowerCase(java.util.Locale.US).contains("sdiplus")) continue;
                try {
                    f.setAccessible(true);
                    if (out.length() > 1) out.append(", ");
                    out.append(f.getName()).append('=').append(ObjectDump.describe(f.get(rg), 1));
                } catch (Throwable ignored) {
                }
            }
        }
        return out.append('}').toString();
    }

    /** Speed.from: sdiInfo[0]/[1], 없으면 SDI+ 로 대신. */
    private static String speed(Object rg, double lat, double lon, int speedKph) {
        Object[] sdis = objectArrayField(rg, "sdiInfo");
        try {
            logSdiCodes(rg, sdis);
        } catch (Throwable error) {
            TmapHudLog.ex("sdi-codes", error);
        }
        String first = sdi(sdis, 0);
        String second = sdi(sdis, 1);
        String plus = booleanField(rg, "bSDIPlus") ? TmapJson.sdi(intField(rg, "nSdiPlusType"),
                intField(rg, "nSdiPlusDist"), intField(rg, "nSdiPlusSpeedLimit"),
                intField(rg, "nSdiPlusSection"), intField(rg, "nSdiPlusBlockType"),
                intField(rg, "nSdiPlusBlockSpeed"), intField(rg, "nSdiPlusBlockDist"),
                intField(rg, "nSdiPlusBlockAverageSpeed"), intField(rg, "nSdiPlusBlockTime"),
                doubleField(rg, "vpSdiPlusPointLat"), doubleField(rg, "vpSdiPlusPointLon")) : null;
        String primary = first != null ? first : plus;
        String secondary = second != null ? second : (first != null ? plus : null);
        Object sec = field(rg, "sectionSpeedInfo");
        String section = sec == null ? null : TmapJson.section(booleanField(sec, "isInSection"),
                booleanField(sec, "isSuspended"), booleanField(sec, "isOffRoute"),
                intField(sec, "speedLimit"), doubleField(sec, "averageSpeed"),
                doubleField(sec, "overallAverageSpeed"), doubleField(sec, "remainingDistance"),
                intField(sec, "remainingTime"), doubleField(sec, "sectionProgress"));
        boolean hasPosition = !(lat == 0.0 && lon == 0.0);
        Integer current = hasPosition || speedKph > 0 ? Integer.valueOf(Math.max(0, speedKph)) : null;
        return NaviNotice.with(TmapJson.speed(current, TmapJson.validRoadLimitKph(intField(rg, "nRoadLimitSpeed")),
                primary, secondary, section), NaviNotice.TRAFFIC_INFO, trafficInfoDistance(sdis));
    }

    /** 티맵 SDI 13 = 교통정보수집 카메라. 가장 가까운 것의 거리(m), 없으면 -1. */
    private static int trafficInfoDistance(Object[] sdis) {
        int best = -1;
        if (sdis == null) return best;
        for (Object s : sdis) {
            if (s == null || intField(s, "nSdiType") != 13) continue;
            int dist = intField(s, "nSdiDist");
            if (dist > 0 && (best < 0 || dist < best)) best = dist;
        }
        return best;
    }

    private static String sdi(Object[] sdis, int index) {
        if (sdis == null || sdis.length <= index || sdis[index] == null) return null;
        Object s = sdis[index];
        int type = intField(s, "nSdiType");
        // 티맵 76 = 후면 과속 단속(2026-11-03 17:32 실차, 티맵 안내 "후면 단속", 제한 60,
        // 지나간 뒤에도 -90m 로 남음). 카메라 항목에 후면 필드는 없고 코드로만 구분된다.
        // EON 에는 고정식 과속(1) + rear 로 보낸다(네이버·카카오 후면 카메라와 같은 처리).
        boolean rear = type == TMAP_SDI_REAR_SPEED || RearCamera.isRear(s);
        if (type == TMAP_SDI_REAR_SPEED) type = TMAP_SDI_SPEED;
        if (rear && !rearLogged) {
            rearLogged = true;
            TmapHudLog.line("rear camera: " + ObjectDump.describe(s, 3));
        }
        return RearCamera.withRear(TmapJson.sdi(type, intField(s, "nSdiDist"),
                intField(s, "nSdiSpeedLimit"), intField(s, "nSdiSection"),
                intField(s, "nSdiBlockType"), intField(s, "nSdiBlockSpeed"),
                intField(s, "nSdiBlockDist"), intField(s, "nSdiBlockAverageSpeed"),
                intField(s, "nSdiBlockTime"), doubleField(s, "vpSdiPointLat"),
                doubleField(s, "vpSdiPointLon")), rear);
    }

    /** 후면 카메라로 판단한 첫 항목을 한 번 기록한다(구분 필드 확인용). */
    private static boolean rearLogged;
    private static final int TMAP_SDI_SPEED = 1;
    private static final int TMAP_SDI_REAR_SPEED = 76;

    // ---- 신호등 ----

    private static final String[] LIGHT_FIELDS = {"Red", "Left", "Green", "Right", "UTurn"};

    private void publishSignal(long now, double vehicleLat, double vehicleLon, int speedKph) {
        Object info = signalInfo;
        Object sinf = signalLights;
        long ageMs = now - signalAt;
        List<?> states = info == null ? null : asList(call(info, "getStates"));
        if (info == null && sinf == null) {
            send("traffic_signal", null);
            signalImage.clear();
            return;
        }
        boolean[] on = null;
        int[] onRemain = null;
        if (sinf != null) {
            on = new boolean[LIGHT_FIELDS.length];
            onRemain = new int[LIGHT_FIELDS.length];
            for (int i = 0; i < LIGHT_FIELDS.length; i++) {
                on[i] = booleanField(sinf, "is" + LIGHT_FIELDS[i] + "LightOn");
                String remain = LIGHT_FIELDS[i].equals("UTurn") ? "uTurn" : LIGHT_FIELDS[i].toLowerCase(java.util.Locale.ROOT);
                onRemain[i] = intField(sinf, remain + "LightRemainTime");
            }
        }
        int n = states == null ? 0 : states.size();
        int[] movements = new int[n], lights = new int[n], remains = new int[n];
        for (int i = 0; i < n; i++) {
            Object s = states.get(i);
            movements[i] = number(call(s, "getMovement"));
            lights[i] = number(call(s, "getLightState"));
            remains[i] = number(call(s, "getRemainTime"));
        }
        // 패치판 TrafficSignal: 기준 거리(수신 당시)와 신호 위치까지 거리 중 작은 값.
        Object location = sinf != null ? field(sinf, "location") : null;
        if (location == null && info != null) location = field(info, "location");
        double sLat = location == null ? 0.0 : doubleValue(call(location, "getLatitude"));
        double sLon = location == null ? 0.0 : doubleValue(call(location, "getLongitude"));
        int base = sinf != null ? intField(sinf, "distance") : number(call(info, "getDistance"));
        int elapsed = (int) (Math.max(0L, ageMs) / 1000L);
        int byTime = TmapJson.distanceAfterElapsed(base, speedKph, elapsed);
        int byPoint = TmapJson.distanceMeters(vehicleLat, vehicleLon, sLat, sLon);
        int distance = byPoint >= 0 ? Math.min(byPoint, byTime) : byTime;
        String json = TmapJson.signal(on, onRemain, n > 0 ? movements : null, lights, remains,
                distance, sLat, sLon, ageMs);
        send("traffic_signal", json);

        // HUD 신호등 그림은 폰 신호등과 같게 그린다(네이버 모듈이 폰 신호등 뷰를 그대로 쓰는 것과
        // 같은 결과). 예전에는 위 JSON 의 거리 조건(5m 이내면 통과)에 묶여 있어서, 저장소 거리가
        // 0 이거나 콜백 뒤 차량 속도로 뺀 거리가 먼저 0 이 되면 폰에는 보이는 신호가 HUD 에서
        // 계속 지워졌다. 거리는 쓰지 않고, 60초 넘게 갱신이 없을 때만 지운다.
        boolean stale = ageMs > TmapJson.MAX_TRAFFIC_SIGNAL_AGE_MS;
        int[] phone = stale ? null : TmapJson.phoneLight(on, onRemain);
        int idx = stale ? -1 : TmapJson.displayIndex(movements);
        int color = idx < 0 ? TmapJson.COLOR_NONE : TmapJson.lightColor(lights[idx]);
        if (phone != null) {
            // 폰 규칙(TrafficSignalInfoRepository): 초록·좌회전이면 초록, 아니면 빨강.
            signalImage.publish(phone[0], TmapJson.subtractElapsed(phone[1], elapsed));
        } else if (color != TmapJson.COLOR_NONE) {
            // 저장소 값이 없을 때만 방향별 신호(직진, 없으면 유일한 차량 방향)를 쓴다.
            signalImage.publish(color, TmapJson.subtractElapsed(remains[idx], elapsed));
        } else {
            signalImage.clear();
        }
    }

    // ---- 경로 좌표 ----

    private Method convertTo;
    private Field pointX, pointY;

    /** 경로가 바뀔 때만 다시 읽는다(패치판 postOpaKrvrtx/ensureRoutePolyline). */
    private Object congestionSource;
    private String congestion;
    private int congestionTotal;
    private boolean loggedCongestion;

    /**
     * 티맵 앱 세로 교통정보 바와 같은 데이터: NavigationManager.getObservableRouteProgressData()
     * (경로를 받을 때마다 새 객체). SectionInfo.accumulatedDistance 는 출발점에서 구간 끝까지,
     * totalDistance 는 재탐색 전에 달린 거리까지 합친 전체 거리(앱과 같은 기준).
     */
    private void refreshCongestion(Object nav) {
        Object data = call(call(nav, "getObservableRouteProgressData"), "getValue");
        if (data == null) {
            congestionSource = null;
            congestion = null;
            congestionTotal = 0;
            return;
        }
        if (data == congestionSource) return;
        congestionSource = data;
        congestion = null;
        congestionTotal = 0;
        try {
            int total = number(call(data, "getTotalDistance"));
            Object list = call(data, "getTrafficInfo");
            if (!(list instanceof java.util.List) || total <= 0) return;
            java.util.List<?> sections = (java.util.List<?>) list;
            int n = sections.size();
            int[] ends = new int[n], lens = new int[n];
            char[] levels = new char[n];
            for (int i = 0; i < n; i++) {
                Object sec = sections.get(i);
                ends[i] = number(call(sec, "getAccumulatedDistance"));
                lens[i] = number(call(sec, "getDistance"));
                Object traffic = call(sec, "getTraffic");
                levels[i] = TmapJson.congestionLevel(traffic instanceof Enum ? ((Enum<?>) traffic).name() : "");
            }
            congestion = TmapJson.congestionBar(total, ends, lens, levels, n);
            congestionTotal = total;
            if (!loggedCongestion) {
                loggedCongestion = true;
                TmapHudLog.line("congestion sections=" + n + " total=" + total + " bar=" + congestion);
            }
        } catch (Throwable error) {
            congestion = null;
            TmapHudLog.ex("congestion", error);
        }
    }

    private void refreshPolyline(Object nav, Object routeResult) {
        if (routeResult == null) {
            polylineRoute = null;
            polyline = null;
            return;
        }
        if (routeResult == polylineRoute && polyline != null) return;
        polylineRoute = routeResult;
        try {
            Object engine = call(nav, "getTmapNavigationEngineInterface");
            Object raw = call(engine, "getVertexArray");
            if (!(raw instanceof Object[]) || ((Object[]) raw).length == 0) {
                polyline = null;
                return;
            }
            Object[] points = (Object[]) raw;
            int total = points.length;
            double[] lats = new double[total], lons = new double[total];
            int valid = 0;
            for (Object p : points) {
                if (p == null) continue;
                if (convertTo == null) {
                    convertTo = p.getClass().getMethod("convertTo", int.class);
                    pointX = p.getClass().getField("x");
                    pointY = p.getClass().getField("y");
                }
                Object w = convertTo.invoke(p, 0);  // COORDTYPE.WGS84: x=경도, y=위도
                if (w == null) w = p;
                double x = pointX.getDouble(w), y = pointY.getDouble(w);
                if (x == 0.0 && y == 0.0) continue;
                lons[valid] = x;
                lats[valid] = y;
                valid++;
            }
            polyline = TmapJson.polyline(lats, lons, valid);
            if (!loggedPolyline && valid > 0) {
                loggedPolyline = true;
                TmapHudLog.line("route vertices=" + total + " first=(" + lats[0] + "," + lons[0] + ")");
            }
        } catch (Throwable error) {
            polyline = null;
            TmapHudLog.ex("polyline", error);
        }
    }

    // ---- 전송(변경 + 하트비트) ----

    private void send(String name, String value) {
        long now = SystemClock.elapsedRealtime();
        String prev = lastSent.get(name);
        Long at = lastSentAt.get(name);
        boolean changed = at == null || (prev == null ? value != null : !prev.equals(value));
        boolean heartbeat = at == null || now - at >= HEARTBEAT_MS;
        if (value == null && !changed) return;   // 없는 항목은 바뀔 때 한 번만.
        if ("route".equals(name) && at != null && now - at < ROUTE_MIN_INTERVAL_MS) return;
        if (!changed && !heartbeat) return;
        lastSent.put(name, value);
        lastSentAt.put(name, now);
        client.sendState(name, value);
    }

    private void sendNow(String name, String value) {
        lastSent.put(name, value);
        lastSentAt.put(name, SystemClock.elapsedRealtime());
        client.sendState(name, value);
    }

    // ---- 리플렉션 ----

    private static final Map<String, Field> FIELDS = new ConcurrentHashMap<>();
    private static final Field MISSING;
    private static final Map<String, Method> METHODS = new ConcurrentHashMap<>();
    private static final Method NO_METHOD;

    static {
        try {
            MISSING = TmapBridge.class.getDeclaredField("FIELDS");
            NO_METHOD = Object.class.getMethod("hashCode");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Field findField(Class<?> type, String name) {
        String key = type.getName() + '#' + name;
        Field cached = FIELDS.get(key);
        if (cached != null) return cached == MISSING ? null : cached;
        Field found = null;
        for (Class<?> t = type; t != null && found == null; t = t.getSuperclass()) {
            try {
                found = t.getDeclaredField(name);
                found.setAccessible(true);
            } catch (Throwable ignored) {
                found = null;
            }
        }
        FIELDS.put(key, found == null ? MISSING : found);
        if (found == null) TmapHudLog.line("field missing: " + key);
        return found;
    }

    static Object field(Object target, String name) {
        if (target == null) return null;
        Field f = findField(target.getClass(), name);
        if (f == null) return null;
        try {
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static int intField(Object target, String name) {
        return number(field(target, name));
    }

    static double doubleField(Object target, String name) {
        Object v = field(target, name);
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0;
    }

    static boolean booleanField(Object target, String name) {
        return Boolean.TRUE.equals(field(target, name));
    }

    static String stringField(Object target, String name) {
        Object v = field(target, name);
        return v instanceof String ? (String) v : "";
    }

    static int[] intArrayField(Object target, String name) {
        Object v = field(target, name);
        return v instanceof int[] ? (int[]) v : null;
    }

    static Object[] objectArrayField(Object target, String name) {
        Object v = field(target, name);
        return v instanceof Object[] ? (Object[]) v : null;
    }

    static double doubleValue(Object v) {
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0;
    }

    static int[] ints(Object v) {
        return v instanceof int[] ? (int[]) v : null;
    }

    static int number(Object v) {
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    static Object call(Object target, String name) {
        if (target == null) return null;
        String key = target.getClass().getName() + '#' + name;
        Method m = METHODS.get(key);
        if (m == null) {
            m = NO_METHOD;
            for (Class<?> t = target.getClass(); t != null && m == NO_METHOD; t = t.getSuperclass()) {
                try {
                    Method found = t.getDeclaredMethod(name);
                    found.setAccessible(true);
                    m = found;
                } catch (Throwable ignored) {
                    // 상위 클래스에서 계속 찾는다.
                }
            }
            if (m == NO_METHOD) {
                try {
                    m = target.getClass().getMethod(name);  // 인터페이스 기본 메서드 등
                    m.setAccessible(true);
                } catch (Throwable ignored) {
                    TmapHudLog.line("method missing: " + key);
                }
            }
            METHODS.put(key, m);
        }
        if (m == NO_METHOD) return null;
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String enumName(Object value) {
        return value instanceof Enum ? ((Enum<?>) value).name() : "";
    }

    private static List<?> asList(Object value) {
        return value instanceof List ? (List<?>) value : null;
    }
}
