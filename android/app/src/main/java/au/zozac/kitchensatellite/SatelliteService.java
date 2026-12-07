package au.zozac.kitchensatellite;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.LinearLayout;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Always-listening voice satellite.
 *
 * Owns the microphone in a foreground service, cuts utterances on silence, and
 * posts each one to the turn server. The server decides whether a wake word was
 * said; a real question comes back as MP3 and is played here. Nothing is drawn
 * over the user's screen except a small card while a turn is in flight, so the
 * fridge tablet can keep showing the planner.
 */
public class SatelliteService extends Service {

    private static final String TAG = "KitchenSat";
    private static final String CHAN = "satellite";
    private static final int NOTE_ID = 4242;

    private static final int SR = 16000;
    private static final int FRAME = 320;              // 20 ms of 16 kHz mono
    private static final int ONSET_RMS = 420;          // louder than room tone
    private static final int END_SILENCE_MS = 1800;   // was 900: a pause ended the sentence
    private static final int MIN_UTTER_MS = 1200;      // never end before this much speech
    private static final int MAX_UTTER_MS = 9000;
    private static final int PRE_ROLL_FRAMES = 20;     // 400 ms before the trigger
    private static final int SETTLE_FRAMES = 25;       // ignore our own playback tail

    public static final String SERVER = "http://192.168.8.100:8811/turn";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private volatile boolean speaking = false;
    private MediaPlayer player;
    private Overlay overlay;
    private Thread worker;

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(NOTE_ID, notification("listening for “Hey Jarvis”"));
        overlay = new Overlay(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!running) {
            running = true;
            worker = new Thread(this::recordLoop, "sat-mic");
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (player != null) {
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
        if (overlay != null) overlay.hide();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------- notification

    private Notification notification(String text) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(
                    CHAN, "Hermes voice satellite", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHAN)
                : new Notification.Builder(this);
        return b.setContentTitle("Hermes voice satellite")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void note(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTE_ID, notification(text));
        } catch (Exception e) {
            Log.w(TAG, "notification update failed", e);
        }
    }

    // ------------------------------------------------------------------- audio

