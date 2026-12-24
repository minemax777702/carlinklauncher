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

internal object MenuBackgroundStore {
    @Synchronized
    fun selectPreset(context: Context, index: Int): Boolean {
        require(index in 0..3)
        val previous=java.io.File(context.filesDir,"menu.jpg")
        if(previous.exists() && !previous.delete()) return false
        context.getSharedPreferences("appearance",Context.MODE_PRIVATE).edit()
            .remove("photo").putInt("wallpaper",index).apply()
        return true
    }

    @Synchronized
    fun savePhoto(context: Context, temporary: java.io.File) {
        val destination=java.io.File(context.filesDir,"menu.jpg")
        check(temporary.renameTo(destination))
        context.getSharedPreferences("appearance",Context.MODE_PRIVATE).edit()
            .remove("wallpaper").putString("photo",java.util.UUID.randomUUID().toString()).apply()
    }
}
