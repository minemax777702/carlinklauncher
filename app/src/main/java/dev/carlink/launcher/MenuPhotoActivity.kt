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

class MenuPhotoActivity: android.app.Activity(){
    override fun onCreate(state:android.os.Bundle?){
        super.onCreate(state)
        if(state==null) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            type="image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        },71)
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=71) return
        val uri=data?.data
        if(resultCode!=RESULT_OK || uri==null){ finish(); return }
        LauncherWorkers.submit {
            val ok=runCatching {
                val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                contentResolver.openInputStream(uri)?.use{android.graphics.BitmapFactory.decodeStream(it,null,options)}
                require(options.outWidth>0 && options.outHeight>0)
                while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize.coerceAtLeast(1)>2048)
                    options.inSampleSize=options.inSampleSize.coerceAtLeast(1)*2
                options.inJustDecodeBounds=false
                val image=requireNotNull(contentResolver.openInputStream(uri)?.use{android.graphics.BitmapFactory.decodeStream(it,null,options)})
                val temporary=java.io.File.createTempFile("menu-",".tmp",filesDir)
                try {
                    temporary.outputStream().use{check(image.compress(android.graphics.Bitmap.CompressFormat.JPEG,92,it))}
                    MenuBackgroundStore.savePhoto(this,temporary)
                } finally {
                    temporary.delete()
                    image.recycle()
                }
            }.isSuccess
            runOnUiThread{
                Toast.makeText(this,if(ok)"Фон меню сохранён" else "Не удалось открыть фото",Toast.LENGTH_SHORT).show()
                finish()
            }
        } ?: run {
            Toast.makeText(this, "Не удалось сохранить фон: очередь занята. Повторите позже", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
