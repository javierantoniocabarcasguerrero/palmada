package com.palmada.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import android.widget.SeekBar;
import android.widget.TextView;

public class MainActivity extends Activity {

    private Button btn;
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
                + "Cuando choques las palmas dos veces, sonará y vibrará.");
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

        TextView sensLabel = new TextView(this);
        sensLabel.setText("Sensibilidad");
        sensLabel.setTextSize(16);
        sensLabel.setTypeface(Typeface.SERIF);
        sensLabel.setTextColor(0xFF5D6B70);
        sensLabel.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(24);
        root.addView(sensLabel, slp);

        final SharedPreferences prefs = getSharedPreferences("palmada", MODE_PRIVATE);
        SeekBar seek = new SeekBar(this);
        seek.setMax(100);
        seek.setProgress(prefs.getInt("sens", 70));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                prefs.edit().putInt("sens", p).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        root.addView(seek, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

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

        setContentView(root);
        refresh();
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
            style(0xFFC2410C, 0xFFC2410C, 0xFFFFFFFF, "Detener");
            status.setText("¡Aquí estoy! Toca para detener la alarma.");
        } else if (ClapService.running) {
            style(0xFFBBF7D0, 0xFF22C55E, 0xFF14532D, "Desactivar");
            status.setText("Escuchando en segundo plano… choca las palmas dos veces.");
        } else {
            style(0xFFFFFFFF, 0xFF0F766E, 0xFF1F2A2E, "Activar");
            if (status.getText().toString().startsWith("Escuchando")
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
        super.onPause();
    }
}
