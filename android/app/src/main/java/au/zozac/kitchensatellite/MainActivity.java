package au.zozac.kitchensatellite;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Control panel for the voice satellite. Not the product — the service is.
 *
 * The fridge tablet exists to show the planner, so nothing here stays on screen:
 * this starts and stops the always-on service, reports whether its two
 * permissions are in place, and gets out of the way.
 */
public class MainActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button toggle;
    private Button overlayPerm;
    private volatile boolean on = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (28 * d);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#101014"));

        TextView title = new TextView(this);
        title.setText("Hermes Voice Satellite");
        title.setTextSize(22f);
        title.setTextColor(Color.parseColor("#F2F2F5"));
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(14f);
        status.setTextColor(Color.parseColor("#8E8E93"));
        status.setPadding(0, (int) (8 * d), 0, (int) (20 * d));
        root.addView(status);

        toggle = new Button(this);
        toggle.setText("Start listening");
        toggle.setOnClickListener(v -> setListening(!on));
        root.addView(toggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        overlayPerm = new Button(this);
        overlayPerm.setText("Allow reply cards over other apps");
        overlayPerm.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (12 * d);
        root.addView(overlayPerm, lp);

        TextView hint = new TextView(this);
        hint.setText("Say \u201cHey Jarvis\u201d, then your question. The answer is spoken "
                + "and a card shows the text for a few seconds before it fades.");
        hint.setTextSize(12f);
        hint.setTextColor(Color.parseColor("#6E6E76"));
        hint.setPadding(0, (int) (24 * d), 0, 0);
        root.addView(hint);

        setContentView(root);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 8);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void setListening(boolean start) {
        Intent svc = new Intent(this, SatelliteService.class);
        if (start) startForegroundService(svc); else stopService(svc);
        on = start;
        refresh();
    }

    private void refresh() {
        boolean overlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || Settings.canDrawOverlays(this);
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;

        status.setText((on ? "listening for \u201cHey Jarvis\u201d" : "stopped")
                + "  \u00b7  mic " + (mic ? "ok" : "missing")
                + "  \u00b7  overlay " + (overlay ? "ok" : "missing"));
        toggle.setText(on ? "Stop listening" : "Start listening");
        overlayPerm.setVisibility(overlay ? View.GONE : View.VISIBLE);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        ui.post(this::refresh);
    }
}
