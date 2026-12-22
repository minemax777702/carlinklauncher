package dev.carlink.launcher;

import android.app.Activity;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.widget.TextView;
import java.io.FileInputStream;

public final class UsbProbe extends Activity {
    private volatile ParcelFileDescriptor port;
    private TextView status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        status = new TextView(this);
        status.setTextSize(22);
        status.setPadding(48,48,48,48);
        setContentView(status);
        UsbManager manager = getSystemService(UsbManager.class);
        UsbAccessory[] list = manager == null ? null : manager.getAccessoryList();
        if (list == null || list.length == 0) { show("ГУ не обнаружено"); return; }
        UsbAccessory device = list[0];
        String id = device.getManufacturer()+"/"+device.getModel();
        if (!id.equals("Carbit/CarbitDriverOversea") && !id.equals("Neusoft/QDriveLink")) {
            show("Неизвестный аксессуар: "+id); return;
        }
        if (!manager.hasPermission(device)) { show("Разрешите USB-доступ при подключении ГУ"); return; }
        try {
            port = manager.openAccessory(device);
            if (port == null) { show("Не удалось открыть "+id); return; }
            show(id+" — ожидание первого пакета");
            ParcelFileDescriptor descriptor = port;
            new Thread(() -> {
                try (FileInputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
                    byte[] data = new byte[16384];
                    int n = input.read(data);
                    if (n <= 0) { show("USB отключён"); return; }
                    StringBuilder header = new StringBuilder();
                    for (int i=0;i<Math.min(n,16);i++) header.append(String.format("%02X ",data[i]&255));
                    show(id+" — "+n+" байт\n"+header);
                } catch (Exception e) { show("USB: "+e); }
            },"CarLinkProbe").start();
        } catch (Exception e) { show("USB: "+e); }
    }

    private void show(String message) {
        android.util.Log.i("CarLinkUSB",message);
        runOnUiThread(() -> status.setText(message));
    }

    @Override protected void onDestroy() {
        try { if (port != null) port.close(); } catch (Exception ignored) {}
        super.onDestroy();
    }
}