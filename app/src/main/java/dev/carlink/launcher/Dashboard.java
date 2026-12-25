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
    private Button notificationAccess;

    private String updateButtonTitle() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return "Проверить обновления · v" + version;
        } catch (PackageManager.NameNotFoundException ignored) {
            return "Проверить обновления";
        }
    }

    private void refreshNotificationAccess() {
        if (notificationAccess == null) return;
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        android.content.ComponentName listener = new android.content.ComponentName(this, NowPlayingService.class);
        boolean granted = manager != null && manager.isNotificationListenerAccessGranted(listener);
        notificationAccess.setVisibility(granted ? View.GONE : View.VISIBLE);
    }

    public static final class SignalPermission extends Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state); HuTrace.note(getClass().getSimpleName()+" create");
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
    public static String mapPackage(Context context) {
        return context.getSharedPreferences("navigation", MODE_PRIVATE).getString("package", "ru.dublgis.dgismobile");
    }
    public static boolean usesExternalMap(Context context) {
        return true;
    }
    private static java.lang.ref.WeakReference<View> pendingMapPanel = new java.lang.ref.WeakReference<>(null);

    // All panel and activity callbacks run on the main looper.
    public static void requestNavigator(View panel) {
        pendingMapPanel = new java.lang.ref.WeakReference<>(panel);
        launchPendingMap();
    }

    private static void launchPendingMap() {
        View panel = pendingMapPanel.get();
        if (panel == null || !panel.isAttachedToWindow() || !panel.isShown() || !usesExternalMap(panel.getContext())) return;
        Context phone = panel.getContext().getApplicationContext();
        android.app.KeyguardManager lock = phone.getSystemService(android.app.KeyguardManager.class);
        if (lock != null && lock.isKeyguardLocked()) return;

        try {
            Intent intent = phone.getPackageManager().getLaunchIntentForPackage(mapPackage(phone));
            if (intent == null) {
                android.util.Log.w("CarLinkMaps", "Не найден экран запуска навигатора");
                return;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
            options.setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY);
            Context source = panel.getContext();
            source.startActivity(intent, options.toBundle());
            pendingMapPanel.clear();
            android.util.Log.i("CarLinkMaps", "Запрошен запуск навигатора на смартфоне");
        } catch (RuntimeException error) {
            android.util.Log.w("CarLinkMaps", "Не удалось открыть навигатора на смартфоне", error);
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) launchPendingMap();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state); HuTrace.note(getClass().getSimpleName()+" create");
        boolean emulator = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && getIntent().getBooleanExtra("emulator", false);
        showStartScreen(emulator);
        if (emulator) {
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

    private void showStartScreen(boolean emulator) {
        LinearLayout layout = new LinearLayout(this);
        layout.setBackgroundColor(0xff09131c);
        boolean wide = getResources().getConfiguration().screenWidthDp >= 650
                && getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        layout.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        layout.setPadding(wide ? 0 : dp(12), dp(8), dp(14), dp(12));
        layout.setBaselineAligned(false);
        connectionHome = new ConnectionHome(this, false);
        layout.addView(connectionHome, wide ? new LinearLayout.LayoutParams(0, -1, 1.32f)
                : new LinearLayout.LayoutParams(-1, -2));
        if (!wide) connectionHome.setFillViewport(false);
        android.widget.ScrollView controls = new android.widget.ScrollView(this);
        controls.setFillViewport(true);
        controls.setBackground(surface(0xff13232f, 20));
        LinearLayout.LayoutParams controlParams = wide ? new LinearLayout.LayoutParams(0, -1, 1f)
                : new LinearLayout.LayoutParams(-1, -2);
        if (!wide) controlParams.topMargin = dp(12);
        layout.addView(controls, controlParams);
        controls.setNestedScrollingEnabled(wide);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setGravity(wide ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        actions.setPadding(dp(14), dp(14), dp(14), dp(14));
        controls.addView(actions);
        actions.addView(caption("Управление и доступ", 18, 0xffabe0ff, true));
        signalPermission = action(actions, "Разрешить доступ к SIM-картам", false,
                view -> startActivity(new Intent(this, SignalPermission.class)));
        action(actions, updateButtonTitle(), false, view -> Updates.INSTANCE.check(this, true));
        action(actions, "Разрешения CarLink", false, view -> permissions(getPackageName()));

        if (getSharedPreferences("weather_widget", 0).contains("id")) {
            new android.appwidget.AppWidgetHost(this, 7702).deleteHost();
            getSharedPreferences("weather_widget", 0).edit().clear().apply();
        }
        action(actions, "Разрешить геолокацию CarLink", false, view ->
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, 74));
        action(actions, "Разрешения навигатора", false, view -> permissions(mapPackage(this)));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothStatus = action(actions, "Разрешить Bluetooth", false, view -> requestPermissions(
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH_STATUS));
        }
        android.content.SharedPreferences prefsCar = getSharedPreferences("wireless", MODE_PRIVATE);
        action(actions, "Диагностика ГУ", false, v -> startActivity(new android.content.Intent(this, HuDiagnostics.class)));
        action(actions, "CarbitLink · звук и диагностика", false, v -> startActivity(new android.content.Intent(this, LinkLab.class)));
        action(actions, "Bluetooth автомобиля · " + prefsCar.getString("btLabel", "Выбрать"), false, v -> {
            String target = prefsCar.getString("address", null);
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH_STATUS);
                return;
            }
            java.util.ArrayList<android.bluetooth.BluetoothDevice> devices = new java.util.ArrayList<>();
            java.util.ArrayList<String> labels = new java.util.ArrayList<>();
            labels.add("Отключить автоподключение");
            try {
                android.bluetooth.BluetoothManager manager = getSystemService(android.bluetooth.BluetoothManager.class);
                if (manager != null && manager.getAdapter() != null) devices.addAll(manager.getAdapter().getBondedDevices());
                for (android.bluetooth.BluetoothDevice device : devices) labels.add(device.getName() + " · " + device.getAddress());
            } catch (SecurityException denied) {
                android.widget.Toast.makeText(this, "Нет доступа к Bluetooth", 1).show();
                return;
            }
            new android.app.AlertDialog.Builder(this).setTitle("Bluetooth автомобиля")
                .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                    android.content.SharedPreferences.Editor editor = prefsCar.edit().remove("carTarget");
                    if (index == 0) {
                        editor.remove("carTarget").remove("btAddress").remove("btLabel").apply();
                    } else {
                        if (target == null || !target.equals(prefsCar.getString("address", null))) {
                            android.widget.Toast.makeText(this, "Сначала выберите автомобиль по Wi-Fi", 1).show();
                            return;
                        }
                        editor.putString("carTarget", target).putString("btAddress", devices.get(index - 1).getAddress())
                            .putString("btLabel", labels.get(index)).apply();
                    }
                    ((Button)v).setText("Bluetooth автомобиля · " + prefsCar.getString("btLabel", "Выбрать"));
                }).show();
        });
        action(actions, "Поиск ГУ · " + prefsCar.getInt("searchSeconds", 120) + " с", false, v -> {
            int[] seconds = {30, 60, 120, 180, 300};
            new android.app.AlertDialog.Builder(this).setTitle("Время поиска ГУ")
                .setItems(new String[]{"30 секунд","1 минута","2 минуты","3 минуты","5 минут"}, (dialog, index) -> {
                    prefsCar.edit().putInt("searchSeconds", seconds[index]).apply();
                    ((Button)v).setText("Поиск ГУ · " + seconds[index] + " с");
                }).show();
        });
        action(actions, "Уведомления · Приложения", false, view -> BannerApps.show(this));
        notificationAccess = action(actions, "Доступ к уведомлениям", false, view ->
                startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        if (emulator) action(actions, "Отключить эмулятор", true, view -> {
            stopService(new Intent(this, EmulatorLinkService.class));
            finish();
        });
        refreshNotificationAccess();
        if (wide) {
            setContentView(layout);
        } else {
            android.widget.ScrollView page = new android.widget.ScrollView(this);
            page.setFillViewport(true);
            page.setBackgroundColor(0xff09131c);
            page.addView(layout, new android.widget.ScrollView.LayoutParams(-1, -2));
            setContentView(page);
        }
        Updates.INSTANCE.check(this, false);
    }

    @Override protected void onResume() {
        super.onResume(); HuTrace.note("Dashboard resume");
        refreshNotificationAccess();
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
            private int attempts;
            private boolean registered;
            private final Runnable launch = new Runnable() {
                @Override public void run() {
                    if (pendingMapPanel.get() != panel || !panel.isAttachedToWindow()) return;
                    launchPendingMap();
                    if (pendingMapPanel.get() == panel && ++attempts < 4) panel.postDelayed(this, 1200);
                }
            };
            private final android.content.BroadcastReceiver unlock = new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context ctx, Intent intent) {
                    if (Intent.ACTION_USER_PRESENT.equals(intent.getAction()) && pendingMapPanel.get() == panel) {
                        attempts = 0;
                        panel.removeCallbacks(launch);
                        panel.post(launch);
                    }
                }
            };

            @Override public void onViewAttachedToWindow(View view) {
                attempts = 0;
                androidx.core.content.ContextCompat.registerReceiver(view.getContext(), unlock,
                        new android.content.IntentFilter(Intent.ACTION_USER_PRESENT),
                        androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
                registered = true;
                pendingMapPanel = new java.lang.ref.WeakReference<>(view);
                view.post(launch);
            }

            @Override public void onViewDetachedFromWindow(View view) {
                view.removeCallbacks(launch);
                if (registered) {
                    view.getContext().unregisterReceiver(unlock);
                    registered = false;
                }
                if (pendingMapPanel.get() == view) pendingMapPanel.clear();
            }
        });
        return panel;
    }

    static void resetPanel(View panel) {
        if (panel instanceof CockpitPanel cockpit) cockpit.home();
    }
}

