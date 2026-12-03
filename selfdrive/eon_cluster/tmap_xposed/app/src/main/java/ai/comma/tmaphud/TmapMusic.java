package ai.comma.tmaphud;

import android.os.SystemClock;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 티맵 안에서 나오는 음악(에이닷/NUGU 가 트는 FLO·멜론 등)의 곡명·가수를 HUD 로 보낸다(2026-12-04).
 *
 * 네이버 모듈(NaverMusic)과 같은 통로다: 같은 폰의 HUD 앱이 듣는 127.0.0.1:7215 로
 * "NMUS1\n보낸시각\n상태\n후킹수\n곡명\n가수" 를 보낸다. HUD 는 상태 3(재생 중)일 때만 곡을 띄우고,
 * 35초 넘게 소식이 없으면 지우므로 재생 중에는 10초마다 다시 보낸다.
 *
 * 출처(11.8.4.4075): 에이닷 코어의 AudioPlayerStateFlow 가 NUGU 재생기의 상태 통지
 * onStateChanged(State, Context) 를 받는다. State 는 IDLE/PLAYING/PAUSED/STOPPED/FINISHED,
 * Context.getAudioItemTemplate() 는 화면에 그리는 곡 카드 JSON
 * ({"content":{"title":곡명,"subtitle1":가수,...}}) 이다. 읽기만 한다.
 */
final class TmapMusic {
    private static final String STATE_FLOW =
            "com.tmapmobility.adot.core.core.sdk.state.AudioPlayerStateFlow";
    private static final String NUGU = "com.skt.nugu.sdk.agent.audioplayer.AudioPlayerAgentInterface$";
    private static final int HUD_PORT = 7215;
    private static final int PLAYING = 3, PAUSED = 2, STOPPED = 1;   // PlaybackState 값
    private static final long REPEAT_MS = 10000L;

    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "tmap-hud-music");
        t.setDaemon(true);
        return t;
    });
    private DatagramSocket socket;       // sender 스레드
    private String title = "", artist = "";
    private int state = STOPPED;
    private boolean sendFailLogged;
    private String lastNote = "";

    static void install(ClassLoader cl) {
        final TmapMusic music = new TmapMusic();
        try {
            Method m = cl.loadClass(STATE_FLOW).getDeclaredMethod("onStateChanged",
                    cl.loadClass(NUGU + "State"), cl.loadClass(NUGU + "Context"));
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        music.onState(param.args[0], param.args[1]);
                    } catch (Throwable t) {
                        TmapHudLog.ex("music state", t);
                    }
                }
            });
            music.sender.scheduleWithFixedDelay(music::repeat, REPEAT_MS, REPEAT_MS, TimeUnit.MILLISECONDS);
            TmapHudLog.line("hooked AudioPlayerStateFlow.onStateChanged (music)");
        } catch (ClassNotFoundException | NoSuchMethodException missing) {
            TmapHudLog.line("music: no audio player state class on this version (" + missing + ")");
        } catch (Throwable t) {
            TmapHudLog.ex("hookMusic", t);
        }
    }

    /** 곡 카드 JSON 에서 {곡명, 가수}. 없으면 빈 문자열. */
    static String[] song(String template) {
        String[] out = {"", ""};
        if (template == null || template.isEmpty()) return out;
        try {
            JSONObject content = new JSONObject(template).optJSONObject("content");
            if (content == null) return out;
            out[0] = clean(content.optString("title", ""));
            out[1] = clean(content.optString("subtitle1", ""));
            if (out[1].isEmpty()) out[1] = clean(content.optString("subtitle", ""));
        } catch (Throwable ignored) {
            // 카드 형식이 다르면 곡 정보 없이 상태만 보낸다
        }
        return out;
    }

    private static String clean(String value) {
        return value == null || "null".equals(value) ? ""
                : value.replace('\n', ' ').replace('\r', ' ').trim();
    }

    /** 재생기 스레드. */
    private void onState(Object stateEnum, Object context) throws Exception {
        String name = stateEnum == null ? "" : ((Enum<?>) stateEnum).name();
        int next = "PLAYING".equals(name) ? PLAYING : "PAUSED".equals(name) ? PAUSED : STOPPED;
        Object template = context == null ? null
                : context.getClass().getMethod("getAudioItemTemplate").invoke(context);
        String[] song = song(template == null ? null : template.toString());
        synchronized (this) {
            // 일시정지·재개 통지에는 카드가 비어 올 수 있다: 재생 중이면 알던 곡을 그대로 둔다.
            if (!song[0].isEmpty() || next == STOPPED) {
                title = song[0];
                artist = song[1];
            }
            state = next;
        }
        // 곡이 바뀌거나 상태가 바뀔 때 한 줄(곡명 자체는 남기지 않는다).
        String note = name + " title=" + !title.isEmpty() + " artist=" + !artist.isEmpty()
                + " song#" + (title + "\n" + artist).hashCode();
        if (!note.equals(lastNote)) {
            lastNote = note;
            TmapHudLog.line("music " + note);
        }
        sender.execute(this::send);
    }

    private void repeat() {
        boolean playing;
        synchronized (this) {
            playing = state == PLAYING;
        }
        if (playing) send();
    }

    /** sender 스레드. */
    private void send() {
        String t, a;
        int s;
        synchronized (this) {
            t = title;
            a = artist;
            s = state;
        }
        byte[] data = ("NMUS1\n" + SystemClock.elapsedRealtime() + "\n" + s + "\n1\n" + t + "\n" + a)
                .getBytes(StandardCharsets.UTF_8);
        try {
            if (socket == null) socket = new DatagramSocket();
            socket.send(new DatagramPacket(data, data.length, InetAddress.getByName("127.0.0.1"), HUD_PORT));
        } catch (Throwable error) {
            if (!sendFailLogged) {
                sendFailLogged = true;
                TmapHudLog.line("music send failed: " + error);
            }
        }
    }
}
