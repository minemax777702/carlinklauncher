package dev.carlink.launcher

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle

class WifiLinkActivity : Activity() {
    private lateinit var connectionHome: ConnectionHome

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        connectionHome = ConnectionHome(this, true)
        setContentView(connectionHome)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == 42) connectionHome.permissionResult(grants.firstOrNull() == PackageManager.PERMISSION_GRANTED)
    }
}
