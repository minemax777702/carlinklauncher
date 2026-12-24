package dev.carlink.launcher

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

class CarBluetoothReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED || WifiLinkService.active) return
        val prefs = context.getSharedPreferences("wireless", Context.MODE_PRIVATE)
        val address = prefs.getString("geelyTarget", null) ?: return
        if (address != prefs.getString("address", null)) return
        if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return
        try {
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            if (device.bondState != BluetoothDevice.BOND_BONDED || device.name != "GEELY_BT") return
            context.startForegroundService(Intent(context, WifiLinkService::class.java))
        } catch (error: RuntimeException) {
            android.util.Log.w("CarLink", "Bluetooth auto-connect unavailable", error)
        }
    }
}