    private void recordLoop() {
        int minBuf = AudioRecord.getMinBufferSize(SR,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            flash("microphone unavailable");
            return;
        }
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, SR));

            List<short[]> pre = new ArrayList<>();      // rolling pre-roll
            ByteArrayOutputStream utter = new ByteArrayOutputStream();
            short[] buf = new short[FRAME];
            boolean inSpeech = false;
            int above = 0, silenceMs = 0, utterMs = 0, settle = SETTLE_FRAMES;

            rec.startRecording();
            while (running) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) {
                    sleep(10);
                    continue;
                }
                if (speaking) {                          // never transcribe ourselves
                    inSpeech = false;
                    utter.reset();
                    pre.clear();
                    silenceMs = 0;
                    settle = SETTLE_FRAMES;
                    continue;
                }
                short[] frame = new short[n];
                System.arraycopy(buf, 0, frame, 0, n);

                int rms = rms(frame, n);
                if (settle > 0) {
                    settle--;
                    if (rms <= ONSET_RMS) continue;
                }

                if (!inSpeech) {
                    pre.add(frame);
                    if (pre.size() > PRE_ROLL_FRAMES) pre.remove(0);
                    above = rms > ONSET_RMS ? above + 1 : 0;
                    if (above >= 2) {                    // 40 ms of sound = start
                        inSpeech = true;
                        above = 0;
                        silenceMs = 0;
                        utterMs = 0;
                        utter.reset();
                        for (short[] f : pre) writePcm(utter, f, f.length);
                        pre.clear();
                    }
                    continue;
                }

                writePcm(utter, frame, n);
                utterMs += n * 1000 / SR;
                silenceMs = rms > ONSET_RMS ? 0 : silenceMs + (n * 1000 / SR);

                if ((silenceMs >= END_SILENCE_MS && utterMs >= MIN_UTTER_MS)
                        || utterMs >= MAX_UTTER_MS) {
                    inSpeech = false;
                    silenceMs = 0;
                    if (utterMs > 500) {
                        final byte[] wav = wav(utter.toByteArray());
                        new Thread(() -> turn(wav), "sat-turn").start();
                    }
                    utter.reset();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "record loop died", e);
            flash("microphone error: " + e.getMessage());
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (Exception ignored) { }
                rec.release();
            }
        }
    }

    private static int rms(short[] buf, int n) {
        long sum = 0;
        for (int i = 0; i < n; i++) sum += (long) buf[i] * buf[i];
        return (int) Math.sqrt((double) sum / n);
    }

    private static void writePcm(ByteArrayOutputStream out, short[] buf, int n) {
        byte[] bytes = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            bytes[2 * i] = (byte) (buf[i] & 0xff);
            bytes[2 * i + 1] = (byte) ((buf[i] >> 8) & 0xff);
        }
        out.write(bytes, 0, bytes.length);
    }

    private static byte[] wav(byte[] pcm) {
        int dataLen = pcm.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(dataLen + 44);
        out.write('R'); out.write('I'); out.write('F'); out.write('F');
        le32(out, 36 + dataLen); out.write('W'); out.write('A'); out.write('V'); out.write('E');
        out.write('f'); out.write('m'); out.write('t'); out.write(' ');
        le32(out, 16); le16(out, 1); le16(out, 1);
        le32(out, SR); le32(out, SR * 2); le16(out, 2); le16(out, 16);
        out.write('d'); out.write('a'); out.write('t'); out.write('a');
        le32(out, dataLen);
        out.write(pcm, 0, dataLen);
        return out.toByteArray();
    }

    private static void le32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff); o.write((v >> 8) & 0xff);
        o.write((v >> 16) & 0xff); o.write((v >> 24) & 0xff);
    }

    private static void le16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff); o.write((v >> 8) & 0xff);
    }

    private void sleep(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    // ------------------------------------------------------------------- turn

    private void turn(byte[] wavBytes) {
        note("heard something…");
        try {
            Result r = post(wavBytes);
            if (r == null) {
                note("listening for “Hey Jarvis”");
                return;                                 // not awake, or nothing said
            }
            overlay.show(r.heard, r.reply);
            play(r.audio);
        } catch (Exception e) {
            Log.w(TAG, "turn failed", e);
            flash("server: " + e.getMessage());
        }
    }

    private static class Result {
        String heard = "";
        String reply = "";
        byte[] audio;
    }

    private Result post(byte[] wavBytes) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return postOnce(wavBytes);
            } catch (Exception e) {
                last = e;
                Log.w(TAG, "post attempt " + attempt + " failed: " + e, e);
                try { Thread.sleep(600); } catch (InterruptedException ignored) { }
            }
        }
        throw last == null ? new Exception("upload failed") : last;
    }

    private Result postOnce(byte[] wavBytes) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(SERVER).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(220000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(wavBytes.length);
            conn.setRequestProperty("Content-Type", "audio/wav");
            conn.setRequestProperty("Connection", "close");   // one turn per socket

            try (OutputStream os = conn.getOutputStream()) {
                os.write(wavBytes);
            }

            int code = conn.getResponseCode();
            if (code == 204) return null;                     // not addressed to us
            if (code != 200) throw new Exception("HTTP " + code);

            Result r = new Result();
            r.heard = orEmpty(conn.getHeaderField("X-Transcript"));
            r.reply = orEmpty(conn.getHeaderField("X-Reply"));

            File out = new File(getCacheDir(), "reply.mp3");
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(out)) {
                byte[] chunk = new byte[8192];
                int read;
                while ((read = in.read(chunk)) > 0) fos.write(chunk, 0, read);
            }
            r.audio = readAll(out);
            return r;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static byte[] readAll(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            return bos.toByteArray();
        }
    }

    private void play(byte[] mp3) {
        if (mp3 == null || mp3.length == 0) {
            note("listening for “Hey Jarvis”");
            return;
        }
        try {
            File f = new File(getCacheDir(), "reply.mp3");
            try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(mp3); }
            ui.post(() -> {
                try {
                    speaking = true;
                    if (player != null) { player.release(); player = null; }
                    player = new MediaPlayer();
                    player.setDataSource(f.getAbsolutePath());
                    player.setOnCompletionListener(mp -> {
                        try { mp.release(); } catch (Exception ignored) { }
                        if (player == mp) player = null;
                        speaking = false;
                        note("listening for “Hey Jarvis”");
                        overlay.hideSoon(4000);
                    });
                    player.prepare();
                    player.start();
                } catch (Exception e) {
                    speaking = false;
                    Log.w(TAG, "playback failed", e);
                    flash("playback: " + e.getMessage());
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "could not stage audio", e);
        }
    }

    private void flash(String text) {
        overlay.show("", text);
        overlay.hideSoon(5000);
    }

    // ------------------------------------------------------------------ overlay

    /** Small card in the corner of whatever is on screen. Never takes focus. */
    static class Overlay {
        private final Context ctx;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private WindowManager wm;
        private LinearLayout view;
        private TextView heard;
        private TextView reply;
        private final Runnable hide = this::hide;

        Overlay(Context ctx) {
            this.ctx = ctx;
        }

        boolean allowed() {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                    || Settings.canDrawOverlays(ctx);
        }

        void show(String heardText, String replyText) {
            ui.post(() -> {
                if (!allowed()) return;
                try {
                    if (view == null) build();
                    heard.setText(heardText == null ? "" : heardText);
                    reply.setText(replyText == null ? "" : replyText);
                    heard.setVisibility(heardText == null || heardText.isEmpty()
                            ? View.GONE : View.VISIBLE);
                    if (view.getParent() == null) {
                        wm.addView(view, params());
                    }
                } catch (Exception e) {
                    Log.w(TAG, "overlay failed", e);
                }
            });
        }

        void hideSoon(long ms) {
            ui.removeCallbacks(hide);
            ui.postDelayed(hide, ms);
        }

        void hide() {
            ui.post(() -> {
                try {
                    if (view != null && view.getParent() != null) wm.removeView(view);
                } catch (Exception ignored) { }
            });
        }

        private void build() {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            float d = ctx.getResources().getDisplayMetrics().density;

            view = new LinearLayout(ctx);
            view.setOrientation(LinearLayout.VERTICAL);
            int pad = (int) (14 * d);
            view.setPadding(pad, pad, pad, pad);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#EE1B1B1E"));
            bg.setCornerRadius(16 * d);
            bg.setStroke((int) (1 * d), Color.parseColor("#3A3A40"));
            view.setBackground(bg);

            heard = new TextView(ctx);
            heard.setTextSize(11f);
            heard.setTextColor(Color.parseColor("#8E8E93"));
            view.addView(heard);

            reply = new TextView(ctx);
            reply.setTextSize(15f);
            reply.setTextColor(Color.parseColor("#F2F2F5"));
            reply.setPadding(0, (int) (6 * d), 0, 0);
            reply.setMaxWidth((int) (300 * d));
            view.addView(reply);
        }

        private WindowManager.LayoutParams params() {
            float d = ctx.getResources().getDisplayMetrics().density;
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.END;
            lp.x = (int) (16 * d);
            lp.y = (int) (16 * d);
            return lp;
        }
    }
}
