package dev.carlink.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class Dashboard extends Activity {
    private static final int REQUEST_EMULATOR_LOCATION = 71;
    private static final int REQUEST_BLUETOOTH_STATUS = 72;
    private Button bluetoothStatus;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean emulator = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && getIntent().getBooleanExtra("emulator", false);
        if (emulator) {
            showEmulatorStatus();
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && !getPreferences(MODE_PRIVATE).getBoolean("emulator_location_requested", false)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("emulator_location_requested", true).apply();
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST_EMULATOR_LOCATION);
            } else {
                startEmulator();
            }
            return;
        }
        setContentView(createPanel(this));
        WidgetSetupActivity.offerInitialSetup(this);
        if (getSharedPreferences("wireless", MODE_PRIVATE).getString("address", null) != null
                && getSharedPreferences("wireless", MODE_PRIVATE).getBoolean("enabled", false)
                && !WifiLinkService.Companion.getActive()
                && checkSelfPermission(Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(new Intent(this, WifiLinkService.class));
        }
    }

    private void startEmulator() {
        startForegroundService(new Intent(this, EmulatorLinkService.class));
    }

    private void showEmulatorStatus() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        TextView title = new TextView(this);
        title.setText("CarLink · эмулятор ГУ");
        title.setTextSize(24);
        layout.addView(title);
        TextView status = new TextView(this);
        status.setText("Экран автомобиля работает отдельно от экрана смартфона.");
        status.setGravity(Gravity.CENTER);
        layout.addView(status);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothStatus = new Button(this);
            bluetoothStatus.setText("Разрешить отображение статуса Bluetooth");
            bluetoothStatus.setVisibility(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED ? View.GONE : View.VISIBLE);
            bluetoothStatus.setOnClickListener(view -> requestPermissions(
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH_STATUS));
            layout.addView(bluetoothStatus);
        }
        Button stop = new Button(this);
        stop.setText("Отключить эмулятор");
        stop.setOnClickListener(view -> {
            stopService(new Intent(this, EmulatorLinkService.class));
            finish();
        });
        layout.addView(stop);
        setContentView(layout);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_EMULATOR_LOCATION) startEmulator();
        if (requestCode == REQUEST_BLUETOOTH_STATUS && bluetoothStatus != null
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            bluetoothStatus.setVisibility(View.GONE);
        }
    }

    static View createPanel(Context context) {
        return new CockpitPanel(context);
    }

    static void resetPanel(View panel) {
        if (panel instanceof CockpitPanel cockpit) cockpit.home();
    }
}
