package ai.comma.dh8aahud;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import com.hkmc.cluster.NavigationCluster;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** Reads the stock Android Auto receiver's guidance from logcat and shows it on the stock HUD. */
public final class HudService extends Service {
    static final String TAG = "Dh8AaHud";
    static final String PREFS = "aahud";
    static final String ENABLED = "enabled";
    static final String ACTION_TEST = "ai.comma.dh8aahud.TEST";
    /** The stock navigation keeps sending its idle frame; repeat ours while guiding. */
    private static final long REPEAT_MS = 1000;
    private static final long TEST_MS = 8000;
    /** logcat first prints its old buffer; nothing is shown from that. */
    private static final long WARMUP_MS = 1500;

    /** Shown by MainActivity (main thread only). */
    static String lastLine = "-";
    static String lastHud = "-";
    static int lineCount;

    private final Handler handler = new Handler();
    private Guidance guidance = new Guidance();
    private NavigationCluster cluster;
    private Thread reader;
    private volatile Process logcat;
    private volatile boolean running;
    private boolean showing;
    private String sentText = "";
    private long testUntil;

    private final Runnable repeat = new Runnable() {
        @Override
        public void run() {
            show();
            handler.postDelayed(this, REPEAT_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Notification n = new Notification(android.R.drawable.ic_menu_directions, null, 0);
        n.setLatestEventInfo(this, "AA HUD", "Android Auto -> HUD",
                PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0));
        startForeground(1, n);
        cluster = new NavigationCluster(this);
        running = true;
        reader = new Thread("aa-logcat") {
            @Override
            public void run() {
                readLoop();
            }
        };
        reader.start();
        handler.postDelayed(repeat, REPEAT_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_TEST.equals(intent.getAction())) {
            testUntil = SystemClock.elapsedRealtime() + TEST_MS;
        }
        show();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        Process p = logcat;
        if (p != null) {
            p.destroy();
        }
        reader.interrupt();
        handler.removeCallbacksAndMessages(null);
        if (showing) {
            send(HudFrame.off());
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    static boolean enabled(Context c) {
        return c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(ENABLED, true);
    }

    private void readLoop() {
        while (running) {
            try {
                Process p = Runtime.getRuntime().exec(
                        new String[] {"logcat", "-v", "brief", Guidance.TAG + ":D", "*:S"});
                logcat = p;
                final long started = SystemClock.elapsedRealtime();
                BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"), 8192);
                String line;
                while (running && (line = in.readLine()) != null) {
                    final long now = SystemClock.elapsedRealtime();
                    if (now - started < WARMUP_MS) {
                        continue;
                    }
                    final String l = line;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            onLine(l, now);
                        }
                    });
                }
                p.destroy();
            } catch (Exception e) {
                Log.w(TAG, "logcat reader", e);
            }
            if (running) {
                SystemClock.sleep(2000);
            }
        }
    }

    private void onLine(String line, long now) {
        if (running && guidance.onLine(line, now)) {
            lineCount++;
            lastLine = line;
            show();
        }
    }

    private void show() {
        long now = SystemClock.elapsedRealtime();
        HudFrame f = now < testUntil ? HudFrame.guidance(4, 2, 300, 100, "HUD 테스트")
                : enabled(this) ? guidance.frame(now) : null;
        if (f != null) {
            send(f);
            showing = true;
        } else if (showing) {
            send(HudFrame.off());
            showing = false;
        }
    }

    private void send(HudFrame f) {
        try {
            cluster.updateTBTInfo(f.displayType, 0, f.direction, f.distance, 0, 0, f.scale, f.bar, f.barErr);
            if (!f.text.equals(sentText)) {
                NavigationCluster.CrossroadName name = new NavigationCluster.CrossroadName();
                name.name = f.text;
                cluster.updateTPCrossroadName(name);
                sentText = f.text;
            }
            lastHud = "type=" + f.displayType + " dir=" + f.direction + " dist=" + f.distance
                    + (f.scale == 1 ? "km" : "m") + " bar=" + f.bar + " " + f.text;
        } catch (RuntimeException e) {
            // the cluster service is not up yet, or restarted: look it up again next time
            lastHud = "HUD 전송 실패: " + e;
            Log.w(TAG, "HUD send", e);
            cluster = new NavigationCluster(this);
        }
    }
}
