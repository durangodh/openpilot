package ai.comma.dh8aahud;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler();
    private TextView status;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            status.setText("AA 안내 수신: " + HudService.lineCount + "회\n마지막 수신: " + HudService.lastLine
                    + "\n마지막 HUD 전송: " + HudService.lastHud);
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        startService(new Intent(this, HudService.class));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(24, 24, 24, 24);

        CheckBox enabled = new CheckBox(this);
        enabled.setText("Android Auto 안내를 순정 HUD에 표시");
        enabled.setChecked(HudService.enabled(this));
        enabled.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                getSharedPreferences(HudService.PREFS, MODE_PRIVATE).edit()
                        .putBoolean(HudService.ENABLED, on).commit();
                startService(new Intent(MainActivity.this, HudService.class));
            }
        });
        box.addView(enabled);

        Button test = new Button(this);
        test.setText("HUD 테스트 (우회전 300m, 8초)");
        test.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, HudService.class).setAction(HudService.ACTION_TEST));
            }
        });
        box.addView(test);

        status = new TextView(this);
        status.setTextSize(18);
        box.addView(status);
        setContentView(box);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }
}
