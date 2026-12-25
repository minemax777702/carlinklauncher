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

    private String updateButtonTitle() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return "Проверить обновления · v" + version;
        } catch (PackageManager.NameNotFoundException ignored) {
            return "Проверить обновления";
        }
    }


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
        } catch (RuntimeException error) {
            android.util.Log.w("CarLinkMaps", "Не удалось открыть навигатора на смартфоне", error);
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

        if (!getSharedPreferences("projection",0).getBoolean("aa",false) && getSharedPreferences("wireless", MODE_PRIVATE).getString("address", null) != null
                && getSharedPreferences("wireless", MODE_PRIVATE).getBoolean("enabled", false)
                && !WifiLinkService.Companion.getActive()
                && checkSelfPermission(Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(new Intent(this, WifiLinkService.class));
        }
    }

    private void negotiateAutoTls(java.io.DataInputStream input, java.io.DataOutputStream output)
            throws java.io.IOException, java.security.GeneralSecurityException {
        javax.net.ssl.SSLContext context=javax.net.ssl.SSLContext.getInstance("TLS");
        String alias=getSharedPreferences("projection",0).getString("clientAlias",null);
        javax.net.ssl.KeyManager[] managers=null;
        if(alias!=null){
            try{
                java.security.PrivateKey key=android.security.KeyChain.getPrivateKey(getApplicationContext(),alias);
                java.security.cert.X509Certificate[] chain=android.security.KeyChain.getCertificateChain(getApplicationContext(),alias);
                if(key==null || chain==null || chain.length==0)throw new java.security.KeyStoreException();
                for(java.security.cert.X509Certificate cert:chain)cert.checkValidity();
                managers=new javax.net.ssl.KeyManager[]{new javax.net.ssl.X509ExtendedKeyManager(){
                    private boolean matches(String type){return key.getAlgorithm().equalsIgnoreCase(type);}
                    public String[] getClientAliases(String type,java.security.Principal[] issuers){
                        return matches(type)?new String[]{alias}:null;
                    }
                    public String chooseClientAlias(String[] types,java.security.Principal[] issuers,java.net.Socket socket){
                        if(types!=null)for(String type:types)if(matches(type))return alias;
                        return null;
                    }
                    public String chooseEngineClientAlias(String[] types,java.security.Principal[] issuers,javax.net.ssl.SSLEngine tls){
                        return chooseClientAlias(types,issuers,null);
                    }
                    public String[] getServerAliases(String type,java.security.Principal[] issuers){return null;}
                    public String chooseServerAlias(String type,java.security.Principal[] issuers,java.net.Socket socket){return null;}
                    public java.security.PrivateKey getPrivateKey(String id){return alias.equals(id)?key:null;}
                    public java.security.cert.X509Certificate[] getCertificateChain(String id){return alias.equals(id)?chain.clone():null;}
                }};
            }catch(android.security.KeyChainException e){
                throw new java.security.KeyStoreException("KeyChain",e);
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException();
            }
        }
        context.init(managers,null,null);
        javax.net.ssl.SSLEngine engine=context.createSSLEngine();
        engine.setUseClientMode(true);
        engine.setEnabledProtocols(new String[]{"TLSv1.2"});
        java.nio.ByteBuffer incoming=java.nio.ByteBuffer.allocate(65536);
        java.nio.ByteBuffer outgoing=java.nio.ByteBuffer.allocate(65536);
        java.nio.ByteBuffer plain=java.nio.ByteBuffer.allocate(32768);
        java.nio.ByteBuffer empty=java.nio.ByteBuffer.allocate(0);
        engine.beginHandshake();
        long deadline=android.os.SystemClock.elapsedRealtime()+10000;
        boolean read=true;
        for(int step=0;step<128 && android.os.SystemClock.elapsedRealtime()<deadline;step++){
            javax.net.ssl.SSLEngineResult result;
            switch(engine.getHandshakeStatus()){
                case NEED_TASK:
                    Runnable task;
                    while((task=engine.getDelegatedTask())!=null)task.run();
                    continue;
                case NEED_WRAP:
                    outgoing.clear();
                    result=engine.wrap(empty,outgoing);
                    int length=outgoing.position();
                    if(length>65533)throw new java.io.IOException("Oversized handshake");
                    if(length>0){
                        output.writeShort(3);
                        output.writeShort(length+2);
                        output.writeShort(3);
                        output.write(outgoing.array(),0,length);
                        output.flush();
                    }
                    break;
                case NEED_UNWRAP:
                    if(read || incoming.position()==0){
                        int header=input.readUnsignedShort();
                        int size=input.readUnsignedShort();
                        if(header!=3 || size<=2 || size-2>incoming.remaining() || input.readUnsignedShort()!=3)
                            throw new java.io.IOException("Invalid AAP TLS frame");
                        input.readFully(incoming.array(),incoming.position(),size-2);
                        incoming.position(incoming.position()+size-2);
                    }
                    incoming.flip();
                    plain.clear();
                    result=engine.unwrap(incoming,plain);
                    incoming.compact();
                    read=result.getStatus()==javax.net.ssl.SSLEngineResult.Status.BUFFER_UNDERFLOW;
                    if(read)continue;
                    break;
                default:
                    throw new javax.net.ssl.SSLException("Unexpected handshake state");
            }
            if(result.getStatus()!=javax.net.ssl.SSLEngineResult.Status.OK)
                throw new javax.net.ssl.SSLException("TLS handshake stopped");
            if(result.getHandshakeStatus()==javax.net.ssl.SSLEngineResult.HandshakeStatus.FINISHED)return;
        }
        throw new java.net.SocketTimeoutException();
    }

    private String checkAutoVersion(){
        try(java.net.Socket socket=new java.net.Socket()){
            socket.connect(new java.net.InetSocketAddress("127.0.0.1",5277),1500);
            socket.setSoTimeout(3000);
            java.io.DataOutputStream out=new java.io.DataOutputStream(socket.getOutputStream());
            java.io.DataInputStream in=new java.io.DataInputStream(socket.getInputStream());
            out.write(new byte[]{0,3,0,6,0,1,0,1,0,1});
            out.flush();
            int channel=in.readUnsignedByte();
            int flags=in.readUnsignedByte();
            int size=in.readUnsignedShort();
            if(channel!=0 || flags!=3 || size!=8 || in.readUnsignedShort()!=2)
                return "Неожиданный ответ сервера ГУ. Проверьте версию Android Auto.";
            int major=in.readUnsignedShort();
            int minor=in.readUnsignedShort();
            int status=in.readUnsignedShort();
            if(status!=0)return "Сервер отклонил версию протокола. Код: "+status;
            try{
                negotiateAutoTls(in,out);
            }catch(javax.net.ssl.SSLException | java.security.GeneralSecurityException error){
                return "AAP "+major+"."+minor+": TLS не установлен. Проверьте сертификаты сервера и клиента.";
            }
            out.write(new byte[]{0,3,0,4,0,4,8,0});
            out.flush();
            return "TLS установлен. Отправлен AuthComplete. Ответ Android Auto: AAP "+major+"."+minor+". Проверка завершена. Проекция ещё недоступна.";
        }catch(java.net.ConnectException e){
            return "Запустите сервер ГУ в Android Auto и повторите проверку.";
        }catch(java.net.SocketTimeoutException e){
            return "Сервер не ответил вовремя. Перезапустите сервер ГУ.";
        }catch(java.io.IOException | SecurityException e){
            return "Соединение прервано. Отключите другие клиенты Android Auto и повторите проверку.";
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

    private void showStartScreen(boolean emulator) {
        LinearLayout layout = new LinearLayout(this);
        layout.setBackgroundColor(0xff09131c);
        boolean wide = getResources().getConfiguration().screenWidthDp >= 650
                && getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        layout.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        layout.setPadding(wide ? 0 : dp(12), dp(8), dp(14), dp(12));
        layout.setBaselineAligned(false);
        connectionHome = new ConnectionHome(this, false);
        boolean aa=getSharedPreferences("projection",0).getBoolean("aa",false);
        if(aa||emulator)connectionHome.setVisibility(View.GONE);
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
        if(!emulator){
            action(actions,"Режим · "+(aa?"Android Auto":"CarbitLink"),false,v->
                new android.app.AlertDialog.Builder(this).setTitle("Режим подключения")
                .setSingleChoiceItems(new String[]{"CarbitLink","Android Auto"},aa?1:0,(d,i)->{
                    d.dismiss();
                    if(aa==(i==1))return;
                    if(i==1){
                        getSharedPreferences("wireless",0).edit().putBoolean("enabled",false).apply();
                        stopService(new Intent(this,WifiLinkService.class));
                        stopService(new Intent(this,UsbLinkService.class));
                    }
                    getSharedPreferences("projection",0).edit().putBoolean("aa",i==1).apply();
                    recreate();
                }).show());
            if(aa){
                actions.addView(caption("1. В настройках Android Auto нажмите 10 раз на версию и подтвердите режим разработчика.\n2. В меню ⋮ запустите сервер головного устройства.\n3. Проверьте совместимость сервера с CarLink.",16,0xffabe0ff,false));
                action(actions,"Настройки Android Auto",false,v->{
                    try{startActivity(new Intent("com.google.android.projection.gearhead.SETTINGS").setPackage("com.google.android.projection.gearhead"));}
                    catch(android.content.ActivityNotFoundException | SecurityException ex){
                        startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
                    }
                });
                TextView result=caption("Проекция пока недоступна",16,0xffabe0ff,false);
                actions.addView(result);
                android.content.SharedPreferences projection=getSharedPreferences("projection",0);
                action(actions,projection.contains("clientAlias")?"Изменить сертификат ГУ":"Выбрать сертификат ГУ",false,v->
                    android.security.KeyChain.choosePrivateKeyAlias(this,id->runOnUiThread(()->{
                        if(id==null || isFinishing() || isDestroyed())return;
                        projection.edit().putString("clientAlias",id).apply();
                        recreate();
                    }),new String[]{"RSA","EC"},null,"127.0.0.1",5277,projection.getString("clientAlias",null)));
                if(projection.contains("clientAlias"))action(actions,"Сбросить выбор сертификата",false,v->{
                    projection.edit().remove("clientAlias").apply();
                    recreate();
                });
                action(actions,"Проверить протокол Android Auto",false,v->{
                    v.setEnabled(false);
                    result.setText("Согласование версии Android Auto…");
                    new Thread(()->{
                        String message=checkAutoVersion();
                        runOnUiThread(()->{
                            if(isDestroyed()||isFinishing())return;
                            v.setEnabled(true);
                            result.setText(message);
                        });
                    },"CarLink-AAP").start();
                });
            }
            action(actions,"Эмулятор",false,v->startActivity(new Intent(this,CarPreviewActivity.class)));
        }
        action(actions, updateButtonTitle(), false, view -> Updates.INSTANCE.check(this, true));

        if (getSharedPreferences("weather_widget", 0).contains("id")) {
            new android.appwidget.AppWidgetHost(this, 7702).deleteHost();
            getSharedPreferences("weather_widget", 0).edit().clear().apply();
        }
        if(!aa && !emulator){
        android.content.SharedPreferences prefsCar = getSharedPreferences("wireless", MODE_PRIVATE);
        bluetoothStatus=action(actions, "Bluetooth автомобиля · " + prefsCar.getString("btLabel", "Выбрать"), false, v -> {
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
        }
        if (emulator) action(actions, "Отключить эмулятор", true, view -> {
            stopService(new Intent(this, EmulatorLinkService.class));
            finish();
        });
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


    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 42 && connectionHome != null) {
            connectionHome.permissionResult(grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED);
        }
        if (requestCode == REQUEST_EMULATOR_LOCATION) startEmulator();
        if(requestCode==REQUEST_BLUETOOTH_STATUS && bluetoothStatus!=null && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED) bluetoothStatus.performClick();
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

