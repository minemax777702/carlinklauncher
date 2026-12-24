package dev.carlink.launcher

import androidx.car.app.*
import android.content.*
import android.graphics.*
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
