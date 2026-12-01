package ai.s20.ui;

import android.app.Activity;
import android.app.KeyguardManager;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * The phone's home screen, like the comma 3: a spinner while openpilot starts, the offroad home screen, and the camera
 * with the openpilot overlay while driving. Settings button (or long press): settings. Tap on the home screen: camera preview.
 */
public final class MainActivity extends Activity {
  private GLSurfaceView gl;
  private volatile boolean camShown = true;
  private SettingsView settings;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
    // come up over the lock screen after boot, like a car head unit
    setShowWhenLocked(true);
    setTurnScreenOn(true);
    KeyguardManager km = getSystemService(KeyguardManager.class);
    if (km != null) km.requestDismissKeyguard(this, null);

    Geometry geo = new Geometry();
    CameraRenderer cam = new CameraRenderer(geo);
    gl = new GLSurfaceView(this);
    gl.setEGLContextClientVersion(2);
    gl.setRenderer(cam);
    // drawn when a new camera frame is there (20 Hz), not continuously at the display rate: less GPU / compositor work
    gl.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
    Thread frames = new Thread(() -> {
      while (true) {
        if (camShown && cam.frameWaiting()) gl.requestRender();
        try { Thread.sleep(5); } catch (InterruptedException e) { return; }
      }
    }, "s20ui-frames");
    frames.setDaemon(true);
    frames.start();
    // nothing on this screen moves faster than 20 Hz: let the panel run at 60 Hz instead of 120
    WindowManager.LayoutParams lp = getWindow().getAttributes();
    lp.preferredRefreshRate = 60f;
    getWindow().setAttributes(lp);
    FrameLayout root = new FrameLayout(this);
    root.addView(gl);
    OverlayView overlay = new OverlayView(this, geo, cam, this::showCamera, this::openSettings);
    root.addView(overlay);
    settings = new SettingsView(this, overlay::latest, () -> hideBars(getWindow().getDecorView()));
    settings.setVisibility(View.GONE);
    root.addView(settings);
    setContentView(root);
    hideBars(root);
    new GpsBridge(this).start();  // phone GNSS -> gps.json -> s20gpsd -> gpsLocationExternal
  }

  /** Camera only while driving or previewing: offroad the GL view stops so the GPU is free. */
  private void showCamera(boolean show) {
    runOnUiThread(() -> {
      if (show == camShown) return;
      camShown = show;
      if (show) gl.requestRender();
      gl.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
    });
  }

  /** the comma 3X style settings (SettingsView); Android settings are in its S20 panel */
  private void openSettings() {
    runOnUiThread(() -> settings.open());
  }

  @Override protected void onResume() {
    super.onResume();
    hideBars(getWindow().getDecorView());
    gl.onResume();
  }

  @Override protected void onPause() {
    super.onPause();
    gl.onPause();
  }

  @Override public void onBackPressed() {  // home screen: back only closes the settings
    if (settings.getVisibility() == View.VISIBLE) { settings.setVisibility(View.GONE); hideBars(getWindow().getDecorView()); }
  }

  private static void hideBars(View v) {
    v.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
  }
}
