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

/** Escucha el micrófono en segundo plano y suena cuando detecta dos palmadas. */
public class ClapService extends Service {

    static volatile boolean running = false;
    static volatile boolean ringing = false;

    static final String CHANNEL_ID = "palmada_escucha";
    static final String CHANNEL_ALARM = "palmada_alarma";
    static final String ACTION_STOP_ALARM = "com.palmada.app.STOP_ALARM";
    static final String ACTION_QUIT = "com.palmada.app.QUIT";
    private static final int NOTIF_ID = 1;
    private static final long AUTO_STOP_MS = 3 * 60 * 1000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean alive = false;
    private volatile long ignoreUntil = 0;
    private Thread thread;
    private MediaPlayer player;
    private Vibrator vibrator;
    private PowerManager.WakeLock wakeLock;

    private final Runnable autoStop = new Runnable() {
        @Override public void run() { stopAlarm(); }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Escucha de palmadas", NotificationManager.IMPORTANCE_LOW);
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

    private Notification buildNotification(boolean ring) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Notification.Builder b = new Notification.Builder(this, ring ? CHANNEL_ALARM : CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true);
        if (ring) {
            // Tocar la notificación en cualquier parte detiene la alarma.
            PendingIntent stop = PendingIntent.getService(this, 1,
                    new Intent(this, ClapService.class).setAction(ACTION_STOP_ALARM), flags);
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
            b.setContentTitle("Escuchando palmadas")
             .setContentText("Choca las palmas dos veces para encontrar tu celular")
             .setContentIntent(open)
             .addAction(new Notification.Action.Builder(
                     Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                     "Desactivar escucha", quit).build());
        }
        return b.build();
    }

    private void startListening() {
        alive = true;
        ignoreUntil = SystemClock.elapsedRealtime() + 800;
        thread = new Thread(new Runnable() {
            @Override public void run() { listenLoop(); }
        }, "palmada-escucha");
        thread.start();
    }

    private void listenLoop() {
        final int rate = 16000;
        final int frame = 320; // 20 ms
        int min = AudioRecord.getMinBufferSize(rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min, frame * 8));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                main.post(new Runnable() { @Override public void run() { stopSelf(); } });
                return;
            }
            rec.startRecording();
            SharedPreferences prefs = getSharedPreferences("palmada", MODE_PRIVATE);
            short[] buf = new short[frame];
            double baseline = 0.01;
            long lastClap = 0, firstClap = 0;
            double s = prefs.getInt("sens", 70) / 100.0;
            int count = 0;

            while (alive) {
                int r = rec.read(buf, 0, frame);
                if (r <= 0) {
                    SystemClock.sleep(10);
                    continue;
                }
                double peak = 0, sum = 0;
                for (int i = 0; i < r; i++) {
                    double v = Math.abs(buf[i] / 32768.0);
                    if (v > peak) peak = v;
                    sum += v * v;
                }
                double rms = Math.sqrt(sum / r);
                long now = SystemClock.elapsedRealtime();
                if (++count % 50 == 0) s = prefs.getInt("sens", 70) / 100.0;
                if (ringing || now < ignoreUntil) continue;

                double minPeak = 0.55 - 0.47 * s;
                double jump = 6 - 3.5 * s;
                boolean clap = peak > minPeak && rms > baseline * jump && (now - lastClap) > 110;

                if (clap) {
                    lastClap = now;
                    if (firstClap != 0 && now - firstClap > 180 && now - firstClap < 1100) {
                        firstClap = 0;
                        ringing = true;
                        main.post(new Runnable() { @Override public void run() { startAlarm(); } });
                    } else {
                        firstClap = now;
                    }
                } else {
                    baseline = baseline * 0.98 + rms * 0.02;
                    if (firstClap != 0 && now - firstClap > 1100) firstClap = 0;
                }
            }
        } catch (SecurityException e) {
            main.post(new Runnable() { @Override public void run() { stopSelf(); } });
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (Exception ignored) { }
                rec.release();
            }
        }
    }

    private void startAlarm() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.setStreamVolume(AudioManager.STREAM_ALARM,
                    am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);

            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);

            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            player.setDataSource(this, uri);
            player.setLooping(true);
            player.prepare();
            player.start();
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
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(NOTIF_ID, buildNotification(true));
        main.removeCallbacks(autoStop);
        main.postDelayed(autoStop, AUTO_STOP_MS);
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
        ignoreUntil = SystemClock.elapsedRealtime() + 1500;
        ringing = false;
        if (running) {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                    .notify(NOTIF_ID, buildNotification(false));
        }
    }

    @Override
    public void onDestroy() {
        alive = false;
        stopAlarm();
        running = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
