package dev.carlink.launcher

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import android.widget.*
import dev.caraalink.wireless.listOrder

class WifiLinkActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private var previous = ""
    private val tick = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 800)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 24, 32, 24) }
        setContentView(ScrollView(this).apply { addView(content) })
        if (!WifiLinkService.active) ensurePermission()
    }

    private fun ensurePermission() {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) startForegroundService(Intent(this, WifiLinkService::class.java))
        else requestPermissions(arrayOf(permission), 42)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == 42 && grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) ensurePermission()
    }

    private fun render() {
        val peers = listOrder(WifiLinkService.peers, null)
        val key = "${WifiLinkService.active}|${WifiLinkService.status}|$peers"
        if (previous == key) return
        previous = key
        content.removeAllViews()
        content.addView(TextView(this).apply { text = "Wi-Fi Direct · ${WifiLinkService.status}"; textSize = 22f })
        if (!WifiLinkService.active) content.addView(Button(this).apply { text = "Найти ГУ"; setOnClickListener { ensurePermission() } })
        else {
            peers.forEach { peer -> content.addView(Button(this).apply {
                text = peer.name
                setOnClickListener {
                    startForegroundService(Intent(this@WifiLinkActivity, WifiLinkService::class.java).putExtra("address", peer.address))
                }
            }) }
            content.addView(Button(this).apply { text = "Отключить"; setOnClickListener { getSharedPreferences("wireless", MODE_PRIVATE).edit().putBoolean("enabled", false).apply(); stopService(Intent(this@WifiLinkActivity, WifiLinkService::class.java)) } })
        }
        content.addView(Button(this).apply { text = "Назад"; setOnClickListener { finish() } })
    }

    override fun onResume() { super.onResume(); previous = ""; main.post(tick) }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }

}
