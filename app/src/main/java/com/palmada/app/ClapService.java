package com.palmada.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.Normalizer;
import java.util.Locale;

/**
 * Escucha en segundo plano con reconocimiento de voz sin internet (Vosk)
 * y suena solo cuando oye la frase "dónde está mi celular".
 * (La clase conserva el nombre ClapService por compatibilidad con el resto del proyecto.)
 */
public class ClapService extends Service {

    static volatile boolean running = false;
    static volatile boolean ringing = false;
    static volatile boolean preparing = false;
    static volatile String error = null;

    static final String CHANNEL_ID = "palmada_escucha";
    static final String CHANNEL_ALARM = "palmada_alarma";
    static final String ACTION_STOP_ALARM = "com.palmada.app.STOP_ALARM";
    static final String ACTION_QUIT = "com.palmada.app.QUIT";
    private static final int NOTIF_ID = 1;
    private static final int NOTIF_ID_ALARM = 2;
    private static final long AUTO_STOP_MS = 3 * 60 * 1000L;
    private static final String MODEL_DIR = "model-es";

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean alive = false;
    private volatile long ignoreUntil = 0;
    private Thread thread;
    private MediaPlayer player;
    private Vibrator vibrator;
    private PowerManager.WakeLock wakeLock;
    private PowerManager.WakeLock screenLock;

