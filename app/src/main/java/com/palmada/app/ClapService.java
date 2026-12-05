package com.palmada.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Escucha en segundo plano con el reconocimiento de voz de Android
 * y suena solo cuando oye la frase "dónde está mi celular".
 * (La clase conserva el nombre ClapService por compatibilidad con el resto del proyecto.)
 */
public class ClapService extends Service {

    static volatile boolean running = false;
    static volatile boolean ringing = false;
    static volatile String error = null;

    static final String CHANNEL_ID = "palmada_escucha";
    static final String CHANNEL_ALARM = "palmada_alarma";
    static final String ACTION_STOP_ALARM = "com.palmada.app.STOP_ALARM";
    static final String ACTION_QUIT = "com.palmada.app.QUIT";
    private static final int NOTIF_ID = 1;
    private static final long AUTO_STOP_MS = 3 * 60 * 1000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer recognizer;
    private Intent recIntent;
    private MediaPlayer player;
    private Vibrator vibrator;
    private PowerManager.WakeLock wakeLock;

    private final Runnable restart = new Runnable() {
        @Override public void run() { startRecognizer(); }
    };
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
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                error = "Tu celular no tiene el reconocimiento de voz de Google. Instala o activa la app Google.";
                stopSelf();
                return START_NOT_STICKY;
            }
            running = true;
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "palmada:escucha");
            wakeLock.acquire();

            recIntent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-CO");
            recIntent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            recIntent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            recIntent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            recIntent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
            main.postDelayed(restart, 500);
        }
        return START_STICKY;
    }

    // ---- Reconocimiento de voz ------------------------------------------

    private void startRecognizer() {
        if (!running || ringing) return;
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this);
                recognizer.setRecognitionListener(listener);
            }
            recognizer.startListening(recIntent);
        } catch (Exception e) {
            destroyRecognizer();
            main.removeCallbacks(restart);
            main.postDelayed(restart, 2000);
        }
    }

    private void destroyRecognizer() {
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Exception ignored) { }
            try { recognizer.destroy(); } catch (Exception ignored) { }
            recognizer = null;
        }
    }

    private void scheduleRestart(long delayMs) {
        main.removeCallbacks(restart);
        main.postDelayed(restart, delayMs);
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle params) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float rmsdB) { }
        @Override public void onBufferReceived(byte[] buffer) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int eventType, Bundle params) { }

        @Override
        public void onError(int code) {
            if (!running || ringing) return;
            if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                error = "Falta el permiso del micrófono.";
                stopSelf();
                return;
            }
            if (code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                destroyRecognizer();
                scheduleRestart(1200);
            } else {
                scheduleRestart(350);
            }
        }

        @Override
        public void onResults(Bundle results) {
            if (!running || ringing) return;
            if (!handle(results)) scheduleRestart(300);
        }

        @Override
        public void onPartialResults(Bundle partial) {
            if (!running || ringing) return;
            handle(partial);
        }
    };

    /** Devuelve true si encontró la frase y disparó la alarma. */
    private boolean handle(Bundle b) {
        if (b == null) return false;
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list == null) return false;
        for (String t : list) {
            if (matches(t)) {
                trigger();
                return true;
            }
        }
        return false;
    }

    private static String normalize(String s) {
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        n = n.replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9 ]", " ");
        return " " + n + " ";
    }

    private static boolean matches(String text) {
        String n = normalize(text);
        return n.contains(" donde ") && (n.contains(" celular ") || n.contains(" telefono "));
    }

    private void trigger() {
        if (ringing) return;
        ringing = true;
        main.removeCallbacks(restart);
        destroyRecognizer();
        startAlarm();
    }

    // ---- Notificación ----------------------------------------------------

    private Notification buildNotification(boolean ring) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Notification.Builder b = new Notification.Builder(this, ring ? CHANNEL_ALARM : CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true);
        if (ring) {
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
            b.setContentTitle("Escuchando")
             .setContentText("Di: ¿Dónde está mi celular?")
             .setContentIntent(open)
             .addAction(new Notification.Action.Builder(
                     Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                     "Desactivar escucha", quit).build());
        }
        return b.build();
    }

    // ---- Alarma ----------------------------------------------------------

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
        ringing = false;
        if (running) {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                    .notify(NOTIF_ID, buildNotification(false));
            scheduleRestart(1500);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacks(restart);
        destroyRecognizer();
        stopAlarm();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
