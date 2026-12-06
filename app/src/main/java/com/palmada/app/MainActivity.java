package com.palmada.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

public class MainActivity extends Activity {

    private Button btn;
    private SharedPreferences prefs;
    private Button toneBtn, testBtn;
    private TextView volLabel;
    private MediaPlayer testPlayer;
    private final Runnable stopTestRunnable = new Runnable() {
        @Override public void run() { stopTest(); }
    };
    private TextView status;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 500);
        }
    };

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(0xFFF4F1EA);
        getWindow().setNavigationBarColor(0xFFF4F1EA);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xFFF4F1EA);
        root.setPadding(dp(24), dp(24), dp(24), dp(24));

        TextView title = new TextView(this);
        title.setText("Palmada para encontrar mi celular");
        title.setTextSize(28);
        title.setTypeface(Typeface.SERIF, Typeface.BOLD);
        title.setTextColor(0xFF1F2A2E);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("Actívala una vez y funciona en segundo plano, incluso con la pantalla apagada. "
                + "Cuando digas «¿Dónde está mi celular?», sonará y vibrará.");
        desc.setTextSize(16);
        desc.setTypeface(Typeface.SERIF);
        desc.setTextColor(0xFF5D6B70);
        desc.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(14);
        root.addView(desc, dlp);

        btn = new Button(this);
        btn.setAllCaps(false);
        btn.setTextSize(24);
        btn.setTypeface(Typeface.SERIF, Typeface.BOLD);
        btn.setStateListAnimator(null);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(240), dp(240));
        blp.topMargin = dp(28);
        blp.bottomMargin = dp(20);
        root.addView(btn, blp);

        status = new TextView(this);
        status.setTextSize(16);
        status.setTypeface(Typeface.SERIF);
        status.setTextColor(0xFF1F2A2E);
        status.setGravity(Gravity.CENTER);
        root.addView(status);

        prefs = getSharedPreferences("palmada", MODE_PRIVATE);

        toneBtn = new Button(this);
        toneBtn.setAllCaps(false);
        toneBtn.setTextSize(15);
        toneBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickTone(); }
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(20);
        root.addView(toneBtn, tlp);
        updateToneLabel();

        volLabel = new TextView(this);
        volLabel.setTextSize(15);
        volLabel.setTypeface(Typeface.SERIF);
        volLabel.setTextColor(0xFF5D6B70);
        volLabel.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(12);
        root.addView(volLabel, vlp);

        SeekBar vol = new SeekBar(this);
        vol.setMax(100);
        vol.setProgress(prefs.getInt("vol", 100));
        volLabel.setText("Volumen de la alarma: " + Math.max(10, vol.getProgress()) + "%");
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int v = Math.max(10, p);
                prefs.edit().putInt("vol", v).apply();
                volLabel.setText("Volumen de la alarma: " + v + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        root.addView(vol, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        testBtn = new Button(this);
        testBtn.setAllCaps(false);
        testBtn.setTextSize(15);
        testBtn.setText("Probar el sonido");
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleTest(); }
        });
        LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        xlp.topMargin = dp(8);
        root.addView(testBtn, xlp);

        btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (ClapService.ringing) {
                    startService(new Intent(MainActivity.this, ClapService.class)
                            .setAction(ClapService.ACTION_STOP_ALARM));
                } else if (ClapService.running) {
                    stopService(new Intent(MainActivity.this, ClapService.class));
                } else {
                    tryStart();
                }
                handler.postDelayed(new Runnable() {
                    @Override public void run() { refresh(); }
                }, 300);
            }
        });

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(0xFFF4F1EA);
        sv.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.MATCH_PARENT));
        setContentView(sv);
        refresh();
    }

    private Uri currentTone() {
        String s = prefs.getString("tone", "");
        return s.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s);
    }

    private void updateToneLabel() {
        String name = "el del celular";
        try {
            String s = prefs.getString("tone", "");
            if (!s.isEmpty()) {
                Ringtone r = RingtoneManager.getRingtone(this, Uri.parse(s));
                if (r != null) name = r.getTitle(this);
            }
        } catch (Exception ignored) { }
        toneBtn.setText("Tono de la alarma: " + name);
    }

    private void pickTone() {
        Intent i = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Tono de la alarma");
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, currentTone());
        startActivityForResult(i, 2);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 2 && res == RESULT_OK && data != null) {
            Uri u = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
            prefs.edit().putString("tone", u == null ? "" : u.toString()).apply();
            updateToneLabel();
        }
    }

    private void toggleTest() {
        if (testPlayer != null) { stopTest(); return; }
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
            am.setStreamVolume(AudioManager.STREAM_ALARM,
                    Math.max(1, Math.round(max * prefs.getInt("vol", 100) / 100f)), 0);
            testPlayer = new MediaPlayer();
            testPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            testPlayer.setDataSource(this, currentTone());
            testPlayer.setLooping(true);
            testPlayer.prepare();
            testPlayer.start();
            testBtn.setText("Detener la prueba");
            handler.postDelayed(stopTestRunnable, 5000);
        } catch (Exception e) {
            stopTest();
            status.setText("No se pudo reproducir ese tono. Elige otro.");
        }
    }

    private void stopTest() {
        handler.removeCallbacks(stopTestRunnable);
        if (testPlayer != null) {
            try { testPlayer.stop(); } catch (Exception ignored) { }
            testPlayer.release();
            testPlayer = null;
        }
        if (testBtn != null) testBtn.setText("Probar el sonido");
    }

    private void tryStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{
                        Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.POST_NOTIFICATIONS}, 1);
            } else {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            }
            return;
        }
        startListening();
    }

    private void startListening() {
        ClapService.error = null;
        startForegroundService(new Intent(this, ClapService.class));
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
                return;
            } catch (Exception ignored) { }
        }
        // La app se esconde sola; queda escuchando con su notificación.
        handler.postDelayed(new Runnable() {
            @Override public void run() { moveTaskToBack(true); }
        }, 700);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startListening();
        } else {
            status.setText("Sin permiso de micrófono no puedo escuchar las palmadas.");
        }
    }

    private void style(int fill, int stroke, int text, String label) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        d.setStroke(dp(9), stroke);
        btn.setBackground(d);
        btn.setTextColor(text);
        btn.setText(label);
    }

    private void refresh() {
        if (ClapService.ringing) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            style(0xFFC2410C, 0xFFC2410C, 0xFFFFFFFF, "Detener");
            status.setText("¡Aquí estoy! Toca para detener la alarma.");
        } else if (ClapService.running && ClapService.preparing) {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            style(0xFFBBF7D0, 0xFF22C55E, 0xFF14532D, "Desactivar");
            status.setText("Preparando la voz por primera vez… puede tardar un minuto.");
        } else if (ClapService.running) {
            style(0xFFBBF7D0, 0xFF22C55E, 0xFF14532D, "Desactivar");
            status.setText("Escuchando en segundo plano… di «¿Dónde está mi celular?»");
        } else {
            style(0xFFFFFFFF, 0xFF0F766E, 0xFF1F2A2E, "Activar");
            if (ClapService.error != null) {
                status.setText(ClapService.error);
            } else if (status.getText().toString().startsWith("Escuchando")
                    || status.getText().toString().startsWith("Preparando")
                    || status.getText().toString().startsWith("¡Aquí")) {
                status.setText("");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        stopTest();
        super.onPause();
    }
}
