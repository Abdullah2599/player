package app.boobplayer.speedtest;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class MainActivity extends Activity {
    static { System.loadLibrary("bench"); }
    private native void run(ByteBuffer pictures, double seconds);

    private TextView log;
    private Button share;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        log = new TextView(this);
        log.setPadding(pad, pad, pad, pad);
        log.setTextIsSelectable(true);
        log.setText("DCP speed test: CPU against Vulkan. Takes about 2 minutes. Unplug the charger and keep this open.\n\n"
            + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + "\n");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(log);
        share = new Button(this);
        share.setText("Running…");
        share.setEnabled(false);
        share.setOnClickListener(v -> startActivity(Intent.createChooser(
            new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log.getText().toString()), null)));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(share, new LinearLayout.LayoutParams(-1, -2));
        setContentView(page);
        double seconds = getIntent().getIntExtra("seconds", 25);
        new Thread(() -> {
            try (InputStream in = getAssets().open("pictures.j2b")) {
                ByteBuffer all = ByteBuffer.allocateDirect(in.available()).order(ByteOrder.nativeOrder());
                byte[] part = new byte[1 << 16];
                for (int n; (n = in.read(part)) > 0; ) all.put(part, 0, n);
                run(all, seconds);
            } catch (Exception e) { say(e.toString()); }
        }).start();
    }

    /** Called from the benchmark's thread. */
    private void say(String line) {
        Log.i("speedtest", line);
        runOnUiThread(() -> {
            if (line.equals("DONE")) { share.setText("Share result"); share.setEnabled(true); }
            else log.append("\n" + line + "\n");
        });
    }
}
