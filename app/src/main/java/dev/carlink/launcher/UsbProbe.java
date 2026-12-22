package dev.carlink.launcher;

import android.app.Activity;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.widget.TextView;
import java.io.FileInputStream;

public final class UsbProbe extends Activity {
    private final dev.caraalink.link.Session session = new dev.caraalink.link.Session();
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
            show(id+" — подключение CarbitLink");
            session.start(this,device,this::show);
        } catch (Exception e) { show("USB: "+e); }
    }

    private void show(String message) {
        android.util.Log.i("CarLinkUSB",message);
        runOnUiThread(() -> status.setText(message));
    }

    @Override protected void onDestroy() {
        session.close();
        super.onDestroy();
    }
}