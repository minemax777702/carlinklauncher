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
    private ConnectionHome connectionHome;
    private Button bluetoothStatus;
    private Button signalPermission;

    public static final class SignalPermission extends Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                finish();
            } else if (state == null) {
                requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE}, 73);
            }
        }

        @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
            super.onRequestPermissionsResult(code, permissions, grants);
            if (code == 73) {
                if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                    android.widget.Toast.makeText(this, "Доступ к SIM-картам отключён. Изменить можно в разрешениях CarLink.", android.widget.Toast.LENGTH_LONG).show();
                }
                finish();
            }
        }
    }
    private static final String MAP_PACKAGE = "ru.dublgis.dgismobile";
    private static java.lang.ref.WeakReference<View> pendingMapPanel = new java.lang.ref.WeakReference<>(null);

    // All panel and activity callbacks run on the main looper.
    private static void launchPendingMap() {
        View panel = pendingMapPanel.get();
        if (panel == null || !panel.isAttachedToWindow() || !panel.isShown()) return;
        Context phone = panel.getContext().getApplicationContext();
        android.app.KeyguardManager lock = phone.getSystemService(android.app.KeyguardManager.class);
        if (lock != null && lock.isKeyguardLocked()) return;

        pendingMapPanel.clear();
        try {
            Intent intent = phone.getPackageManager().getLaunchIntentForPackage(MAP_PACKAGE);
            if (intent == null) {
                android.util.Log.w("CarLinkMaps", "Не найден экран запуска 2ГИС");
                return;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
            options.setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY);
            phone.startActivity(intent, options.toBundle());
            android.util.Log.i("CarLinkMaps", "Запрошен запуск 2ГИС на смартфоне");
        } catch (RuntimeException error) {
            android.util.Log.w("CarLinkMaps", "Не удалось открыть 2ГИС на смартфоне", error);
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) launchPendingMap();
    }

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
        connectionHome = new ConnectionHome(this, false);
        setContentView(connectionHome);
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private android.graphics.drawable.GradientDrawable surface(int color, int radius) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private TextView caption(String value, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setTypeface(android.graphics.Typeface.create(bold ? "sans-serif-medium" : "sans-serif", 0));
        label.setLineSpacing(dp(2), 1f);
        return label;
    }

    private Button action(LinearLayout parent, String text, boolean stop, View.OnClickListener click) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(15);
        button.setTextColor(stop ? 0xffffb9b9 : 0xffe6f4ff);
        button.setBackgroundTintList(null);
        button.setStateListAnimator(null);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff),
                surface(stop ? 0xff42282e : 0xff263744, 14), null));
        button.setPadding(dp(12), dp(10), dp(12), dp(10));
        button.setOnClickListener(click);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(9);
        parent.addView(button, params);
        return button;
    }

    private void permissions(String pkg) {
        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + pkg)));
    }

    private void showEmulatorStatus() {
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xff0c1116);
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setPadding(dp(28), dp(18), dp(28), dp(18));
        scroll.addView(layout, new android.widget.FrameLayout.LayoutParams(-1, -2));
        LinearLayout intro = new LinearLayout(this);
        intro.setOrientation(LinearLayout.VERTICAL);
        intro.setPadding(0, 0, dp(24), 0);
        layout.addView(intro, new LinearLayout.LayoutParams(0, -2, 1.1f));
        TextView brand = caption("CarLink", 16, 0xffa4e7cf, true);
        brand.setLetterSpacing(0.06f);
        brand.setBackground(surface(0xff17342f, 20));
        brand.setPadding(dp(14), dp(6), dp(14), dp(6));
        intro.addView(brand);
        TextView title = caption("Экран автомобиля", 27, 0xfff0f5fa, true);
        title.setPadding(0, dp(16), 0, dp(8));
        intro.addView(title);
        intro.addView(caption("Экран работает независимо. Можно заблокировать смартфон или открыть другое приложение.", 15, 0xffadc0ce, false));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setBackground(surface(0xff161f27, 22));
        actions.setPadding(dp(16), dp(16), dp(16), dp(16));
        layout.addView(actions, new LinearLayout.LayoutParams(0, -2, 1f));
        actions.addView(caption("Управление", 18, 0xffabe0ff, true));
        signalPermission = action(actions, "Разрешить доступ к SIM-картам", false,
                view -> startActivity(new Intent(this, SignalPermission.class)));
        action(actions, "Разрешения CarLink", false, view -> permissions(getPackageName()));
        action(actions, "Разрешения 2ГИС", false, view -> permissions("ru.dublgis.dgismobile"));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothStatus = action(actions, "Разрешить Bluetooth", false, view -> requestPermissions(
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH_STATUS));
        }
        action(actions, "Отключить эмулятор", true, view -> {
            stopService(new Intent(this, EmulatorLinkService.class));
            finish();
        });
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        if (signalPermission != null) {
            signalPermission.setVisibility(checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED ? View.GONE : View.VISIBLE);
        }
        if (bluetoothStatus != null && Build.VERSION.SDK_INT >= 31) {
            bluetoothStatus.setVisibility(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED ? View.GONE : View.VISIBLE);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 42 && connectionHome != null) {
            connectionHome.permissionResult(grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED);
        }
        if (requestCode == REQUEST_EMULATOR_LOCATION) startEmulator();
        if (requestCode == REQUEST_BLUETOOTH_STATUS && bluetoothStatus != null
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            bluetoothStatus.setVisibility(View.GONE);
        }
    }

    static View createPanel(Context context) {
        View panel = new CockpitPanel(context);
        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            private final Runnable launch = Dashboard::launchPendingMap;

            @Override public void onViewAttachedToWindow(View view) {
                android.view.Display display = view.getDisplay();
                if (display == null || display.getDisplayId() == android.view.Display.DEFAULT_DISPLAY) return;
                pendingMapPanel = new java.lang.ref.WeakReference<>(view);
                view.post(launch);
            }

            @Override public void onViewDetachedFromWindow(View view) {
                view.removeCallbacks(launch);
                if (pendingMapPanel.get() == view) pendingMapPanel.clear();
            }
        });
        return panel;
    }

    static void resetPanel(View panel) {
        if (panel instanceof CockpitPanel cockpit) cockpit.home();
    }
}
