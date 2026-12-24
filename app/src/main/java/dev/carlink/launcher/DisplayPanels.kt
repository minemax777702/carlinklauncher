package dev.carlink.launcher

import android.app.ActivityOptions
import androidx.car.app.*
import androidx.car.app.constraints.IConstraintHost
import androidx.car.app.serialization.Bundleable
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.navigation.model.PanModeDelegate
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.TemplateWrapper
import android.os.IBinder
import android.os.Parcel
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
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
