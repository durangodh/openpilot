package ai.comma.tmaphud;

import android.app.Application;
import android.content.Context;
import android.view.View;

import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * 플레이스토어 원본 티맵(com.skt.tmap.ku)용 LSPosed 모듈.
 *
 * 캐롯 패치판(smali 편집 + 재서명)이 EON 으로 보내던 7714 데이터를 원본 APK 를
 * 고치지 않고 후킹으로 만든다. 모든 후킹은 afterHookedMethod 에서 값을 읽기만
 * 하며 인자·반환값·앱 상태를 바꾸지 않는다.
 *
 * 후킹(전부 난독화되지 않은 이름):
 *   NavigationManager.setLastRGData(RGData)                 안내·차로·SDI·차량·남은 거리
 *   TrafficSignalInfoRepository.onSignalInfoChanged(...)    C-ITS 신호등
 *   VSMMapView 생성자                                        지도 캡처 대상
 *
 * 버전 정책: VERIFIED_VERSION 에서 확인했다. 다른 버전에서도 읽기 전용 후킹은
 * 그대로 켜고(이름이 없으면 해당 후킹만 빠지고 로그에 남는다), 앱 동작을 바꾸는
 * 후킹은 켜지 않는다. 1차 구현에는 앱 동작을 바꾸는 후킹이 없다.
 */
public final class TmapHudModule implements IXposedHookLoadPackage {

    static final String TMAP_PKG = "com.skt.tmap.ku";
    /** 정적 분석·후킹 이름을 확인한 버전(versionCode 4003). */
    static final String VERIFIED_VERSION = "11.8.3.4061";
    /**
     * 11.8.4.4075 (2026-11-24, APK compared with 11.8.3.4061): RGData identical; every hooked or
     * reflected name the same (NavigationManager.getInstance/setLastRGData(RGData),
     * TrafficSignalInfoRepository.onSignalInfoChanged(TrafficSignalStateInfo), util.i.h(Activity) =
     * AppUtil.StartSafeDrive, the VSM map API).
     */
    static final java.util.Set<String> VERIFIED_VERSIONS = new java.util.HashSet<>(
            java.util.Arrays.asList(VERIFIED_VERSION, "11.8.4.4075"));

    private static final String NAV_MANAGER =
            "com.skt.tmap.engine.navigation.NavigationManager";
    private static final String RG_DATA =
            "com.skt.tmap.engine.navigation.data.RGData";
    private static final String[] SIGNAL_REPOSITORIES = {
            "com.skt.tmap.trafficlight.TrafficSignalInfoRepository",
            "com.skt.tmap.engine.navigation.TrafficSignalInfoRepository"};
    private static final String SIGNAL_STATE =
            "com.skt.tmap.engine.navigation.data.TrafficSignalStateInfo";
    private static final String MAP_VIEW = "com.skt.tmap.vsm.map.VSMMapView";

    /** 확인한 버전에서만 true. 앱 동작을 바꾸는 후킹은 이 값이 true 일 때만 설치한다. */
    static volatile boolean behaviorHooksAllowed = false;
    /**
     * 지도 엔진 렌더(TmapMapRender). 난독화되지 않은 VSM/NavigationManager 공개 이름만
     * 리플렉션으로 부르고, 시작에 실패하면 화면 캡처로 돌아간다. 그래서 확인한 버전과 같은
     * 11.8 계열이면 켠다(플레이스토어가 11.8.4 로 자동 업데이트해 HUD 지도 축소가 꺼졌었다).
     */
    static volatile boolean mapRenderAllowed = false;
    private static final String RENDER_VERSION_PREFIX = "11.8.";

    private static boolean loaded = false;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        if (!TMAP_PKG.equals(lpparam.packageName) || loaded) return;
        // 티맵은 보조 프로세스를 쓴다. 내비 엔진과 지도가 있는 주 프로세스만.
        if (lpparam.processName != null && !TMAP_PKG.equals(lpparam.processName)) return;
        loaded = true;
        ai.comma.hudcommon.NavigationForeground.install(TMAP_PKG, 1);
        // 빌드 번호를 남긴다: 2026-12-01 기록만으로는 폰에 어느 빌드가 돌고 있는지 알 수 없었다.
        TmapHudLog.xposed("=== TmapHudModule b" + BuildConfig.VERSION_CODE + " loaded in "
                + lpparam.processName + " ===");

