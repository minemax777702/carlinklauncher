package dev.carlink.launcher

import androidx.car.app.*
import android.content.*
import android.graphics.*
import android.view.*
import android.widget.*

internal object DisplayPanels {
    private val panels = linkedSetOf<CockpitPanel>()
    var notificationTestEnabled=false
    var nextNotificationTestAt=0L
    var notificationTestSequence=0
    val owner: CockpitPanel?
        get() = panels.lastOrNull { it.display?.displayId != Display.DEFAULT_DISPLAY } ?: panels.lastOrNull()
    fun attach(panel: CockpitPanel) { panels.add(panel) }
    fun detach(panel: CockpitPanel) {
        panels.remove(panel)
        if(panels.isEmpty()){
            if(notificationTestEnabled)LauncherTestNotifications.cancelAutomatic(panel.context)
            notificationTestEnabled=false
            nextNotificationTestAt=0L
            notificationTestSequence=0
        }
    }
}