    private final Runnable autoStop = new Runnable() {
        @Override public void run() { stopAlarm(); }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Escucha de la frase", NotificationManager.IMPORTANCE_LOW);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(ch);
        NotificationChannel alarm = new NotificationChannel(
                CHANNEL_ALARM, "Alarma al encontrar el celular", NotificationManager.IMPORTANCE_HIGH);
        alarm.setSound(null, null);
        alarm.enableVibration(false);
        alarm.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(alarm);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_ALARM.equals(intent.getAction())) {
            stopAlarm();
            return START_STICKY;
        }
        if (intent != null && ACTION_QUIT.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            error = null;
            try {
                Notification n = buildNotification(false);
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                } else {
                    startForeground(NOTIF_ID, n);
                }
            } catch (Exception e) {
                stopSelf();
                return START_NOT_STICKY;
            }
            running = true;
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "palmada:escucha");
            wakeLock.acquire();
            startListening();
        }
        return START_STICKY;
    }

    // ---- Modelo de voz -----------------------------------------------------

    private void copyAssets(AssetManager am, String path, File dest) throws Exception {
        String[] list = am.list(path);
        if (list == null || list.length == 0) {
            dest.getParentFile().mkdirs();
            try (InputStream in = am.open(path); OutputStream out = new FileOutputStream(dest)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            } catch (FileNotFoundException e) {
                dest.mkdirs(); // era una carpeta vacía
            }
        } else {
            dest.mkdirs();
            for (String f : list) copyAssets(am, path + "/" + f, new File(dest, f));
        }
    }

    private Model loadModel() throws Exception {
        File dir = new File(getFilesDir(), MODEL_DIR);
        File ok = new File(dir, ".listo");
        if (!ok.exists()) {
            preparing = true;
            copyAssets(getAssets(), MODEL_DIR, dir);
            new FileOutputStream(ok).close();
        }
        preparing = false;
        return new Model(dir.getAbsolutePath());
    }

    // ---- Escucha -----------------------------------------------------------

    private void startListening() {
        alive = true;
        ignoreUntil = SystemClock.elapsedRealtime() + 800;
        thread = new Thread(new Runnable() {
            @Override public void run() { listenLoop(); }
        }, "palmada-escucha");
        thread.start();
    }

    private void failAndStop(final String msg) {
        error = msg;
        main.post(new Runnable() { @Override public void run() { stopSelf(); } });
    }

    private void listenLoop() {
        final int rate = 16000;
        final int frame = 1600; // 100 ms
        Model model = null;
        Recognizer rec = null;
        AudioRecord mic = null;
        try {
            try {
                model = loadModel();
                rec = new Recognizer(model, 16000.0f);
            } catch (Exception e) {
                preparing = false;
                failAndStop("No se pudo preparar la voz en español: " + e.getMessage());
                return;
            }

            int min = AudioRecord.getMinBufferSize(rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            mic = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min, frame * 8));
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
                failAndStop("No se pudo abrir el micrófono.");
                return;
            }
            mic.startRecording();

            short[] buf = new short[frame];
            double baseline = 0.01;
            long activeUntil = 0;
            boolean fed = false;

            while (alive) {
                int r = mic.read(buf, 0, frame);
                if (r <= 0) {
                    SystemClock.sleep(20);
                    continue;
                }
                long now = SystemClock.elapsedRealtime();
                if (ringing || now < ignoreUntil) {
                    if (fed) { rec.reset(); fed = false; }
                    continue;
                }

                double sum = 0;
                for (int i = 0; i < r; i++) {
                    double v = buf[i] / 32768.0;
                    sum += v * v;
                }
                double rms = Math.sqrt(sum / r);

                // Solo procesa voz cuando hay sonido por encima del ruido de fondo (ahorra batería).
                if (rms > Math.max(0.006, baseline * 2.5)) {
                    activeUntil = now + 2500;
                } else if (now > activeUntil) {
                    baseline = baseline * 0.98 + rms * 0.02;
                }

                if (now < activeUntil) {
                    fed = true;
                    String text;
                    if (rec.acceptWaveForm(buf, r)) {
                        text = new JSONObject(rec.getResult()).optString("text", "");
                    } else {
                        text = new JSONObject(rec.getPartialResult()).optString("partial", "");
                    }
                    if (matches(text)) {
                        rec.reset();
                        fed = false;
                        ringing = true;
                        main.post(new Runnable() { @Override public void run() { startAlarm(); } });
                    }
                } else if (fed) {
                    String text = new JSONObject(rec.getFinalResult()).optString("text", "");
                    rec.reset();
                    fed = false;
                    if (matches(text)) {
                        ringing = true;
                        main.post(new Runnable() { @Override public void run() { startAlarm(); } });
                    }
                }
            }
        } catch (SecurityException e) {
            failAndStop("Falta el permiso del micrófono.");
        } catch (Exception e) {
            failAndStop("Error al escuchar: " + e.getMessage());
        } finally {
            if (mic != null) {
                try { mic.stop(); } catch (Exception ignored) { }
                mic.release();
            }
            if (rec != null) rec.close();
            if (model != null) model.close();
        }
    }

    private static String normalize(String s) {
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        n = n.replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9 ]", " ");
        return " " + n + " ";
    }

    private static boolean matches(String text) {
        if (text == null || text.isEmpty()) return false;
        String n = normalize(text);
        return n.contains(" donde ")
                && (n.contains(" celular ") || n.contains(" telefono ")
                    || n.contains(" movil ") || n.contains(" cel ") || n.contains(" celu "));
    }

    // ---- Notificación ------------------------------------------------------

    private Notification buildNotification(boolean ring) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Notification.Builder b = new Notification.Builder(this, ring ? CHANNEL_ALARM : CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true);
        if (ring) {
            PendingIntent stop = PendingIntent.getService(this, 1,
                    new Intent(this, ClapService.class).setAction(ACTION_STOP_ALARM), flags);
            PendingIntent full = PendingIntent.getActivity(this, 3,
                    new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    flags);
            b.setFullScreenIntent(full, true);
            b.setContentTitle("¡Aquí estoy! Toca para detener")
             .setContentText("Toca esta notificación para apagar el sonido")
             .setContentIntent(stop)
             .setCategory(Notification.CATEGORY_ALARM)
             .setVisibility(Notification.VISIBILITY_PUBLIC)
             .setPriority(Notification.PRIORITY_HIGH)
             .addAction(new Notification.Action.Builder(
                     Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                     "DETENER ALARMA", stop).build());
        } else {
            PendingIntent open = PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class), flags);
            PendingIntent quit = PendingIntent.getService(this, 2,
                    new Intent(this, ClapService.class).setAction(ACTION_QUIT), flags);
            b.setContentTitle("Escuchando")
             .setContentText("Di: ¿Dónde está mi celular?")
             .setContentIntent(open)
             .addAction(new Notification.Action.Builder(
                     Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                     "Desactivar escucha", quit).build());
        }
        return b.build();
    }

    // ---- Alarma ------------------------------------------------------------

    private void startAlarm() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            SharedPreferences prefs = getSharedPreferences("palmada", MODE_PRIVATE);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
            int pct = Math.max(10, prefs.getInt("vol", 100));
            am.setStreamVolume(AudioManager.STREAM_ALARM, Math.max(1, Math.round(max * pct / 100f)), 0);

            Uri fallback = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (fallback == null) fallback = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            String chosen = prefs.getString("tone", "");
            player = null;
            if (!chosen.isEmpty()) {
                player = tryPlay(Uri.parse(chosen));
            }
            if (player == null) {
                player = tryPlay(fallback);
            }
        } catch (Exception e) {
            // Si falla el sonido, al menos vibra.
        }
        try {
            vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            long[] pattern = {0, 600, 250, 600, 250, 600, 900};
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
        } catch (Exception e) {
            // sin vibración
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            screenLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                    | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE,
                    "palmada:pantalla");
            screenLock.acquire(20000);
        } catch (Exception e) {
            // si no se puede encender la pantalla, sigue sonando
        }
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(NOTIF_ID_ALARM, buildNotification(true));
        main.removeCallbacks(autoStop);
        main.postDelayed(autoStop, AUTO_STOP_MS);
    }

    /** Intenta reproducir el tono en bucle; devuelve null si no se pudo. */
    private MediaPlayer tryPlay(Uri uri) {
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            mp.setDataSource(this, uri);
            mp.setLooping(true);
            mp.prepare();
            mp.start();
            return mp;
        } catch (Exception e) {
            mp.release();
            return null;
        }
    }

    private void stopAlarm() {
        main.removeCallbacks(autoStop);
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            player.release();
            player = null;
        }
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
        ignoreUntil = SystemClock.elapsedRealtime() + 2000;
        ringing = false;
        if (screenLock != null) {
            try { if (screenLock.isHeld()) screenLock.release(); } catch (Exception ignored) { }
            screenLock = null;
        }
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIF_ID_ALARM);
    }

    @Override
    public void onDestroy() {
        running = false;
        alive = false;
        preparing = false;
        stopAlarm();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