        final TmapNaviClient client = new TmapNaviClient();
        final TmapSignal signal = new TmapSignal(client);
        final TmapImages images = new TmapImages(client);
        final TmapBridge bridge = new TmapBridge(client, signal, images);
        final TmapMapCapture map = new TmapMapCapture(client);
        final TmapMapRender render = new TmapMapRender(client, map);
        final ClassLoader loader = lpparam.classLoader;
        final EonDiscovery discovery = new EonDiscovery(client);
        discovery.start();

        ClassLoader cl = lpparam.classLoader;
        int hooks = 0;
        hooks += hookRGData(cl, bridge);
        hooks += hookTrafficSignal(cl, bridge);
        hooks += hookMapViews(cl, map);
        TmapMusic.install(cl);
        final TmapAutoSafeDrive auto = new TmapAutoSafeDrive(bridge);
        hookApplication(bridge, map, images, render, discovery, loader, auto);
        hookAutoSafeDrive(auto);
        TmapHudLog.xposed("read-only hooks installed = " + hooks + "/3");
    }

    // 이 앱 화면이 앞으로 나오면(엔미러 바탕화면에서 누름 등) HUD 앱에 알려 HUD·EON 내비 선택을
    // 이 앱으로 바꾸게 한다. 이미 선택된 앱이면 HUD 앱이 무시한다.
    private static long hudNotifiedAt;

    static void notifyHudForeground(android.app.Activity activity, int app) {
        if (!activity.hasWindowFocus()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - hudNotifiedAt < 1000) return;
        hudNotifiedAt = now;
        activity.sendBroadcast(new android.content.Intent("ai.comma.remotehud.NAV_FOREGROUND")
                .setPackage("ai.comma.remotehud").putExtra("app", app));
    }

    /** 앱 실행 후 메인 화면에서 안심주행 자동 시작(확인한 버전에서만 동작). */
    private static void hookAutoSafeDrive(final TmapAutoSafeDrive auto) {
        try {
            XposedBridge.hookMethod(android.app.Activity.class.getDeclaredMethod("onResume"),
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                notifyHudForeground((android.app.Activity) param.thisObject, 1);
                            } catch (Throwable t) {
                                TmapHudLog.ex("notifyHud", t);
                            }
                            try {
                                auto.onResumed((android.app.Activity) param.thisObject, "hook");
                            } catch (Throwable t) {
                                TmapHudLog.ex("autoSafeDrive", t);
                            }
                        }
                    });
            XposedBridge.hookMethod(android.app.Activity.class.getDeclaredMethod("onPause"),
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                auto.onPaused((android.app.Activity) param.thisObject);
                            } catch (Throwable t) {
                                TmapHudLog.ex("autoSafeDrive", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            TmapHudLog.ex("hookAutoSafeDrive", t);
        }
    }

    private static void hookApplication(final TmapBridge bridge, final TmapMapCapture map,
                                        final TmapImages images, final TmapMapRender render,
                                        final EonDiscovery discovery, final ClassLoader loader,
                                        final TmapAutoSafeDrive auto) {
        try {
            XposedBridge.hookMethod(Application.class.getMethod("onCreate"), new XC_MethodHook() {
                private boolean done = false;

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (done) return;
                    try {
                        Context ctx = (Context) param.thisObject;
                        if (!TMAP_PKG.equals(ctx.getPackageName())) return;
                        done = true;
                        checkVersion(ctx);
                        watchActivities(ctx, auto);
                        Context application = ctx.getApplicationContext();
                        final Context app = application == null ? ctx : application;
                        discovery.initialize(app);
                        images.setContext(app);
                        // 패치판처럼 지도 엔진을 하나 더 만들어 그린다. 티맵 내부에 지도 보기를
                        // 등록하므로 확인한 버전에서만. 그 외에는 화면 캡처(PixelCopy).
                        if (mapRenderAllowed) {
                            bridge.setOnLive(() -> render.maybeStart(app, loader));
                        } else {
                            TmapHudLog.line("map render engine off on this version; screen capture only");
                        }
                        bridge.start();
                        map.start();
                    } catch (Throwable t) {
                        TmapHudLog.ex("appContext", t);
                    }
                }
            });
        } catch (Throwable t) {
            TmapHudLog.ex("hookApplication", t);
        }
    }

    /**
     * 화면이 앞에 오고 물러나는 것을 안드로이드 표준 통지로도 받는다. 2026-12-01 b68: 메인 화면이
     * 떴는데도 Activity.onResume 후킹 쪽에서는 아무 기록이 없었다.
     */
    private static void watchActivities(Context ctx, final TmapAutoSafeDrive auto) {
        try {
            Application application = ctx instanceof Application ? (Application) ctx
                    : (Application) ctx.getApplicationContext();
            application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityResumed(android.app.Activity activity) {
                    try {
                        auto.onResumed(activity, "lifecycle");
                    } catch (Throwable t) {
                        TmapHudLog.ex("autoSafeDrive", t);
                    }
                }
                @Override public void onActivityPaused(android.app.Activity activity) {
                    try {
                        auto.onPaused(activity);
                    } catch (Throwable t) {
                        TmapHudLog.ex("autoSafeDrive", t);
                    }
                }
                @Override public void onActivityCreated(android.app.Activity a, android.os.Bundle b) { }
                @Override public void onActivityStarted(android.app.Activity a) { }
                @Override public void onActivityStopped(android.app.Activity a) { }
                @Override public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) { }
                @Override public void onActivityDestroyed(android.app.Activity a) { }
            });
            TmapHudLog.line("auto safe drive: watching activities");
        } catch (Throwable t) {
            TmapHudLog.ex("watchActivities", t);
        }
    }

    private static void checkVersion(Context ctx) {
        try {
            android.content.pm.PackageInfo info = ctx.getPackageManager().getPackageInfo(TMAP_PKG, 0);
            boolean verified = VERIFIED_VERSIONS.contains(info.versionName);
            behaviorHooksAllowed = verified;
            mapRenderAllowed = verified || (info.versionName != null
                    && info.versionName.startsWith(RENDER_VERSION_PREFIX));
            TmapHudLog.xposed("TMAP " + info.versionName + (verified
                    ? " verified"
                    : " UNVERIFIED (read-only features only; behavior hooks stay off)")
                    + (mapRenderAllowed ? "; map render engine allowed" : ""));
        } catch (Throwable t) {
            behaviorHooksAllowed = false;
            mapRenderAllowed = false;
            TmapHudLog.ex("appVersion", t);
        }
    }

    private static int hookRGData(ClassLoader cl, final TmapBridge bridge) {
        try {
            Class<?> manager = cl.loadClass(NAV_MANAGER);
            Method m = manager.getDeclaredMethod("setLastRGData", cl.loadClass(RG_DATA));
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        bridge.onRGData(param.thisObject, param.args[0]);
                    } catch (Throwable t) {
                        TmapHudLog.ex("hook-rg", t);
                    }
                }
            });
            TmapHudLog.line("hooked NavigationManager.setLastRGData");
            return 1;
        } catch (Throwable t) {
            TmapHudLog.ex("hookRGData", t);
            return 0;
        }
    }

    /**
     * 신호등 저장소는 둘이다. 2026-12-03 실차(11.8.4.4075): 폰에는 신호등이 나오는데 일주일치 기록에
     * 신호 줄이 하나도 없었다. 앱 화면은 com.skt.tmap.trafficlight 쪽 저장소를 쓰고, 지금까지 후킹한
     * 엔진 쪽(engine.navigation) 저장소는 불리지 않는다. 둘 다 같은
     * onSignalInfoChanged(TrafficSignalStateInfo) 를 거치므로(C-ITS 수신도 이 메서드로 넘어온다)
     * 있는 것은 모두 후킹한다.
     */
    private static int hookTrafficSignal(ClassLoader cl, final TmapBridge bridge) {
        int hooked = 0;
        for (String name : SIGNAL_REPOSITORIES) {
            try {
                Class<?> repo = cl.loadClass(name);
                Method m = repo.getDeclaredMethod("onSignalInfoChanged", cl.loadClass(SIGNAL_STATE));
                final Class<?> owner = repo;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            bridge.onSignalInfo(owner, param.thisObject, param.args[0]);
                        } catch (Throwable t) {
                            TmapHudLog.ex("hook-signal", t);
                        }
                    }
                });
                TmapHudLog.line("hooked " + name + ".onSignalInfoChanged");
                hooked++;
            } catch (ClassNotFoundException missing) {
                TmapHudLog.line("no signal repository " + name);
            } catch (Throwable t) {
                TmapHudLog.ex("hookTrafficSignal " + name, t);
            }
        }
        return hooked > 0 ? 1 : 0;
    }

    private static int hookMapViews(ClassLoader cl, final TmapMapCapture map) {
        try {
            Class<?> view = cl.loadClass(MAP_VIEW);
            XposedBridge.hookAllConstructors(view, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof View) map.addView((View) param.thisObject);
                }
            });
            TmapHudLog.line("hooked VSMMapView constructors");
            return 1;
        } catch (Throwable t) {
            TmapHudLog.ex("hookMapViews", t);
            return 0;
        }
    }
}
