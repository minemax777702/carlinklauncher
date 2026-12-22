package dev.carlink.launcher

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import dev.carlink.launcher.UsbLinkService.Companion.accessory

class UsbProbe : Activity() {
    private lateinit var manager: UsbManager
    private var requested: UsbAccessory? = null
    private val permission = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_PERMISSION) return
            val device = requested ?: return
            if (manager.hasPermission(device) && UsbLinkService.findAccessory(manager) == device) connect(device)
            else {
                Toast.makeText(this@UsbProbe, "USB-доступ не разрешён", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        manager = getSystemService(UsbManager::class.java)
        val filter = IntentFilter(ACTION_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permission, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(permission, filter)
        val device = intent.accessory()?.takeIf { UsbLinkService.supported(it) } ?: UsbLinkService.findAccessory(manager)
        if (device == null) {
            Toast.makeText(this, "CarbitLink не обнаружен", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        if (manager.hasPermission(device)) connect(device)
        else {
            requested = device
            val callback = PendingIntent.getBroadcast(this, 0, Intent(ACTION_PERMISSION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            manager.requestPermission(device, callback)
        }
    }

    private fun connect(device: UsbAccessory) {
        getSharedPreferences("wireless", MODE_PRIVATE).edit().putBoolean("enabled", false).apply()
        stopService(Intent(this, WifiLinkService::class.java))
        startForegroundService(Intent(this, UsbLinkService::class.java).putExtra(UsbManager.EXTRA_ACCESSORY, device))
        startActivity(Intent(this, Dashboard::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    override fun onDestroy() {
        unregisterReceiver(permission)
        super.onDestroy()
    }

    companion object { private const val ACTION_PERMISSION = "dev.carlink.launcher.USB_PERMISSION" }
}
